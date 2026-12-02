package com.framegrab.pro.ui.screens

import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.BurstMode
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import com.framegrab.pro.engine.CaptureFormat
import com.framegrab.pro.engine.FilmstripThumbnailManager
import com.framegrab.pro.engine.OriginalFrameExtractor
import com.framegrab.pro.engine.VideoMetadata
import com.framegrab.pro.ui.components.FilmstripScrubber
import com.framegrab.pro.ui.components.formatTimecodeMs
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToLong

@OptIn(UnstableApi::class, ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    videoUri: Uri,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var metadata by remember(videoUri) { mutableStateOf<VideoMetadata?>(null) }
    var selectedFormat by remember { mutableStateOf(CaptureFormat.PNG_LOSSLESS) }
    var formatMenuExpanded by remember { mutableStateOf(false) }

    var isPlaying by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var currentPositionMs by remember(videoUri) { mutableLongStateOf(0L) }
    var isCapturing by remember { mutableStateOf(false) }

    // Burst picker state
    var burstFrames by remember { mutableStateOf<List<Pair<Long, Bitmap>>?>(null) }
    var isLoadingBurst by remember { mutableStateOf(false) }

    // Video preview pinch-to-zoom state
    var previewScale by remember(videoUri) { mutableFloatStateOf(1f) }
    var previewOffsetX by remember(videoUri) { mutableFloatStateOf(0f) }
    var previewOffsetY by remember(videoUri) { mutableFloatStateOf(0f) }

    val thumbnailManager = remember(videoUri) {
        FilmstripThumbnailManager(context, videoUri)
    }

    val exoPlayer = remember(videoUri) {
        ExoPlayer.Builder(context).build().apply {
            setSeekParameters(SeekParameters.EXACT)
            setMediaItem(MediaItem.fromUri(videoUri))
            prepare()
            playWhenReady = false
        }
    }

    LaunchedEffect(videoUri) {
        metadata = VideoMetadata.extract(context, videoUri)
    }

    DisposableEffect(exoPlayer, thumbnailManager) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        exoPlayer.addListener(listener)
        onDispose {
            exoPlayer.removeListener(listener)
            exoPlayer.release()
            thumbnailManager.release()
        }
    }

    // Sync playhead while playing
    LaunchedEffect(isPlaying, isScrubbing) {
        while (isPlaying && !isScrubbing) {
            currentPositionMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(16L)
        }
    }

    fun seekExact(posMs: Long) {
        val maxMs = metadata?.durationMs ?: Long.MAX_VALUE
        val clamped = posMs.coerceIn(0L, maxMs)
        currentPositionMs = clamped
        exoPlayer.seekTo(clamped)
    }

    fun captureAt(tsMs: Long) {
        val meta = metadata ?: return
        if (isCapturing) return
        isCapturing = true
        scope.launch {
            runCatching {
                OriginalFrameExtractor.captureAndSave(context, meta, tsMs, selectedFormat)
            }.onSuccess { result ->
                val kb = result.fileSizeBytes / 1024.0
                val sizeText = if (kb >= 1024) String.format("%.2f MB", kb / 1024.0) else String.format("%.0f KB", kb)
                snackbarHostState.showSnackbar(
                    "Saved ${result.width}×${result.height} (${result.format.label}, $sizeText) to Pictures/FrameGrab"
                )
            }.onFailure { err ->
                snackbarHostState.showSnackbar("Capture failed: ${err.message ?: "Unknown error"}")
            }
            isCapturing = false
        }
    }

    Scaffold(
        containerColor = Color(0xFF090B0E),
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = Color(0xFFF5F7FA)
                        )
                    }
                    metadata?.let { meta ->
                        Column {
                            Text(
                                text = meta.displayName,
                                color = Color(0xFFF5F7FA),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1
                            )
                            Text(
                                text = buildString {
                                    append("${meta.orientedWidth}×${meta.orientedHeight}")
                                    append(" • ${meta.frameRate.toInt()}fps")
                                    append(" • ${meta.codec}")
                                    if (meta.isHdr) append(" • HDR")
                                },
                                color = Color(0xFF00D2FF),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }

                // Output Format Picker
                Box {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1A2029))
                            .border(1.dp, Color(0xFF28303D), RoundedCornerShape(10.dp))
                            .clickable { formatMenuExpanded = true }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = selectedFormat.label,
                            color = Color(0xFFF5F7FA),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    DropdownMenu(
                        expanded = formatMenuExpanded,
                        onDismissRequest = { formatMenuExpanded = false }
                    ) {
                        CaptureFormat.entries.forEach { fmt ->
                            DropdownMenuItem(
                                text = { Text(fmt.label) },
                                onClick = {
                                    selectedFormat = fmt
                                    formatMenuExpanded = false
                                }
                            )
                        }
                    }
                }
            }

            // Video Preview with Pinch-to-Zoom inspection
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 12.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black)
                    .pointerInput(videoUri) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val newScale = (previewScale * zoom).coerceIn(1f, 5f)
                            previewScale = newScale
                            if (newScale > 1f) {
                                previewOffsetX += pan.x
                                previewOffsetY += pan.y
                            } else {
                                previewOffsetX = 0f
                                previewOffsetY = 0f
                            }
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                AndroidView(
                    factory = { ctx ->
                        PlayerView(ctx).apply {
                            player = exoPlayer
                            useController = false
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = previewScale
                            scaleY = previewScale
                            translationX = previewOffsetX
                            translationY = previewOffsetY
                        }
                )

                if (previewScale > 1.05f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(10.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .clickable {
                                previewScale = 1f
                                previewOffsetX = 0f
                                previewOffsetY = 0f
                            }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = String.format("Preview %.1fx (Tap to reset)", previewScale),
                            color = Color.White,
                            fontSize = 11.sp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Transport + Frame-Step + Burst Controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StepButton(
                        icon = Icons.Rounded.ChevronLeft,
                        label = "-1f",
                        onClick = {
                            exoPlayer.pause()
                            val step = metadata?.frameDurationMs?.roundToLong() ?: 33L
                            seekExact(currentPositionMs - step)
                        }
                    )

                    IconButton(
                        onClick = {
                            if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
                        },
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF1A2029))
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = "Play/Pause",
                            tint = Color(0xFFF5F7FA)
                        )
                    }

                    StepButton(
                        icon = Icons.Rounded.ChevronRight,
                        label = "+1f",
                        onClick = {
                            exoPlayer.pause()
                            val step = metadata?.frameDurationMs?.roundToLong() ?: 33L
                            seekExact(currentPositionMs + step)
                        }
                    )
                }

                // Burst 5-Frame Picker
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF1A2029))
                        .border(1.dp, Color(0xFF28303D), RoundedCornerShape(10.dp))
                        .clickable(enabled = metadata != null && !isLoadingBurst) {
                            val meta = metadata ?: return@clickable
                            exoPlayer.pause()
                            isLoadingBurst = true
                            scope.launch {
                                burstFrames = OriginalFrameExtractor.extractBurstPreviewFrames(
                                    context, meta, currentPositionMs, count = 5
                                )
                                isLoadingBurst = false
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isLoadingBurst) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = Color(0xFFFFB74D)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.BurstMode,
                                contentDescription = null,
                                tint = Color(0xFFFFB74D),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Text(
                            text = "Burst 5f",
                            color = Color(0xFFF5F7FA),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Vivo-style Pinch-to-Zoom Filmstrip Scrubber
            metadata?.let { meta ->
                FilmstripScrubber(
                    metadata = meta,
                    thumbnailManager = thumbnailManager,
                    currentPositionMs = currentPositionMs,
                    onScrubStart = {
                        isScrubbing = true
                        exoPlayer.pause()
                    },
                    onScrubPositionChange = { newPos ->
                        seekExact(newPos)
                    },
                    onScrubEnd = {
                        isScrubbing = false
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            } ?: Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(color = Color(0xFF00D2FF))
            }

            Spacer(modifier = Modifier.height(12.dp))

            // Primary Capture Button
            Button(
                onClick = { captureAt(currentPositionMs) },
                enabled = metadata != null && !isCapturing,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF00D2FF),
                    contentColor = Color(0xFF06131A)
                )
            ) {
                if (isCapturing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.5.dp,
                        color = Color(0xFF06131A)
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Capture Original Frame",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }

    // Burst Frame Picker Sheet
    burstFrames?.let { frames ->
        ModalBottomSheet(
            onDismissRequest = {
                frames.forEach { (_, bmp) -> if (!bmp.isRecycled) bmp.recycle() }
                burstFrames = null
            },
            containerColor = Color(0xFF101318)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Text(
                    text = "Select Sharpest Frame",
                    color = Color(0xFFF5F7FA),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Tap any frame to save it at full original resolution",
                    color = Color(0xFF8B95A5),
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(14.dp))

                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(frames, key = { it.first }) { (ts, bmp) ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color(0xFF1A2029))
                                .border(1.dp, Color(0xFF2B3442), RoundedCornerShape(12.dp))
                                .clickable {
                                    seekExact(ts)
                                    captureAt(ts)
                                    frames.forEach { (_, b) -> if (!b.isRecycled) b.recycle() }
                                    burstFrames = null
                                }
                                .padding(6.dp)
                        ) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(width = 140.dp, height = 100.dp)
                                    .clip(RoundedCornerShape(8.dp))
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = formatTimecodeMs(ts),
                                color = Color(0xFF00D2FF),
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

@Composable
private fun StepButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A2029))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = Color(0xFFF5F7FA),
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            color = Color(0xFFF5F7FA),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
