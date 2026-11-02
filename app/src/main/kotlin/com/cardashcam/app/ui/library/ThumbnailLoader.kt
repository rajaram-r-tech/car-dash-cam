package com.cardashcam.app.ui.library

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.util.LruCache
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Interface for loading and caching video thumbnail bitmaps lazily.
 */
interface ThumbnailLoader {
    suspend fun loadThumbnail(filePath: String): Bitmap?
    fun clearCache()
}

/**
 * Production thumbnail loader utilizing Android's [MediaMetadataRetriever]
 * and an in-memory [LruCache] to prevent repeated disk I/O and OOM exceptions.
 */
class AndroidThumbnailLoader(
    maxCacheSize: Int = 50,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ThumbnailLoader {

    private val cache = object : LruCache<String, Bitmap>(maxCacheSize) {
        override fun sizeOf(key: String, value: Bitmap): Int = 1
    }

    override suspend fun loadThumbnail(filePath: String): Bitmap? = withContext(ioDispatcher) {
        // 1. Check memory cache first
        cache.get(filePath)?.let { return@withContext it }

        val file = File(filePath)
        if (!file.exists() || file.length() == 0L) {
            return@withContext null
        }

        // 2. Extract frame safely via MediaMetadataRetriever
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            // Extract frame at 1s mark (or closest sync keyframe)
            val bitmap = retriever.getFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            ) ?: retriever.frameAtTime

            if (bitmap != null) {
                // Scale down thumbnail to max 320x180 to conserve memory
                val scaled = if (bitmap.width > 320 || bitmap.height > 180) {
                    val scaleFactor = minOf(320f / bitmap.width, 180f / bitmap.height)
                    Bitmap.createScaledBitmap(
                        bitmap,
                        (bitmap.width * scaleFactor).toInt().coerceAtLeast(1),
                        (bitmap.height * scaleFactor).toInt().coerceAtLeast(1),
                        true
                    )
                } else {
                    bitmap
                }
                cache.put(filePath, scaled)
                scaled
            } else {
                null
            }
        } catch (e: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (ignored: Exception) {
            }
        }
    }

    override fun clearCache() {
        cache.evictAll()
    }
}
