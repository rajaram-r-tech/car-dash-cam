package com.cardashcam.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.cardashcam.app.MainActivity
import com.cardashcam.app.domain.models.RecordingState

/**
 * Manages notification channels and truthful persistent recording notifications.
 */
class DashCamNotificationManager(
    private val context: Context
) {
    companion object {
        const val CHANNEL_ID = "dashcam_recording_channel_v2"
        const val CHANNEL_NAME = "Dashcam Recording"
        const val NOTIFICATION_ID = 1001

        const val ACTION_STOP = "com.cardashcam.app.action.STOP_RECORDING"
        const val ACTION_START = "com.cardashcam.app.action.START_RECORDING"
        const val ACTION_ROTATE = "com.cardashcam.app.action.ROTATE_RECORDING"
    }

    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    init {
        createNotificationChannel()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Ongoing dashcam video capture notifications"
                setShowBadge(true)
            }
            notificationManager.createNotificationChannel(channel)
        }
    }

    fun buildNotification(state: RecordingState): Notification {
        val contentIntent = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            context,
            1,
            Intent(context, RecordingForegroundService::class.java).apply {
                action = ACTION_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Car Dashcam")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)

        when (state) {
            is RecordingState.Idle -> {
                builder.setContentText("Ready to record")
                    .setOngoing(false)
            }
            is RecordingState.Preparing -> {
                builder.setContentText("Initializing camera capture...")
                    .addAction(android.R.drawable.ic_media_pause, "Cancel", stopIntent)
            }
            is RecordingState.Recording -> {
                val segText = "Segment #${state.activeSegment.sequenceNumber}"
                builder.setContentText("Recording active • $segText")
                    .addAction(android.R.drawable.ic_media_pause, "Stop Recording", stopIntent)
            }
            is RecordingState.RotatingSegment -> {
                builder.setContentText("Rotating segment #${state.finalizingSegment.sequenceNumber}...")
                    .addAction(android.R.drawable.ic_media_pause, "Stop", stopIntent)
            }
            is RecordingState.Stopping -> {
                builder.setContentText("Finalizing video segment...")
            }
            is RecordingState.Error -> {
                builder.setContentText("Recording error: ${state.error.message}")
                    .setOngoing(false)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Dismiss", stopIntent)
            }
            is RecordingState.RecoveryRequired -> {
                builder.setContentText("Recovery required: ${state.reason}")
                    .setOngoing(false)
            }
        }

        return builder.build()
    }

    fun updateNotification(state: RecordingState) {
        notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
    }

    fun cancelNotification() {
        notificationManager.cancel(NOTIFICATION_ID)
    }
}
