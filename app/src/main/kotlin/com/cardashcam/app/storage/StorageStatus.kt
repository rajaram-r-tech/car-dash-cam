package com.cardashcam.app.storage

import android.os.StatFs
import java.io.File
import java.util.Locale

/**
 * Snapshot of local storage capacity, used space, and threshold health flags.
 */
data class StorageStatus(
    val availableBytes: Long,
    val totalBytes: Long,
    val isLowStorage: Boolean,
    val isStorageCritical: Boolean
) {
    val availableMb: Long
        get() = availableBytes / (1024 * 1024)

    val availableGb: Double
        get() = availableBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

    val totalGb: Double
        get() = totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)

    val usedPercentage: Int
        get() = if (totalBytes > 0) {
            (((totalBytes - availableBytes) * 100) / totalBytes).toInt()
        } else 0

    fun formatAvailable(): String {
        return if (availableGb >= 1.0) {
            String.format(Locale.US, "%.1f GB Free", availableGb)
        } else {
            String.format(Locale.US, "%d MB Free", availableMb)
        }
    }
}

/**
 * Abstraction for querying real storage filesystem capacity and thresholds.
 */
interface StorageMonitor {
    fun queryStorageStatus(): StorageStatus

    companion object {
        const val LOW_STORAGE_THRESHOLD_BYTES = 1000L * 1024 * 1024 // 1 GB
        const val CRITICAL_STORAGE_THRESHOLD_BYTES = 200L * 1024 * 1024 // 200 MB
    }
}

/**
 * Android implementation using StatFs on the recording sandbox directory.
 */
class AndroidStorageMonitor(
    private val storageDirectory: File
) : StorageMonitor {

    override fun queryStorageStatus(): StorageStatus {
        return try {
            if (!storageDirectory.exists()) {
                storageDirectory.mkdirs()
            }
            val statFs = StatFs(storageDirectory.absolutePath)
            val available = statFs.availableBytes
            val total = statFs.totalBytes

            StorageStatus(
                availableBytes = available,
                totalBytes = total,
                isLowStorage = available < StorageMonitor.LOW_STORAGE_THRESHOLD_BYTES,
                isStorageCritical = available < StorageMonitor.CRITICAL_STORAGE_THRESHOLD_BYTES
            )
        } catch (e: Exception) {
            StorageStatus(
                availableBytes = 0L,
                totalBytes = 0L,
                isLowStorage = true,
                isStorageCritical = true
            )
        }
    }
}
