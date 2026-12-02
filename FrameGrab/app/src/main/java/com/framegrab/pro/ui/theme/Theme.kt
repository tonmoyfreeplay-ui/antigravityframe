package com.framegrab.pro.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val CinemaDarkColors = darkColorScheme(
    primary = Color(0xFF00D2FF),
    onPrimary = Color(0xFF06131A),
    secondary = Color(0xFFFFB74D),
    onSecondary = Color(0xFF1F1200),
    background = Color(0xFF090B0E),
    onBackground = Color(0xFFF5F7FA),
    surface = Color(0xFF101318),
    onSurface = Color(0xFFF5F7FA),
    surfaceVariant = Color(0xFF1A2029),
    onSurfaceVariant = Color(0xFF9AA4B2),
    outline = Color(0xFF28303D)
)

@Composable
fun FrameGrabTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CinemaDarkColors,
        content = content
    )
}
