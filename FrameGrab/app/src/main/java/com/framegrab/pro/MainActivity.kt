package com.framegrab.pro

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.framegrab.pro.ui.screens.EditorScreen
import com.framegrab.pro.ui.screens.HomeScreen
import com.framegrab.pro.ui.theme.FrameGrabTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val initialUri: Uri? = if (intent?.action == Intent.ACTION_VIEW) intent.data else null

        setContent {
            FrameGrabTheme {
                var selectedVideoUri by remember { mutableStateOf(initialUri) }

                val videoPickerLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.OpenDocument()
                ) { uri ->
                    if (uri != null) {
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                        selectedVideoUri = uri
                    }
                }

                val currentUri = selectedVideoUri
                if (currentUri == null) {
                    HomeScreen(
                        onPickVideo = {
                            videoPickerLauncher.launch(arrayOf("video/*"))
                        }
                    )
                } else {
                    EditorScreen(
                        videoUri = currentUri,
                        onBack = { selectedVideoUri = null }
                    )
                }
            }
        }
    }
}
