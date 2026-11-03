package com.cardashcam.app.service

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.database.DashCamDatabase
import com.cardashcam.app.data.local.repository.RoomRecordingMetadataRepository
import com.cardashcam.app.thermal.AndroidThermalMonitor
import com.cardashcam.app.thermal.ThermalMonitor
import com.cardashcam.app.thermal.ThermalStatus
import com.cardashcam.app.domain.models.RecordingConfiguration
import com.cardashcam.app.domain.models.RecordingError
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.domain.models.RecordingTrigger
import com.cardashcam.app.domain.models.StopReason
import com.cardashcam.app.domain.models.VideoSegment
import com.cardashcam.app.data.local.storage.ProductionRecordingStorageRepository
import com.cardashcam.app.recording.CameraXCapturePipeline
import com.cardashcam.app.recording.OutputFileManager
import com.cardashcam.app.recording.ProductionRecordingEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/**
 * Foreground service that owns and coordinates active dashcam recording sessions.
 * Guarantees that recording continues when the activity is backgrounded or the screen is off,
 * adhering to Android 14+ foreground service types (type=camera).
 */
class RecordingForegroundService : LifecycleService() {

    companion object {
        private const val TAG = "RecordingFGService"

        private val _serviceState = MutableStateFlow<RecordingState>(RecordingState.Idle)
        val serviceState: StateFlow<RecordingState> = _serviceState.asStateFlow()

        private val _isServiceRunning = MutableStateFlow(false)
        val isServiceRunning: StateFlow<Boolean> = _isServiceRunning.asStateFlow()

        private val _finalizedSegments = MutableSharedFlow<VideoSegment>(replay = 1)
        val finalizedSegments: SharedFlow<VideoSegment> = _finalizedSegments.asSharedFlow()

        @Volatile
        var activeEngine: ProductionRecordingEngine? = null
            private set

        @Volatile
        var activePreviewView: androidx.camera.view.PreviewView? = null

        fun start(context: Context, config: RecordingConfiguration = RecordingConfiguration()) {
            val intent = Intent(context, RecordingForegroundService::class.java).apply {
                action = DashCamNotificationManager.ACTION_START
                putExtra("segment_duration_seconds", config.segmentDurationSeconds)
                putExtra("resolution", config.resolution.name)
                putExtra("frame_rate", config.frameRate)
                putExtra("is_audio_enabled", config.isAudioEnabled)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).apply {
                action = DashCamNotificationManager.ACTION_STOP
            }
            context.startService(intent)
        }

        fun rotate(context: Context) {
            val intent = Intent(context, RecordingForegroundService::class.java).apply {
                action = DashCamNotificationManager.ACTION_ROTATE
            }
            context.startService(intent)
        }

        fun attachPreview(pv: androidx.camera.view.PreviewView) {
            activeEngine?.attachPreview(pv)
        }

        fun detachPreview() {
            activeEngine?.detachPreview()
        }

        fun protectActiveSegment(): Boolean {
            return activeEngine?.protectActiveSegment() ?: false
        }
    }

    private lateinit var notificationManager: DashCamNotificationManager
    private var engine: ProductionRecordingEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var thermalMonitor: ThermalMonitor? = null

    override fun onCreate() {
        super.onCreate()
        notificationManager = DashCamNotificationManager(this)
        _isServiceRunning.value = true

        // 1. Immediately enter foreground state within platform window
        startForegroundWithNotification(RecordingState.Idle)

        // 2. Start thermal status monitoring for automotive temperature management
        val tm = AndroidThermalMonitor(applicationContext)
        thermalMonitor = tm
        tm.startMonitoring()

        lifecycleScope.launch {
            tm.currentStatus.collectLatest { status ->
                if (status == ThermalStatus.CRITICAL) {
                    val eng = engine ?: activeEngine
                    if (eng != null && _serviceState.value is RecordingState.Recording) {
                        Log.e(TAG, "Thermal CRITICAL condition detected! Halting recording immediately to protect hardware.")
                        eng.stopRecording(StopReason.THERMAL_CRITICAL)
                        val errState = RecordingState.Error(
                            null,
                            RecordingError.ThermalCritical(4),
                            isRecoverable = false
                        )
                        _serviceState.value = errState
                        notificationManager.updateNotification(errState)
                        releaseWakeLock()
                        stopForegroundService()
                    }
                } else if (status == ThermalStatus.SEVERE) {
                    Log.w(TAG, "Device thermal status SEVERE. Dashcam operating under high ambient heat.")
                }
            }
        }

        // 3. Perform idempotent startup storage reconciliation in background
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val baseDir = File(filesDir, "demo_recordings")
                val db = DashCamDatabase.getInstance(applicationContext)
                val metaRepo = RoomRecordingMetadataRepository(db.recordingSessionDao(), db.videoSegmentDao())
                val reconciler = com.cardashcam.app.data.local.storage.StorageReconciler(metaRepo, baseDir)
                reconciler.reconcile()
            } catch (e: Exception) {
                Log.w(TAG, "Startup storage reconciliation: ${e.message}")
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "CarDashCam:ActiveRecordingWakeLock"
            )?.apply {
                setReferenceCounted(false)
            }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(6 * 3600 * 1000L) // Bounded 6-hour safety timeout
            Log.d(TAG, "Acquired PARTIAL_WAKE_LOCK for active recording")
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            try {
                wakeLock?.release()
                Log.d(TAG, "Released PARTIAL_WAKE_LOCK")
            } catch (e: Exception) {
                Log.w(TAG, "Failed to release wake lock: ${e.message}")
            }
        }
    }

    private fun startForegroundWithNotification(state: RecordingState) {
        val notification = notificationManager.buildNotification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (hasMic) {
                    types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                types
            } else {
                0
            }
            try {
                startForeground(DashCamNotificationManager.NOTIFICATION_ID, notification, serviceType)
            } catch (e: Exception) {
                Log.e(TAG, "Failed startForeground with type: ${e.message}", e)
                startForeground(DashCamNotificationManager.NOTIFICATION_ID, notification)
            }
        } else {
            startForeground(DashCamNotificationManager.NOTIFICATION_ID, notification)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)

        val action = intent?.action ?: DashCamNotificationManager.ACTION_START
        when (action) {
            DashCamNotificationManager.ACTION_START -> {
                handleStartRecording(intent)
            }
            DashCamNotificationManager.ACTION_STOP -> {
                handleStopRecording(StopReason.USER_REQUESTED)
            }
            DashCamNotificationManager.ACTION_ROTATE -> {
                handleRotateRecording()
            }
        }

        return START_NOT_STICKY
    }

    private fun handleStartRecording(intent: Intent?) {
        // Invariant: Verify camera permission
        val hasCamera = ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (!hasCamera) {
            Log.e(TAG, "Cannot start recording: CAMERA permission denied")
            val error = RecordingError.PermissionMissing("CAMERA")
            val errState = RecordingState.Error(null, error, isRecoverable = false)
            _serviceState.value = errState
            notificationManager.updateNotification(errState)
            stopSelf()
            return
        }

        // Idempotency: Ignore duplicate start if already recording or preparing
        val currentState = _serviceState.value
        if (currentState is RecordingState.Recording || currentState is RecordingState.Preparing) {
            Log.w(TAG, "Ignoring duplicate start command in state $currentState")
            return
        }

        lifecycleScope.launch {
            try {
                if (engine == null) {
                    val baseDir = File(filesDir, "demo_recordings")
                    val outputFileManager = OutputFileManager(baseDir)
                    val db = DashCamDatabase.getInstance(applicationContext)
                    val metadataRepo = RoomRecordingMetadataRepository(
                        db.recordingSessionDao(),
                        db.videoSegmentDao()
                    )

                    // Bind capture pipeline to this LifecycleService's lifecycle!
                    val pipeline = CameraXCapturePipeline(
                        context = applicationContext,
                        lifecycleOwner = this@RecordingForegroundService,
                        previewView = activePreviewView
                    )

                    val eng = ProductionRecordingEngine(
                        capturePipeline = pipeline,
                        outputFileManager = outputFileManager,
                        metadataRepository = metadataRepo,
                        coroutineScope = lifecycleScope
                    )

                    engine = eng
                    activeEngine = eng

                    // State observation & notification updating
                    launch {
                        var hasStarted = false
                        eng.state.collectLatest { state ->
                            _serviceState.value = state
                            notificationManager.updateNotification(state)

                            if (state is RecordingState.Recording || state is RecordingState.Preparing) {
                                hasStarted = true
                            }

                            if (state is RecordingState.Recording || state is RecordingState.RotatingSegment) {
                                acquireWakeLock()
                            } else if (state is RecordingState.Idle || state is RecordingState.Error) {
                                releaseWakeLock()
                            }

                            // Automatically stop service when returned to Idle AFTER recording was started
                            if (state is RecordingState.Idle && hasStarted && _isServiceRunning.value) {
                                releaseWakeLock()
                                stopForegroundService()
                            }
                        }
                    }

                    // Pre-flight Storage Check: Ensure sufficient space before opening camera/encoder
                    val storageRepo = ProductionRecordingStorageRepository(
                        outputFileManager = outputFileManager,
                        metadataRepository = metadataRepo,
                        storageDir = baseDir
                    )

                    if (!storageRepo.hasSufficientSpaceToRecord(estimatedBytes = 50L * 1024 * 1024)) {
                        Log.e(TAG, "Cannot start recording: Storage critically low or exhausted")
                        val error = RecordingError.StorageExhausted(baseDir.usableSpace, 500L * 1024 * 1024)
                        val errState = RecordingState.Error(null, error, isRecoverable = true)
                        _serviceState.value = errState
                        notificationManager.updateNotification(errState)
                        stopForegroundService()
                        return@launch
                    }

                    // Active Recording Health Monitor: Checks permission revocation and critical storage during recording
                    launch {
                        while (isActive) {
                            kotlinx.coroutines.delay(2000)
                            if (_serviceState.value is RecordingState.Recording) {
                                // 1. Camera permission revocation check
                                val hasCam = ContextCompat.checkSelfPermission(
                                    this@RecordingForegroundService,
                                    Manifest.permission.CAMERA
                                ) == PackageManager.PERMISSION_GRANTED
                                if (!hasCam) {
                                    Log.e(TAG, "CAMERA permission revoked during active recording! Stopping cleanly.")
                                    eng.stopRecording(StopReason.CAMERA_DISCONNECTED)
                                    val errState = RecordingState.Error(
                                        null,
                                        RecordingError.PermissionMissing("CAMERA"),
                                        isRecoverable = false
                                    )
                                    _serviceState.value = errState
                                    notificationManager.updateNotification(errState)
                                    stopForegroundService()
                                    break
                                }

                                // 2. Critical Storage Exhaustion check during recording
                                val freeBytes = baseDir.usableSpace
                                if (freeBytes < 50L * 1024 * 1024) { // 50MB hard floor
                                    Log.e(TAG, "Storage critically exhausted during recording ($freeBytes bytes free). Stopping.")
                                    eng.stopRecording(StopReason.STORAGE_EXHAUSTED)
                                    val errState = RecordingState.Error(
                                        null,
                                        RecordingError.StorageExhausted(freeBytes, 50L * 1024 * 1024),
                                        isRecoverable = true
                                    )
                                    _serviceState.value = errState
                                    notificationManager.updateNotification(errState)
                                    stopForegroundService()
                                    break
                                }
                            }
                        }
                    }

                    // Forward finalized segments
                    launch {
                        eng.finalizedSegments.collectLatest { segment ->
                            _finalizedSegments.emit(segment)
                        }
                    }
                }

                val settingsRepo = com.cardashcam.app.data.local.settings.SharedPreferencesSettingsRepository(applicationContext)
                val defaultSettings = settingsRepo.getSettings()

                val durationSec = intent?.getIntExtra("segment_duration_seconds", defaultSettings.segmentDurationMinutes * 60)
                    ?: (defaultSettings.segmentDurationMinutes * 60)
                val resString = intent?.getStringExtra("resolution") ?: defaultSettings.resolution.name
                val resolution = try {
                    com.cardashcam.app.domain.models.VideoResolution.valueOf(resString)
                } catch (_: Exception) {
                    defaultSettings.resolution
                }
                val frameRate = intent?.getIntExtra("frame_rate", defaultSettings.frameRate) ?: defaultSettings.frameRate
                val isAudioRequested = intent?.getBooleanExtra("is_audio_enabled", defaultSettings.isAudioEnabled) ?: defaultSettings.isAudioEnabled

                // Microphone permission check: Allow silent video fallback if microphone permission is not granted
                val hasMic = ContextCompat.checkSelfPermission(
                    this@RecordingForegroundService,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED

                val isAudioEnabled = if (isAudioRequested && !hasMic) {
                    Log.w(TAG, "Audio recording was requested in settings, but RECORD_AUDIO permission is denied. Recording silent video.")
                    false
                } else {
                    isAudioRequested
                }

                val config = RecordingConfiguration(
                    resolution = resolution,
                    frameRate = frameRate,
                    segmentDurationMinutes = (durationSec / 60).coerceAtLeast(1),
                    segmentDurationSeconds = durationSec,
                    isAudioEnabled = isAudioEnabled
                )

                val result = engine?.startRecording(
                    trigger = RecordingTrigger.MANUAL,
                    config = config
                )

                if (result is AppResult.Failure) {
                    Log.e(TAG, "Failed to start recording: ${result.error.message}")
                    _serviceState.value = RecordingState.Error(
                        null,
                        RecordingError.EncoderInitializationFailed(result.error.message),
                        isRecoverable = true
                    )
                    stopForegroundService()
                }
            } catch (e: Exception) {
                Log.e(TAG, "Exception starting recording service: ${e.message}", e)
                _serviceState.value = RecordingState.Error(
                    null,
                    RecordingError.EncoderInitializationFailed(e.message ?: "Unknown error"),
                    isRecoverable = true
                )
                stopForegroundService()
            }
        }
    }

    private fun handleStopRecording(reason: StopReason) {
        val eng = engine ?: activeEngine
        if (eng == null) {
            stopForegroundService()
            return
        }

        lifecycleScope.launch {
            try {
                eng.stopRecording(reason)
            } catch (e: Exception) {
                Log.e(TAG, "Error stopping recording: ${e.message}", e)
            } finally {
                stopForegroundService()
            }
        }
    }

    private fun handleRotateRecording() {
        val eng = engine ?: activeEngine ?: return
        lifecycleScope.launch {
            eng.rotateSegment()
        }
    }

    private fun stopForegroundService() {
        _isServiceRunning.value = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.i(TAG, "App task removed from Recents. Finalizing active segment cleanly...")
        // Ensure active segment is finalized cleanly so no corrupt video is left behind
        val eng = engine ?: activeEngine
        if (eng != null && _serviceState.value is RecordingState.Recording) {
            lifecycleScope.launch {
                eng.stopRecording(StopReason.USER_REQUESTED)
                stopForegroundService()
            }
        } else {
            stopForegroundService()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        _isServiceRunning.value = false
        releaseWakeLock()
        thermalMonitor?.stopMonitoring()
        thermalMonitor = null
        engine?.release()
        engine = null
        activeEngine = null
        _serviceState.value = RecordingState.Idle
        notificationManager.cancelNotification()
        Log.i(TAG, "RecordingForegroundService destroyed.")
    }

    override fun onBind(intent: Intent): IBinder? {
        super.onBind(intent)
        return null
    }
}
