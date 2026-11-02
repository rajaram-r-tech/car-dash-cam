package com.cardashcam.app.ui.settings

import com.cardashcam.app.data.local.storage.StorageUsageMetrics
import com.cardashcam.app.domain.settings.DashCamSettings

/**
 * Immutable UI state model for the Dashcam Settings screen.
 */
data class SettingsUiState(
    val settings: DashCamSettings = DashCamSettings(),
    val storageUsage: StorageUsageMetrics? = null,
    val storageDirectoryPath: String = "",
    val hasMicrophonePermission: Boolean = false,
    val isRecordingActive: Boolean = false,
    val userMessage: String? = null,
    val showResetConfirmation: Boolean = false,
    val isLoading: Boolean = false
) {
    val formattedStorageUsage: String
        get() {
            val usage = storageUsage ?: return "Calculating storage..."
            val managedGb = usage.totalManagedBytes.toDouble() / (1024 * 1024 * 1024)
            val availableGb = usage.availableBytes.toDouble() / (1024 * 1024 * 1024)
            val quotaGb = settings.maxStorageGigabytes
            return "Dashcam: %.1f GB / %d GB quota (Free disk: %.1f GB)".format(managedGb, quotaGb, availableGb)
        }
}
