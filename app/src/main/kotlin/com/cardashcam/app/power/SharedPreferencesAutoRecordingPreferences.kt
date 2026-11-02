package com.cardashcam.app.power

import android.content.Context
import android.content.SharedPreferences
import com.cardashcam.app.domain.power.AutoRecordingPreferences

/**
 * SharedPreferences-backed persistence for AutoRecordingPreferences.
 */
class SharedPreferencesAutoRecordingPreferences(
    context: Context
) : AutoRecordingPreferences {

    companion object {
        private const val PREFS_NAME = "dashcam_auto_recording_prefs"
        private const val KEY_AUTO_RECORDING_ENABLED = "key_auto_recording_enabled"
        private const val KEY_GRACE_PERIOD_SECONDS = "key_grace_period_seconds"
        private const val KEY_MANUAL_STOP_OVERRIDE = "key_manual_stop_override"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var isAutoRecordingEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_RECORDING_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_RECORDING_ENABLED, value).apply()

    override var disconnectGracePeriodSeconds: Int
        get() = prefs.getInt(KEY_GRACE_PERIOD_SECONDS, AutoRecordingPreferences.DEFAULT_GRACE_PERIOD_SECONDS)
        set(value) = prefs.edit().putInt(KEY_GRACE_PERIOD_SECONDS, value).apply()

    override var isManualStopOverrideActive: Boolean
        get() = prefs.getBoolean(KEY_MANUAL_STOP_OVERRIDE, false)
        set(value) = prefs.edit().putBoolean(KEY_MANUAL_STOP_OVERRIDE, value).apply()
}
