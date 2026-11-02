package com.cardashcam.app.data.permissions

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.cardashcam.app.domain.permissions.DashCamPermission
import com.cardashcam.app.domain.permissions.DashCamPermissionState
import com.cardashcam.app.domain.permissions.PermissionChecker

/**
 * Android implementation of PermissionChecker adhering to platform security boundaries,
 * scoped storage rules, and API level requirements.
 */
class AndroidPermissionChecker(
    private val context: Context,
    private val activityProvider: () -> Activity? = { null }
) : PermissionChecker {

    override fun hasPermission(permission: DashCamPermission): Boolean {
        return when (permission) {
            DashCamPermission.CAMERA -> {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
            DashCamPermission.MICROPHONE -> {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            }
            DashCamPermission.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    // Pre-Android 13 permissions were granted automatically at installation
                    true
                }
            }
        }
    }

    override fun shouldShowRationale(permission: DashCamPermission): Boolean {
        val activity = activityProvider() ?: return false
        val manifestPerm = when (permission) {
            DashCamPermission.CAMERA -> Manifest.permission.CAMERA
            DashCamPermission.MICROPHONE -> Manifest.permission.RECORD_AUDIO
            DashCamPermission.NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.POST_NOTIFICATIONS
                } else {
                    return false
                }
            }
        }
        return ActivityCompat.shouldShowRequestPermissionRationale(activity, manifestPerm)
    }

    override fun getPermissionState(): DashCamPermissionState {
        val hasCam = hasPermission(DashCamPermission.CAMERA)
        val hasMic = hasPermission(DashCamPermission.MICROPHONE)
        val hasNotif = hasPermission(DashCamPermission.NOTIFICATIONS)

        val activity = activityProvider()
        val isCamPermDenied = if (!hasCam && activity != null) {
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
        } else {
            false
        }

        val isMicPermDenied = if (!hasMic && activity != null) {
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)
        } else {
            false
        }

        return DashCamPermissionState(
            hasCameraPermission = hasCam,
            hasMicrophonePermission = hasMic,
            hasNotificationPermission = hasNotif,
            isCameraPermanentlyDenied = isCamPermDenied,
            isMicrophonePermanentlyDenied = isMicPermDenied
        )
    }

    companion object {
        /**
         * Builds an intent navigating directly to this application's Android system settings screen.
         */
        fun createAppSettingsIntent(context: Context): Intent {
            return Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }
}
