package com.cardashcam.app.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.util.Log
import com.cardashcam.app.domain.power.ChargingStateDetector
import com.cardashcam.app.domain.power.ChargingStatus
import com.cardashcam.app.domain.power.PowerSource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Android implementation of ChargingStateDetector leveraging BatteryManager and system broadcasts.
 */
class AndroidChargingStateDetector(
    private val context: Context,
    private val clock: () -> Long = { System.currentTimeMillis() }
) : ChargingStateDetector {

    companion object {
        private const val TAG = "ChargingDetector"
    }

    private val _chargingStatus = MutableStateFlow(queryCurrentStatus())
    override val chargingStatus: StateFlow<ChargingStatus> = _chargingStatus.asStateFlow()

    private var isReceiverRegistered = false

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            Log.d(TAG, "Received power broadcast: $action")
            // Always query the latest authoritative battery state to avoid stale/out-of-order broadcasts
            val latest = queryCurrentStatus()
            _chargingStatus.value = latest
        }
    }

    override fun queryCurrentStatus(): ChargingStatus {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val batteryIntent = try {
            context.registerReceiver(null, filter)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to query sticky battery intent: ${e.message}")
            null
        }

        val plugged = batteryIntent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val isConnected = plugged > 0

        val source = when (plugged) {
            BatteryManager.BATTERY_PLUGGED_AC -> PowerSource.AC
            BatteryManager.BATTERY_PLUGGED_USB -> PowerSource.USB
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> PowerSource.WIRELESS
            else -> if (isConnected) PowerSource.OTHER else PowerSource.NONE
        }

        return ChargingStatus(
            isConnected = isConnected,
            powerSource = source,
            timestampUtc = clock()
        )
    }

    override fun startMonitoring() {
        if (isReceiverRegistered) return

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(powerReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                context.registerReceiver(powerReceiver, filter)
            }
            isReceiverRegistered = true
            Log.i(TAG, "Started monitoring power broadcasts.")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to register power receiver: ${e.message}", e)
        }

        // Reconcile status immediately upon registration
        _chargingStatus.value = queryCurrentStatus()
    }

    override fun stopMonitoring() {
        if (!isReceiverRegistered) return
        try {
            context.unregisterReceiver(powerReceiver)
            isReceiverRegistered = false
            Log.i(TAG, "Stopped monitoring power broadcasts.")
        } catch (e: Exception) {
            Log.w(TAG, "Error unregistering power receiver: ${e.message}")
        }
    }
}
