package com.framegrab.pro.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Viewport-aware asynchronous filmstrip thumbnail decoder & LRU cache.
 * Mirrors Vivo Albums' VideoThumbnailDecodThread:
 * - Decodes only visible slots + small prefetch margin
 * - Uses fast keyframe seek (OPTION_CLOSEST_SYNC) at overview zoom,
 *   and exact frame seek (OPTION_CLOSEST) when zoomed in!
 */
class FilmstripThumbnailManager(
    private val context: Context,
    private val uri: Uri
) {
    private val decodeDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "FilmstripDecoder").apply { priority = Thread.NORM_PRIORITY - 1 }
    }.asCoroutineDispatcher()

    private val scope = CoroutineScope(SupervisorJob() + decodeDispatcher)
    private var retriever: MediaMetadataRetriever? = null
    private var activeBatchJob: Job? = null

    // Cache up to ~32MB of filmstrip thumbnails
    private val cache = object : LruCache<Long, Bitmap>(32 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    private val _thumbnailVersion = MutableStateFlow(0L)
    val thumbnailVersion: StateFlow<Long> = _thumbnailVersion.asStateFlow()

    @Synchronized
    private fun ensureRetriever(): MediaMetadataRetriever {
        return retriever ?: MediaMetadataRetriever().also {
            it.setDataSource(context, uri)
            retriever = it
        }
    }

    fun getCachedThumbnail(timestampMs: Long): Bitmap? = cache.get(timestampMs)

    /**
     * Requests decoding for the visible [timestampsMs] list.
     * Cancels any previous uncompleted batch so zooming/flinging stays responsive.
     */
    fun requestThumbnails(
        timestampsMs: List<Long>,
        exactFrameMode: Boolean,
        thumbWidthPx: Int = 160,
        thumbHeightPx: Int = 160
    ) {
        val missing = timestampsMs.filter { cache.get(it) == null }
        if (missing.isEmpty()) return

        activeBatchJob?.cancel()
        activeBatchJob = scope.launch {
            val r = runCatching { ensureRetriever() }.getOrNull() ?: return@launch
            val option = if (exactFrameMode) {
                MediaMetadataRetriever.OPTION_CLOSEST
            } else {
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            }

            for (ts in missing) {
                if (!isActiveJob()) break
                if (cache.get(ts) != null) continue

                val bmp = runCatching {
                    val us = ts.coerceAtLeast(0L) * 1000L
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        r.getScaledFrameAtTime(us, option, thumbWidthPx, thumbHeightPx)
                    } else {
                        r.getFrameAtTime(us, option)
                    }
                }.getOrNull()

                if (bmp != null) {
                    cache.put(ts, bmp)
                    _thumbnailVersion.value++
                }
            }
        }
    }

    private fun CoroutineScope.isActiveJob(): Boolean = activeBatchJob?.isActive == true

    fun release() {
        activeBatchJob?.cancel()
        scope.cancel()
        scope.launch(Dispatchers.IO) {
            runCatching { retriever?.release() }
            retriever = null
        }
        cache.evictAll()
        decodeDispatcher.close()
    }
}
