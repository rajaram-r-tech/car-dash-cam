package com.cardashcam.app.power

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.cardashcam.app.domain.power.BlockedStartReason
import com.cardashcam.app.domain.power.CameraStartPermissionChecker

/**
 * Android implementation verifying camera permission and platform background execution rules.
 */
class AndroidCameraStartPermissionChecker(
    private val context: Context,
    private val foregroundTracker: () -> Boolean = { AppForegroundTracker.isAppInForeground }
) : CameraStartPermissionChecker {

    override val isAppInForeground: Boolean
        get() = foregroundTracker()

    override val hasCameraPermission: Boolean
        get() = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

    override fun canStartRecording(): Boolean = getBlockedReason() == null

    override fun getBlockedReason(): BlockedStartReason? {
        if (!hasCameraPermission) {
            return BlockedStartReason.CameraPermissionDenied
        }

        // Under Android 11+ (API 30+), Camera cannot be opened from background execution
        if (!isAppInForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return BlockedStartReason.AppInBackground
        }

        return null
    }
}
