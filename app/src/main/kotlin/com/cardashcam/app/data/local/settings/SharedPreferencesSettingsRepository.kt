package com.cardashcam.app.data.local.settings

import android.content.Context
import android.content.SharedPreferences
import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.domain.power.AutoRecordingPreferences
import com.cardashcam.app.domain.settings.DashCamSettings
import com.cardashcam.app.domain.settings.SettingsRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * SharedPreferences-backed implementation of SettingsRepository and AutoRecordingPreferences.
 * Provides thread-safe, reactive, validated persistence across application process restarts.
 */
class SharedPreferencesSettingsRepository(
    private val prefs: SharedPreferences,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : SettingsRepository, AutoRecordingPreferences {

    constructor(
        context: Context,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        prefsName: String = DEFAULT_PREFS_NAME
    ) : this(
        prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE),
        ioDispatcher = ioDispatcher
    )

    companion object {
        const val DEFAULT_PREFS_NAME = "dashcam_settings_prefs"

        private const val KEY_RESOLUTION = "key_resolution"
        private const val KEY_FRAME_RATE = "key_frame_rate"
        private const val KEY_SEGMENT_DURATION_MINUTES = "key_segment_duration_minutes"
        private const val KEY_AUDIO_ENABLED = "key_audio_enabled"
        private const val KEY_LOOP_RECORDING_ENABLED = "key_loop_recording_enabled"
        private const val KEY_MAX_STORAGE_GB = "key_max_storage_gb"
        private const val KEY_AUTO_RECORDING_ENABLED = "key_auto_recording_enabled"
        private const val KEY_DISCONNECT_GRACE_PERIOD_SECONDS = "key_disconnect_grace_period_seconds"
        private const val KEY_MANUAL_STOP_OVERRIDE = "key_manual_stop_override"
    }

    private val mutex = Mutex()
    private val _settings = MutableStateFlow(readFromPreferences())
    override val settings: StateFlow<DashCamSettings> = _settings.asStateFlow()

    // Flag for test injection of persistence failures
    @Volatile
    var failOnWrite = false

    // AutoRecordingPreferences implementation for direct coordinator integration
    override var isAutoRecordingEnabled: Boolean
        get() = _settings.value.isAutoRecordingEnabled
        set(value) {
            val updated = _settings.value.copy(isAutoRecordingEnabled = value)
            saveSettingsSynchronously(updated)
        }

    override var disconnectGracePeriodSeconds: Int
        get() = _settings.value.disconnectGracePeriodSeconds
        set(value) {
            val updated = _settings.value.copy(disconnectGracePeriodSeconds = value)
            saveSettingsSynchronously(updated)
        }

    override var isManualStopOverrideActive: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_STOP_OVERRIDE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_MANUAL_STOP_OVERRIDE, value).apply()
        }

    override suspend fun getSettings(): DashCamSettings = withContext(ioDispatcher) {
        _settings.value
    }

    override suspend fun updateSettings(transform: (DashCamSettings) -> DashCamSettings): AppResult<DashCamSettings> =
        mutex.withLock {
            withContext(ioDispatcher) {
                try {
                    if (failOnWrite) {
                        return@withContext AppResult.Failure(
                            AppError.StorageUnavailable("Simulated settings persistence write failure")
                        )
                    }

                    val current = _settings.value
                    val modified = transform(current)

                    // Validate
                    val validationResult = modified.validate()
                    if (validationResult is AppResult.Failure) {
                        return@withContext validationResult
                    }

                    val sanitized = modified.sanitize()
                    writeToPreferences(sanitized)
                    _settings.value = sanitized

                    AppResult.Success(sanitized)
                } catch (e: Exception) {
                    AppResult.Failure(
                        AppError.StorageUnavailable("Failed to update settings: ${e.message}")
                    )
                }
            }
        }

    override suspend fun resetToDefaults(): AppResult<DashCamSettings> =
        updateSettings { DashCamSettings() }

    private fun readFromPreferences(): DashCamSettings {
        try {
            val resName = prefs.getString(KEY_RESOLUTION, DashCamSettings.DEFAULT_RESOLUTION.name)
            val resolution = try {
                VideoResolution.valueOf(resName ?: DashCamSettings.DEFAULT_RESOLUTION.name)
            } catch (_: Exception) {
                DashCamSettings.DEFAULT_RESOLUTION
            }

            val fps = prefs.getInt(KEY_FRAME_RATE, DashCamSettings.DEFAULT_FRAME_RATE)
            val duration = prefs.getInt(KEY_SEGMENT_DURATION_MINUTES, DashCamSettings.DEFAULT_SEGMENT_DURATION_MINUTES)
            val audio = prefs.getBoolean(KEY_AUDIO_ENABLED, DashCamSettings.DEFAULT_AUDIO_ENABLED)
            val loop = prefs.getBoolean(KEY_LOOP_RECORDING_ENABLED, DashCamSettings.DEFAULT_LOOP_RECORDING_ENABLED)
            val storageGb = prefs.getInt(KEY_MAX_STORAGE_GB, DashCamSettings.DEFAULT_MAX_STORAGE_GB)
            val autoRec = prefs.getBoolean(KEY_AUTO_RECORDING_ENABLED, DashCamSettings.DEFAULT_AUTO_RECORDING_ENABLED)
            val graceSec = prefs.getInt(KEY_DISCONNECT_GRACE_PERIOD_SECONDS, DashCamSettings.DEFAULT_DISCONNECT_GRACE_PERIOD_SECONDS)

            val candidate = DashCamSettings(
                resolution = resolution,
                frameRate = fps,
                segmentDurationMinutes = duration,
                isAudioEnabled = audio,
                isLoopRecordingEnabled = loop,
                maxStorageGigabytes = storageGb,
                isAutoRecordingEnabled = autoRec,
                disconnectGracePeriodSeconds = graceSec
            )

            return candidate.sanitize()
        } catch (_: Exception) {
            return DashCamSettings()
        }
    }

    private fun writeToPreferences(s: DashCamSettings) {
        prefs.edit()
            .putString(KEY_RESOLUTION, s.resolution.name)
            .putInt(KEY_FRAME_RATE, s.frameRate)
            .putInt(KEY_SEGMENT_DURATION_MINUTES, s.segmentDurationMinutes)
            .putBoolean(KEY_AUDIO_ENABLED, s.isAudioEnabled)
            .putBoolean(KEY_LOOP_RECORDING_ENABLED, s.isLoopRecordingEnabled)
            .putInt(KEY_MAX_STORAGE_GB, s.maxStorageGigabytes)
            .putBoolean(KEY_AUTO_RECORDING_ENABLED, s.isAutoRecordingEnabled)
            .putInt(KEY_DISCONNECT_GRACE_PERIOD_SECONDS, s.disconnectGracePeriodSeconds)
            .apply()
    }

    private fun saveSettingsSynchronously(s: DashCamSettings) {
        val sanitized = s.sanitize()
        writeToPreferences(sanitized)
        _settings.value = sanitized
    }
}
