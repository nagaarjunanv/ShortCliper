package com.digiclips.pro.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.digiclips.pro.editor.ClipEditorState
import com.digiclips.pro.models.ModelStorageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Screen { HOME, MODELS, EDITOR }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val storage = ModelStorageManager(applicationContext)
        setContent {
            MaterialTheme {
                var screen by remember { mutableStateOf(Screen.HOME) }
                var editorState by remember { mutableStateOf(ClipEditorState()) }

                when (screen) {
                    Screen.HOME -> HomeScreen(
                        storage = storage,
                        onOpenModels = { screen = Screen.MODELS },
                        onOpenEditor = { screen = Screen.EDITOR }
                    )
                    Screen.MODELS -> ModelManagerScreen(
                        storage = storage,
                        onDone = { screen = Screen.HOME }
                    )
                    Screen.EDITOR -> ClipStudioEditorScreen(
                        initialState = editorState,
                        onExport = { updated ->
                            editorState = updated
                            screen = Screen.HOME
                        },
                        onBack = { screen = Screen.HOME }
                    )
                }
            }
        }
    }
}

@Composable
fun HomeScreen(
    storage: ModelStorageManager,
    onOpenModels: () -> Unit,
    onOpenEditor: () -> Unit
) {
    var videoUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Ready. Paste a YouTube link or open Clip Studio Editor.") }
    val activeModel = storage.getActiveModelId() ?: "None (Tap Model Manager)"
    val scope = rememberCoroutineScope()

    Surface(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("DigiClips Pro (Local AI)", style = MaterialTheme.typography.headlineSmall)
            Text("Active AI Brain: $activeModel", style = MaterialTheme.typography.bodySmall)

            OutlinedButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) {
                Text("AI Model Manager (Download / Delete)")
            }

            OutlinedTextField(
                value = videoUrl,
                onValueChange = { videoUrl = it },
                label = { Text("YouTube URL") },
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = {
                    scope.launch {
                        statusText = "Analyzing heatmap & stream via yt-dlp..."
                        statusText = withContext(Dispatchers.IO) {
                            runCatching {
                                Python.getInstance()
                                    .getModule("stream_analyzer")
                                    .callAttr("analyze_youtube_url", videoUrl, 30)
                                    .toString()
                            }.getOrElse { "Error: ${it.message}" }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = videoUrl.isNotBlank()
            ) {
                Text("Find Viral Moments")
            }
            FilledTonalButton(onClick = onOpenEditor, modifier = Modifier.fillMaxWidth()) {
                Text("Open Clip Studio Editor")
            }
            Text(statusText, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
