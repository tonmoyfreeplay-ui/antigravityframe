package com.framegrab.pro.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.framegrab.pro.engine.FilmstripThumbnailManager
import com.framegrab.pro.engine.VideoMetadata
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * Vivo Albums-style horizontal filmstrip scrubber with:
 * - Fixed center playhead needle
 * - Smooth drag scrubbing underneath the playhead
 * - Pinch-to-zoom directly on the filmstrip to expand time scale down to individual frames
 * - Dynamic viewport-aware thumbnail decoding
 */
@Composable
fun FilmstripScrubber(
    metadata: VideoMetadata,
    thumbnailManager: FilmstripThumbnailManager,
    currentPositionMs: Long,
    onScrubStart: () -> Unit,
    onScrubPositionChange: (Long) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val thumbVersion by thumbnailManager.thumbnailVersion.collectAsState()

    var viewportWidthPx by remember { mutableIntStateOf(0) }
    val slotWidthPx = with(density) { 52.dp.toPx() }
    val durationSec = (metadata.durationMs / 1000f).coerceAtLeast(0.1f)

    // Min zoom: fit entire video across ~1.2x viewport width (or at least 8 slots)
    val minPixelsPerSecond = remember(viewportWidthPx, durationSec) {
        if (viewportWidthPx <= 0) 40f
        else ((viewportWidthPx * 1.1f) / durationSec).coerceAtLeast(12f)
    }

    // Max zoom: 1 frame = slotWidthPx (frame-by-frame precision!)
    val maxPixelsPerSecond = remember(metadata.frameRate, slotWidthPx) {
        (metadata.frameRate * slotWidthPx).coerceAtLeast(minPixelsPerSecond * 4f)
    }

    var pixelsPerSecond by remember(metadata.uri) {
        mutableFloatStateOf(minPixelsPerSecond.coerceAtLeast(48f))
    }

    // Initialize default zoom once viewport is measured
    LaunchedEffect(viewportWidthPx, metadata.uri) {
        if (viewportWidthPx > 0 && pixelsPerSecond < minPixelsPerSecond) {
            pixelsPerSecond = minPixelsPerSecond
        }
    }

    val zoomFactor = (pixelsPerSecond / minPixelsPerSecond).coerceAtLeast(1f)
    val slotDurationMs = ((slotWidthPx / pixelsPerSecond) * 1000f)
        .coerceAtLeast(metadata.frameDurationMs)
    val isFrameLevel = slotDurationMs <= metadata.frameDurationMs * 2.2f

    var lastHapticFrame by remember { mutableLongStateOf(-1L) }

    // Request visible thumbnails whenever scroll position, zoom, or viewport changes
    LaunchedEffect(currentPositionMs, pixelsPerSecond, viewportWidthPx) {
        if (viewportWidthPx <= 0) return@LaunchedEffect
        val halfViewMs = ((viewportWidthPx / 2f) / pixelsPerSecond) * 1000f
        val visibleStartMs = (currentPositionMs - halfViewMs - slotDurationMs * 2).coerceAtLeast(0f)
        val visibleEndMs = (currentPositionMs + halfViewMs + slotDurationMs * 2).coerceAtMost(metadata.durationMs.toFloat())

        val firstSlot = floor(visibleStartMs / slotDurationMs).toInt().coerceAtLeast(0)
        val lastSlot = ceil(visibleEndMs / slotDurationMs).toInt()
        val timestamps = (firstSlot..lastSlot).map { slotIdx ->
            (slotIdx * slotDurationMs).roundToLong().coerceIn(0L, metadata.durationMs)
        }.distinct()

        thumbnailManager.requestThumbnails(
            timestampsMs = timestamps,
            exactFrameMode = isFrameLevel
        )
    }

    val currentFrameNumber = ((currentPositionMs / 1000.0) * metadata.frameRate).roundToLong()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF101318), RoundedCornerShape(16.dp))
            .border(1.dp, Color(0xFF232933), RoundedCornerShape(16.dp))
            .padding(vertical = 10.dp)
    ) {
        // Top HUD: Timecode + Frame Index + Zoom Indicator
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = formatTimecodeMs(currentPositionMs),
                    color = Color(0xFFF5F7FA),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = "/ ${formatTimecodeMs(metadata.durationMs)}",
                    color = Color(0xFF7D8796),
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isFrameLevel) Color(0xFF00D2FF).copy(alpha = 0.16f) else Color(0xFF1D232C))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (isFrameLevel) "FRAME #${currentFrameNumber}" else "F#${currentFrameNumber}",
                        color = if (isFrameLevel) Color(0xFF00D2FF) else Color(0xFFA6B0C0),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        fontFamily = FontFamily.Monospace
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xFF1D232C))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = String.format("%.1fx", zoomFactor),
                        color = Color(0xFFFFB74D),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }

        // Filmstrip Viewport
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(74.dp)
                .padding(top = 6.dp)
                .onSizeChanged { viewportWidthPx = it.width }
                .pointerInput(metadata.uri, minPixelsPerSecond, maxPixelsPerSecond) {
                    var activePositionMs = currentPositionMs.toFloat()
                    var scrubbing = false

                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        activePositionMs = currentPositionMs.toFloat()
                        scrubbing = false

                        do {
                            val event = awaitPointerEvent()
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()

                            if (!scrubbing && (kotlin.math.abs(panChange.x) > 1f || kotlin.math.abs(zoomChange - 1f) > 0.005f)) {
                                scrubbing = true
                                onScrubStart()
                            }

                            if (zoomChange != 1f) {
                                pixelsPerSecond = (pixelsPerSecond * zoomChange)
                                    .coerceIn(minPixelsPerSecond, maxPixelsPerSecond)
                            }

                            if (panChange.x != 0f) {
                                // Dragging left advances forward in video (track moves left under fixed center needle)
                                val deltaMs = (-panChange.x / pixelsPerSecond) * 1000f
                                activePositionMs = (activePositionMs + deltaMs)
                                    .coerceIn(0f, metadata.durationMs.toFloat())
                                val snappedMs = activePositionMs.roundToLong()

                                if (isFrameLevel) {
                                    val frameIdx = ((snappedMs / 1000.0) * metadata.frameRate).roundToLong()
                                    if (frameIdx != lastHapticFrame) {
                                        lastHapticFrame = frameIdx
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                                onScrubPositionChange(snappedMs)
                            }

                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                        } while (event.changes.any { it.pressed })

                        if (scrubbing) {
                            onScrubEnd()
                        }
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                // Force redraw when new thumbnails finish decoding
                @Suppress("UNUSED_EXPRESSION")
                thumbVersion

                val centerX = size.width / 2f
                val stripTop = 10.dp.toPx()
                val stripHeight = size.height - stripTop - 6.dp.toPx()

                val halfViewMs = ((size.width / 2f) / pixelsPerSecond) * 1000f
                val visibleStartMs = (currentPositionMs - halfViewMs - slotDurationMs).coerceAtLeast(0f)
                val visibleEndMs = (currentPositionMs + halfViewMs + slotDurationMs).coerceAtMost(metadata.durationMs.toFloat())

                val firstSlot = floor(visibleStartMs / slotDurationMs).toInt().coerceAtLeast(0)
                val lastSlot = ceil(visibleEndMs / slotDurationMs).toInt()

                // Draw thumbnail cells
                for (slotIdx in firstSlot..lastSlot) {
                    val slotStartMs = (slotIdx * slotDurationMs).roundToLong().coerceIn(0L, metadata.durationMs)
                    val x = centerX + ((slotStartMs - currentPositionMs) / 1000f) * pixelsPerSecond
                    if (x + slotWidthPx < 0f || x > size.width) continue

                    val bmp: Bitmap? = thumbnailManager.getCachedThumbnail(slotStartMs)
                    if (bmp != null && !bmp.isRecycled) {
                        drawImage(
                            image = bmp.asImageBitmap(),
                            srcOffset = IntOffset.Zero,
                            srcSize = IntSize(bmp.width, bmp.height),
                            dstOffset = IntOffset(x.toInt(), stripTop.toInt()),
                            dstSize = IntSize(ceil(slotWidthPx).toInt(), stripHeight.toInt())
                        )
                    } else {
                        drawRect(
                            color = Color(0xFF1A2029),
                            topLeft = Offset(x, stripTop),
                            size = Size(slotWidthPx, stripHeight)
                        )
                    }

                    // Subtle frame divider line
                    drawLine(
                        color = Color.Black.copy(alpha = 0.45f),
                        start = Offset(x, stripTop),
                        end = Offset(x, stripTop + stripHeight),
                        strokeWidth = 1.dp.toPx()
                    )

                    // Top ruler tick
                    drawLine(
                        color = if (slotIdx % 4 == 0) Color(0xFF7D8796) else Color(0xFF3A424E),
                        start = Offset(x, 2.dp.toPx()),
                        end = Offset(x, if (slotIdx % 4 == 0) 8.dp.toPx() else 5.dp.toPx()),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                // Side vignette fade for cinema polish
                val fadeWidth = 28.dp.toPx()
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color(0xFF101318), Color.Transparent),
                        startX = 0f,
                        endX = fadeWidth
                    ),
                    topLeft = Offset(0f, stripTop),
                    size = Size(fadeWidth, stripHeight)
                )
                drawRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, Color(0xFF101318)),
                        startX = size.width - fadeWidth,
                        endX = size.width
                    ),
                    topLeft = Offset(size.width - fadeWidth, stripTop),
                    size = Size(fadeWidth, stripHeight)
                )

                // Fixed center playhead needle (Vivo-style)
                val needleColor = if (isFrameLevel) Color(0xFF00D2FF) else Color(0xFFFFFFFF)
                drawLine(
                    color = Color.Black.copy(alpha = 0.55f),
                    start = Offset(centerX, 0f),
                    end = Offset(centerX, size.height),
                    strokeWidth = 5.dp.toPx()
                )
                drawLine(
                    color = needleColor,
                    start = Offset(centerX, 2.dp.toPx()),
                    end = Offset(centerX, size.height - 2.dp.toPx()),
                    strokeWidth = 2.5.dp.toPx()
                )
                // Top playhead cap
                drawRoundRect(
                    color = needleColor,
                    topLeft = Offset(centerX - 5.dp.toPx(), 0f),
                    size = Size(10.dp.toPx(), 5.dp.toPx()),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                )
            }
        }

        Text(
            text = "Drag to scrub • Pinch on filmstrip to zoom into frames",
            color = Color(0xFF6A7382),
            fontSize = 11.sp,
            modifier = Modifier
                .align(Alignment.CenterHorizontally)
                .padding(top = 4.dp)
        )
    }
}

fun formatTimecodeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    val millis = (ms % 1000L).coerceAtLeast(0L)
    return String.format("%02d:%02d.%03d", mins, secs, millis)
}
