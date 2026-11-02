package com.cardashcam.app.thermal

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

/**
 * Domain-level thermal status representation for dashcam operating conditions.
 */
enum class ThermalStatus {
    /** Device temperature is normal; standard performance. */
    NORMAL,

    /** Device is slightly warm; no action needed. */
    MODERATE,

    /** High temperature; frame throttling or cooling alerts may be surfaced. */
    SEVERE,

    /** Critical temperature; immediate safe recording stop to protect hardware and footage. */
    CRITICAL
}

/**
 * Interface for observing platform thermal status.
 */
interface ThermalMonitor {
    val currentStatus: StateFlow<ThermalStatus>
    fun startMonitoring()
    fun stopMonitoring()
}

/**
 * Android implementation using [PowerManager.OnThermalStatusChangedListener] on API 29+.
 * Gracefully provides NORMAL fallback on API < 29.
 */
class AndroidThermalMonitor(
    private val context: Context,
    private val executor: Executor = ContextCompat.getMainExecutor(context)
) : ThermalMonitor {

    companion object {
        private const val TAG = "ThermalMonitor"
    }

    private val _currentStatus = MutableStateFlow(ThermalStatus.NORMAL)
    override val currentStatus: StateFlow<ThermalStatus> = _currentStatus.asStateFlow()

    private var powerManager: PowerManager? = null
    private var thermalListener: PowerManager.OnThermalStatusChangedListener? = null
    private var isMonitoring = false

    override fun startMonitoring() {
        if (isMonitoring) return
        isMonitoring = true

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                powerManager = pm
                if (pm != null) {
                    val initialStatus = pm.currentThermalStatus
                    _currentStatus.value = mapThermalStatus(initialStatus)

                    val listener = PowerManager.OnThermalStatusChangedListener { status ->
                        val mapped = mapThermalStatus(status)
                        Log.i(TAG, "Thermal status changed: platform=$status, domain=$mapped")
                        _currentStatus.value = mapped
                    }
                    thermalListener = listener
                    pm.addThermalStatusListener(executor, listener)
                    Log.d(TAG, "Registered PowerManager thermal status listener")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to register thermal status listener: ${e.message}")
            }
        }
    }

    override fun stopMonitoring() {
        if (!isMonitoring) return
        isMonitoring = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val pm = powerManager
                val listener = thermalListener
                if (pm != null && listener != null) {
                    pm.removeThermalStatusListener(listener)
                    Log.d(TAG, "Unregistered PowerManager thermal status listener")
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed to remove thermal status listener: ${e.message}")
            } finally {
                thermalListener = null
                powerManager = null
            }
        }
    }

    private fun mapThermalStatus(platformStatus: Int): ThermalStatus {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return when (platformStatus) {
                PowerManager.THERMAL_STATUS_NONE,
                PowerManager.THERMAL_STATUS_LIGHT -> ThermalStatus.NORMAL
                PowerManager.THERMAL_STATUS_MODERATE -> ThermalStatus.MODERATE
                PowerManager.THERMAL_STATUS_SEVERE -> ThermalStatus.SEVERE
                PowerManager.THERMAL_STATUS_CRITICAL,
                PowerManager.THERMAL_STATUS_EMERGENCY,
                PowerManager.THERMAL_STATUS_SHUTDOWN -> ThermalStatus.CRITICAL
                else -> ThermalStatus.NORMAL
            }
        }
        return ThermalStatus.NORMAL
    }
}
