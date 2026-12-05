package com.digiclips.pro.ui

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.digiclips.pro.ai.QwenViralBrain
import com.digiclips.pro.audio.AudioDecoder
import com.digiclips.pro.audio.SherpaTranscriber
import com.digiclips.pro.editor.ClipEditorState
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.models.ModelTier
import com.digiclips.pro.video.Media3Clipper
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

enum class Screen { HOME, MODELS, PIPELINE, EDITOR }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val brain = QwenViralBrain()

        setContent {
            MaterialTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var screen by remember { mutableStateOf(Screen.HOME) }
                var editorState by remember { mutableStateOf(ClipEditorState()) }
                var cues by remember { mutableStateOf<List<WordCue>>(emptyList()) }
                var isExporting by remember { mutableStateOf(false) }
                var isTranscribing by remember { mutableStateOf(false) }
                var editorStatus by remember { mutableStateOf("") }
                var pipelineStage by remember { mutableIntStateOf(1) }
                var pipelineMsg by remember { mutableStateOf("Starting...") }

                BackHandler(enabled = screen != Screen.HOME) {
                    if (!isExporting && screen != Screen.PIPELINE) {
                        screen = Screen.HOME
                    }
                }

                fun launchFullPipeline(uri: Uri, durationMs: Long, startMs: Long, endMs: Long) {
                    screen = Screen.PIPELINE
                    pipelineStage = 1
                    pipelineMsg = "Preparing video window..."
                    cues = emptyList()

                    scope.launch {
                        val dir = storage.modelsDir
                        val activeId = storage.getActiveModelId()
                        val activeModel = ModelCatalog.models.firstOrNull { it.id == activeId && it.tier != ModelTier.SPEECH }
                        var hook = "WAIT FOR THE END! 😱🔥"
                        var wordCues: List<WordCue> = emptyList()

                        // Stage 2: Transcribe with Silero VAD + Whisper INT8 (if downloaded)
                        pipelineStage = 2
                        pipelineMsg = "Running Silero VAD + Whisper INT8..."
                        withContext(Dispatchers.IO) {
                            val transcriber = SherpaTranscriber(
                                vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                                whisperEncoderPath = File(dir, "tiny-encoder.int8.onnx").absolutePath,
                                whisperDecoderPath = File(dir, "tiny-decoder.int8.onnx").absolutePath,
                                whisperTokensPath = File(dir, "tiny-tokens.txt").absolutePath
                            )
                            if (transcriber.isReady()) {
                                runCatching {
                                    val pcm = AudioDecoder.decodeTo16kMonoFloat(context, uri, startMs, endMs)
                                    wordCues = transcriber.transcribeToWordCues(pcm, editorState.captionLanguage.whisperCode)
                                }
                            }
                        }

                        // Stage 3: Qwen 3 Viral Brain (if downloaded)
                        pipelineStage = 3
                        pipelineMsg = "Scoring viral hook with Qwen 3..."
                        if (activeModel != null && storage.isDownloaded(activeModel) && wordCues.isNotEmpty()) {
                            runCatching {
                                val modelPath = File(dir, activeModel.files.first().fileName).absolutePath
                                brain.init(modelPath)
                                val snippet = wordCues.take(80).joinToString(" ") { it.word }
                                val jsonReply = brain.scoreCandidateTranscript(snippet)
                                val parsed = JSONObject(jsonReply.substringAfter("{").let { "{$it" }.substringBeforeLast("}") + "}")
                                hook = parsed.optString("hook_headline", hook)
                            }
                            brain.close()
                        }

                        // Stage 4: Open Clip Studio Editor
                        pipelineStage = 4
                        cues = wordCues
                        editorStatus = if (wordCues.isEmpty()) "Ready (download Silero VAD + Whisper in Model Manager for auto-captions)" else "Transcribed ${wordCues.size} words"
                        editorState = editorState.copy(
                            sourceUriString = uri.toString(),
                            totalDurationMs = durationMs.coerceAtLeast(1000L),
                            startMs = startMs.coerceAtLeast(0L),
                            endMs = endMs.coerceAtLeast(1000L).coerceAtMost(durationMs.coerceAtLeast(1000L)),
                            hookText = hook
                        )
                        screen = Screen.EDITOR
                    }
                }

                when (screen) {
                    Screen.HOME -> HomeScreen(
                        storage = storage,
                        onOpenModels = { screen = Screen.MODELS },
                        onStartPipeline = { uri, dur, st, en -> launchFullPipeline(uri, dur, st, en) }
                    )
                    Screen.MODELS -> ModelManagerScreen(
                        storage = storage,
                        onDone = { screen = Screen.HOME }
                    )
                    Screen.PIPELINE -> PipelineScreen(
                        currentStage = pipelineStage,
                        stageMessage = pipelineMsg,
                        onCancel = { screen = Screen.HOME }
                    )
                    Screen.EDITOR -> ClipStudioEditorScreen(
                        initialState = editorState,
                        cues = cues,
                        isExporting = isExporting,
                        isTranscribing = isTranscribing,
                        statusMessage = editorStatus,
                        onTranscribe = { state ->
                            scope.launch {
                                isTranscribing = true
                                editorStatus = "Extracting 16 kHz audio & running Silero VAD + Whisper..."
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val dir = storage.modelsDir
                                        val transcriber = SherpaTranscriber(
                                            vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                                            whisperEncoderPath = File(dir, "tiny-encoder.int8.onnx").absolutePath,
                                            whisperDecoderPath = File(dir, "tiny-decoder.int8.onnx").absolutePath,
                                            whisperTokensPath = File(dir, "tiny-tokens.txt").absolutePath
                                        )
                                        if (!transcriber.isReady()) {
                                            error("Download 'Silero VAD' & 'Whisper Tiny INT8' in AI Model Manager first.")
                                        }
                                        val pcm = AudioDecoder.decodeTo16kMonoFloat(
                                            context, Uri.parse(state.sourceUriString), state.startMs, state.endMs
                                        )
                                        transcriber.transcribeToWordCues(pcm, state.captionLanguage.whisperCode)
                                    }
                                }
                                isTranscribing = false
                                result.onSuccess {
                                    cues = it
                                    editorStatus = "Transcribed ${it.size} complete words."
                                }.onFailure {
                                    editorStatus = "Transcribe note: ${it.message}"
                                }
                            }
                        },
                        onExport = { updated ->
                            editorState = updated
                            isExporting = true
                            editorStatus = "Rendering 9:16 MP4 via Media3 GPU..."
                            clipper.exportToMovies(
                                sourceUri = Uri.parse(updated.sourceUriString),
                                state = updated,
                                cues = cues,
                                onComplete = { savedPath ->
                                    isExporting = false
                                    editorStatus = "Saved to $savedPath"
                                },
                                onError = { err ->
                                    isExporting = false
                                    editorStatus = "Export failed: $err"
                                }
                            )
                        },
                        onBack = { if (!isExporting) screen = Screen.HOME }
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
    onStartPipeline: (Uri, Long, Long, Long) -> Unit
) {
    val context = LocalContext.current
    var videoUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("Pick a local video or paste a YouTube link to start.") }
    val activeModel = storage.getActiveModelId() ?: "None (Tap AI Model Manager)"
    val scope = rememberCoroutineScope()

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val retriever = MediaMetadataRetriever()
            val durationMs = runCatching {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 30_000L
            }.getOrDefault(30_000L)
            retriever.release()
            onStartPipeline(uri, durationMs, 0L, minOf(30_000L, durationMs))
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = Color(0xFFF8FAFC),
        topBar = {
            TopAppBar(
                title = { Text("DigiClips Pro", fontWeight = FontWeight.Bold) }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Local AI Brain: $activeModel", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) {
                        Text("AI Model Manager (Download / Delete)")
                    }
                }
            }

            Button(
                onClick = { videoPicker.launch("video/*") },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(52.dp)
            ) {
                Text("Pick Local Video & Run AI Pipeline", fontWeight = FontWeight.SemiBold)
            }

            OutlinedTextField(
                value = videoUrl,
                onValueChange = { videoUrl = it },
                label = { Text("Or Paste YouTube URL") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )

            FilledTonalButton(
                onClick = {
                    scope.launch {
                        statusText = "Analyzing heatmap & stream via yt-dlp..."
                        val res = withContext(Dispatchers.IO) {
                            runCatching {
                                Python.getInstance()
                                    .getModule("stream_analyzer")
                                    .callAttr("analyze_youtube_url", videoUrl, 30)
                                    .toString()
                            }
                        }
                        res.onSuccess { jsonStr ->
                            val obj = JSONObject(jsonStr)
                            val streamUrl = obj.optString("stream_url", "")
                            val durationMs = obj.optLong("duration_sec", 30L) * 1000L
                            val cands = obj.optJSONArray("candidates")
                            if (streamUrl.isNotBlank() && cands != null && cands.length() > 0) {
                                val first = cands.getJSONObject(0)
                                onStartPipeline(
                                    Uri.parse(streamUrl),
                                    durationMs,
                                    first.optLong("start_ms", 0L),
                                    first.optLong("end_ms", minOf(30_000L, durationMs))
                                )
                            } else {
                                statusText = jsonStr
                            }
                        }.onFailure {
                            statusText = "Error: ${it.message}"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                enabled = videoUrl.isNotBlank()
            ) {
                Text("Find Viral Moments from URL")
            }

            Text(statusText, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF475569))
        }
    }
}
