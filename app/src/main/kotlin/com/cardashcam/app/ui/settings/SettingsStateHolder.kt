package com.cardashcam.app.ui.settings

import android.Manifest
import com.cardashcam.app.core.AppResult
import com.cardashcam.app.data.local.storage.StorageUsageMetrics
import com.cardashcam.app.domain.contracts.RecordingMetadataRepository
import com.cardashcam.app.domain.models.RecordingState
import com.cardashcam.app.domain.models.VideoResolution
import com.cardashcam.app.domain.settings.DashCamSettings
import com.cardashcam.app.domain.settings.SettingsRepository
import com.cardashcam.app.storage.StorageMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * State holder for the Settings screen.
 * Decouples Compose UI from persistence, storage calculations, and permission queries.
 */
class SettingsStateHolder(
    private val settingsRepository: SettingsRepository,
    private val recordingStateFlow: StateFlow<RecordingState>,
    private val storageDirectory: File,
    private val storageMonitor: StorageMonitor? = null,
    private val metadataRepository: RecordingMetadataRepository? = null,
    private val permissionChecker: (permission: String) -> Boolean = { false },
    private val coroutineScope: CoroutineScope
) {
    private val _uiState = MutableStateFlow(
        SettingsUiState(
            storageDirectoryPath = storageDirectory.absolutePath,
            hasMicrophonePermission = permissionChecker(Manifest.permission.RECORD_AUDIO)
        )
    )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        // 1. Observe settings repository
        coroutineScope.launch {
            settingsRepository.settings.collectLatest { settings ->
                _uiState.update { it.copy(settings = settings) }
            }
        }

        // 2. Observe active recording state
        coroutineScope.launch {
            recordingStateFlow.collectLatest { recState ->
                val isActive = recState is RecordingState.Recording ||
                        recState is RecordingState.RotatingSegment ||
                        recState is RecordingState.Preparing
                _uiState.update { it.copy(isRecordingActive = isActive) }
            }
        }

        // 3. Load initial storage metrics
        refreshStorageMetrics()
    }

    fun updateMicrophonePermission(granted: Boolean) {
        _uiState.update { it.copy(hasMicrophonePermission = granted) }
    }

    fun refreshStorageMetrics() {
        coroutineScope.launch {
            val monitorStatus = storageMonitor?.queryStorageStatus()
            val available = monitorStatus?.availableBytes ?: storageDirectory.usableSpace
            val totalCap = monitorStatus?.totalBytes ?: storageDirectory.totalSpace

            var managedBytes = 0L
            var segCount = 0
            var protCount = 0

            if (metadataRepository != null) {
                when (val segRes = metadataRepository.getAllSegments()) {
                    is AppResult.Success -> {
                        val segments = segRes.data
                        segCount = segments.size
                        protCount = segments.count { it.isProtected }
                        managedBytes = segments.sumOf { it.fileSizeBytes }
                    }
                    is AppResult.Failure -> { /* use defaults */ }
                }
            }

            val metrics = StorageUsageMetrics(
                totalManagedBytes = managedBytes,
                availableBytes = available,
                totalCapacityBytes = totalCap,
                totalSegmentsCount = segCount,
                protectedSegmentsCount = protCount
            )

            _uiState.update { it.copy(storageUsage = metrics) }
        }
    }

    fun setResolution(resolution: VideoResolution) {
        updateSettingInternal("Resolution updated") { it.copy(resolution = resolution) }
    }

    fun setFrameRate(fps: Int) {
        updateSettingInternal("Frame rate updated") { it.copy(frameRate = fps) }
    }

    fun setSegmentDurationMinutes(minutes: Int) {
        updateSettingInternal("Segment duration updated") { it.copy(segmentDurationMinutes = minutes) }
    }

    fun setAudioEnabled(enabled: Boolean, onPermissionRequired: () -> Unit = {}) {
        if (enabled && !permissionChecker(Manifest.permission.RECORD_AUDIO)) {
            onPermissionRequired()
        }
        updateSettingInternal(if (enabled) "Audio recording enabled" else "Audio recording disabled") {
            it.copy(isAudioEnabled = enabled)
        }
    }

    fun setLoopRecordingEnabled(enabled: Boolean) {
        val msg = if (enabled) {
            "Loop recording enabled (FIFO auto-cleanup active)"
        } else {
            "Loop recording disabled. Old footage will NOT be automatically deleted."
        }
        updateSettingInternal(msg) { it.copy(isLoopRecordingEnabled = enabled) }
    }

    fun setMaxStorageGigabytes(quotaGb: Int) {
        updateSettingInternal("Storage quota set to $quotaGb GB") {
            it.copy(maxStorageGigabytes = quotaGb)
        }
    }

    fun setAutoRecordingEnabled(enabled: Boolean) {
        val msg = if (enabled) {
            "Auto-recording enabled on power connection"
        } else {
            "Auto-recording disabled"
        }
        updateSettingInternal(msg) { it.copy(isAutoRecordingEnabled = enabled) }
    }

    fun setDisconnectGracePeriodSeconds(seconds: Int) {
        updateSettingInternal("Power disconnect stop delay set to ${seconds}s") {
            it.copy(disconnectGracePeriodSeconds = seconds)
        }
    }

    fun requestResetDefaults() {
        _uiState.update { it.copy(showResetConfirmation = true) }
    }

    fun dismissResetDefaults() {
        _uiState.update { it.copy(showResetConfirmation = false) }
    }

    fun confirmResetDefaults() {
        _uiState.update { it.copy(showResetConfirmation = false) }
        coroutineScope.launch {
            when (val res = settingsRepository.resetToDefaults()) {
                is AppResult.Success -> {
                    _uiState.update {
                        it.copy(userMessage = "Settings restored to defaults")
                    }
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(userMessage = "Failed to reset settings: ${res.error.message}")
                    }
                }
            }
        }
    }

    fun dismissUserMessage() {
        _uiState.update { it.copy(userMessage = null) }
    }

    private fun updateSettingInternal(
        successLabel: String,
        transform: (DashCamSettings) -> DashCamSettings
    ) {
        coroutineScope.launch {
            when (val res = settingsRepository.updateSettings(transform)) {
                is AppResult.Success -> {
                    val notice = if (_uiState.value.isRecordingActive) {
                        "$successLabel (Applies on next recording session or segment boundary)"
                    } else {
                        successLabel
                    }
                    _uiState.update { it.copy(userMessage = notice) }
                }
                is AppResult.Failure -> {
                    _uiState.update {
                        it.copy(userMessage = "Failed to save setting: ${res.error.message}")
                    }
                }
            }
        }
    }
}
