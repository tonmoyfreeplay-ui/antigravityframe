package com.framegrab.pro.engine

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class VideoMetadata(
    val uri: Uri,
    val displayName: String,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val durationMs: Long,
    val frameRate: Float,
    val codec: String,
    val isHdr: Boolean,
    val bitrateBps: Long
) {
    val orientedWidth: Int
        get() = if (rotation == 90 || rotation == 270) height else width

    val orientedHeight: Int
        get() = if (rotation == 90 || rotation == 270) width else height

    val resolutionLabel: String
        get() {
            val maxDim = maxOf(orientedWidth, orientedHeight)
            return when {
                maxDim >= 7680 -> "8K"
                maxDim >= 3840 -> "4K"
                maxDim >= 2560 -> "2K"
                maxDim >= 1920 -> "1080p"
                maxDim >= 1280 -> "720p"
                else -> "${orientedWidth}×${orientedHeight}"
            }
        }

    val frameDurationMs: Float
        get() = if (frameRate > 0f) 1000f / frameRate else 33.333f

    val totalFrames: Long
        get() = ((durationMs / 1000.0) * frameRate).toLong().coerceAtLeast(1L)

    companion object {
        suspend fun extract(context: Context, uri: Uri): VideoMetadata = withContext(Dispatchers.IO) {
            val retriever = MediaMetadataRetriever()
            var width = 0
            var height = 0
            var rotation = 0
            var durationMs = 0L
            var frameRate = 30f
            var bitrate = 0L
            var codec = "VIDEO"
            var isHdr = false

            try {
                retriever.setDataSource(context, uri)
                width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val count = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
                    if (count != null && count > 0 && durationMs > 0) {
                        frameRate = (count * 1000f) / durationMs.toFloat()
                    }
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val colorStd = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_STANDARD)?.toIntOrNull()
                    val colorTransfer = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull()
                    // BT.2020 (6) or PQ (6) / HLG (7)
                    isHdr = colorStd == MediaFormat.COLOR_STANDARD_BT2020 ||
                        colorTransfer == MediaFormat.COLOR_TRANSFER_ST2084 ||
                        colorTransfer == MediaFormat.COLOR_TRANSFER_HLG
                }
            } finally {
                retriever.release()
            }

            // Refine codec & exact FPS via MediaExtractor
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/")) {
                        codec = mime.removePrefix("video/").uppercase()
                            .replace("HEVC", "H.265")
                            .replace("AVC", "H.264")
                            .replace("AV01", "AV1")
                        if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                            val fps = runCatching { format.getFloat(MediaFormat.KEY_FRAME_RATE) }.getOrNull()
                                ?: runCatching { format.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull()
                            if (fps != null && fps > 0f) frameRate = fps
                        }
                        if (width == 0 && format.containsKey(MediaFormat.KEY_WIDTH)) {
                            width = format.getInteger(MediaFormat.KEY_WIDTH)
                        }
                        if (height == 0 && format.containsKey(MediaFormat.KEY_HEIGHT)) {
                            height = format.getInteger(MediaFormat.KEY_HEIGHT)
                        }
                        break
                    }
                }
            } catch (_: Throwable) {
                // Fallback to retriever metadata only
            } finally {
                extractor.release()
            }

            val name = queryDisplayName(context, uri) ?: "video_${System.currentTimeMillis()}"
            VideoMetadata(
                uri = uri,
                displayName = name,
                width = width,
                height = height,
                rotation = rotation,
                durationMs = durationMs.coerceAtLeast(1L),
                frameRate = frameRate.coerceIn(1f, 240f),
                codec = codec,
                isHdr = isHdr,
                bitrateBps = bitrate
            )
        }

        private fun queryDisplayName(context: Context, uri: Uri): String? {
            if (uri.scheme == "content") {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return c.getString(idx)
                    }
                }
            }
            return uri.lastPathSegment?.substringAfterLast('/')
        }
    }
}
