package com.framegrab.pro.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class CaptureFormat(val label: String, val extension: String, val mimeType: String) {
    PNG_LOSSLESS("PNG Lossless", "png", "image/png"),
    JPEG_MAX("JPEG 100%", "jpg", "image/jpeg"),
    WEBP_LOSSLESS("WebP Lossless", "webp", "image/webp")
}

data class CapturedFrameResult(
    val savedUri: Uri,
    val width: Int,
    val height: Int,
    val timestampMs: Long,
    val format: CaptureFormat,
    val fileSizeBytes: Long
)

object OriginalFrameExtractor {

    /**
     * Extracts a single frame at [timestampMs] in full native video resolution (zero downscaling)
     * and writes it to MediaStore under Pictures/FrameGrab.
     */
    suspend fun captureAndSave(
        context: Context,
        metadata: VideoMetadata,
        timestampMs: Long,
        format: CaptureFormat
    ): CapturedFrameResult = withContext(Dispatchers.IO) {
        val bitmap = extractFullResBitmap(context, metadata.uri, timestampMs)
            ?: error("Could not decode frame at ${timestampMs}ms")

        try {
            saveBitmapToGallery(context, bitmap, metadata, timestampMs, format)
        } finally {
            if (!bitmap.isRecycled) bitmap.recycle()
        }
    }

    /**
     * Extracts [count] consecutive frames centered around [centerTimestampMs] for burst selection,
     * scaled down only if requested for preview, or full-res when saving.
     */
    suspend fun extractBurstPreviewFrames(
        context: Context,
        metadata: VideoMetadata,
        centerTimestampMs: Long,
        count: Int = 5
    ): List<Pair<Long, Bitmap>> = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        val results = mutableListOf<Pair<Long, Bitmap>>()
        val stepMs = metadata.frameDurationMs.toLong().coerceAtLeast(16L)
        val half = count / 2

        try {
            retriever.setDataSource(context, metadata.uri)
            for (offset in -half..half) {
                val ts = (centerTimestampMs + offset * stepMs).coerceIn(0L, metadata.durationMs)
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        ts * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST,
                        720,
                        720
                    )
                } else {
                    retriever.getFrameAtTime(ts * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                }
                if (bmp != null) {
                    results.add(ts to bmp)
                }
            }
        } finally {
            retriever.release()
        }
        results
    }

    fun extractFullResBitmap(
        context: Context,
        uri: Uri,
        timestampMs: Long
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val timeUs = timestampMs.coerceAtLeast(0L) * 1000L
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val params = MediaMetadataRetriever.BitmapParams().apply {
                    preferredConfig = Bitmap.Config.ARGB_8888
                }
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST, params)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, params)
            } else {
                retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            retriever.release()
        }
    }

    private fun saveBitmapToGallery(
        context: Context,
        bitmap: Bitmap,
        metadata: VideoMetadata,
        timestampMs: Long,
        format: CaptureFormat
    ): CapturedFrameResult {
        val baseName = metadata.displayName.substringBeforeLast('.').replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val fileName = "${baseName}_${timestampMs}ms_${stamp}.${format.extension}"

        val baos = ByteArrayOutputStream()
        when (format) {
            CaptureFormat.PNG_LOSSLESS -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
            CaptureFormat.JPEG_MAX -> bitmap.compress(Bitmap.CompressFormat.JPEG, 100, baos)
            CaptureFormat.WEBP_LOSSLESS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, 100, baos)
                } else {
                    @Suppress("DEPRECATION")
                    bitmap.compress(Bitmap.CompressFormat.WEBP, 100, baos)
                }
            }
        }
        val bytes = baos.toByteArray()

        val resolver = context.contentResolver
        val contentValues = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, format.mimeType)
            put(MediaStore.Images.Media.WIDTH, bitmap.width)
            put(MediaStore.Images.Media.HEIGHT, bitmap.height)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/FrameGrab")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val itemUri = resolver.insert(collection, contentValues)
            ?: error("Failed to create MediaStore entry")

        resolver.openOutputStream(itemUri)?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: error("Failed to open output stream")

        // Tag EXIF metadata for JPEG/WebP/PNG where supported
        if (format == CaptureFormat.JPEG_MAX) {
            runCatching {
                resolver.openFileDescriptor(itemUri, "rw")?.use { pfd ->
                    val exif = ExifInterface(pfd.fileDescriptor)
                    exif.setAttribute(ExifInterface.TAG_SOFTWARE, "FrameGrab Pro")
                    exif.setAttribute(
                        ExifInterface.TAG_IMAGE_DESCRIPTION,
                        "Source: ${metadata.displayName} @ ${timestampMs}ms (${bitmap.width}x${bitmap.height})"
                    )
                    exif.saveAttributes()
                }
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            contentValues.clear()
            contentValues.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(itemUri, contentValues, null, null)
        }

        return CapturedFrameResult(
            savedUri = itemUri,
            width = bitmap.width,
            height = bitmap.height,
            timestampMs = timestampMs,
            format = format,
            fileSizeBytes = bytes.size.toLong()
        )
    }
}
