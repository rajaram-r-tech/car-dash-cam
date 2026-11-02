package com.cardashcam.app.recording

import com.cardashcam.app.core.AppError
import com.cardashcam.app.core.AppResult
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Manages staging and finalized recording file paths.
 * Guarantees that partial or unfinalized files are never exposed as completed MP4 recordings.
 */
class OutputFileManager(
    private val baseDirectory: File
) {
    companion object {
        const val PREFIX = "DASHCAM_"
        const val STAGING_SUFFIX = ".tmp.mp4"
        const val FINAL_SUFFIX = ".mp4"
        const val CORRUPT_SUFFIX = ".corrupted.mp4"
    }

    init {
        if (!baseDirectory.exists()) {
            baseDirectory.mkdirs()
        }
    }

    fun createStagingFile(sequenceNumber: Int, timestampUtc: Long = System.currentTimeMillis()): AppResult<File> {
        return try {
            val dateStr = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampUtc))
            val uniqueToken = UUID.randomUUID().toString().take(6)
            val fileName = "${PREFIX}${dateStr}_seq${sequenceNumber}_${uniqueToken}${STAGING_SUFFIX}"
            val file = File(baseDirectory, fileName)
            if (file.exists()) {
                file.delete()
            }
            AppResult.Success(file)
        } catch (e: Exception) {
            AppResult.Failure(AppError.StorageUnavailable("Failed to create staging file: ${e.message}"))
        }
    }

    fun finalizeFile(stagingFile: File, isSuccessful: Boolean): AppResult<File> {
        if (!stagingFile.exists()) {
            return AppResult.Failure(AppError.StorageUnavailable("Staging file does not exist: ${stagingFile.absolutePath}"))
        }

        if (stagingFile.length() == 0L || !isSuccessful) {
            val corruptName = stagingFile.name.replace(STAGING_SUFFIX, CORRUPT_SUFFIX)
            val corruptFile = File(baseDirectory, corruptName)
            stagingFile.renameTo(corruptFile)
            return AppResult.Failure(
                AppError.StorageUnavailable("Output file is incomplete or empty (size: ${stagingFile.length()} bytes)")
            )
        }

        val finalName = stagingFile.name.replace(STAGING_SUFFIX, FINAL_SUFFIX)
        val finalFile = File(baseDirectory, finalName)

        val renamed = stagingFile.renameTo(finalFile)
        return if (renamed) {
            AppResult.Success(finalFile)
        } else {
            AppResult.Failure(AppError.StorageUnavailable("Failed to rename staging file to ${finalFile.name}"))
        }
    }

    fun cleanupStaging(stagingFile: File?) {
        if (stagingFile != null && stagingFile.exists()) {
            stagingFile.delete()
        }
    }
}
