package com.cardashcam.app.domain.settings

import com.cardashcam.app.core.AppResult
import kotlinx.coroutines.flow.StateFlow

/**
 * Repository interface for managing and persisting dashcam configuration settings.
 */
interface SettingsRepository {
    /**
     * Observable stream of current dashcam settings.
     */
    val settings: StateFlow<DashCamSettings>

    /**
     * Synchronously/asynchronously fetches the current settings snapshot.
     */
    suspend fun getSettings(): DashCamSettings

    /**
     * Atomically validates, applies, and persists an updated settings snapshot.
     */
    suspend fun updateSettings(transform: (DashCamSettings) -> DashCamSettings): AppResult<DashCamSettings>

    /**
     * Resets all settings to their project-established defaults.
     */
    suspend fun resetToDefaults(): AppResult<DashCamSettings>
}
