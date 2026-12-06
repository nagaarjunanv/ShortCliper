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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.chaquo.python.Python
import com.digiclips.pro.ai.QwenViralBrain
import com.digiclips.pro.audio.AudioDecoder
import com.digiclips.pro.audio.SherpaTranscriber
import com.digiclips.pro.editor.*
import com.digiclips.pro.history.HistoryRepository
import com.digiclips.pro.history.PipelineRunRecord
import com.digiclips.pro.history.StageStatusLog
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.models.ModelTier
import com.digiclips.pro.video.Media3Clipper
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class Screen { HOME, MODELS, PIPELINE, RESULTS, HISTORY, EDITOR }

data class GenerationConfig(
    val numClips: Int = 2,
    val clipDurationSec: Int = 30,
    val isVertical916: Boolean = true,
    val resolution: ExportResolution = ExportResolution.HD_720,
    val captionsEnabled: Boolean = true,
    val captionLanguage: CaptionLanguage = CaptionLanguage.TANGLISH,
    val activeWordColorHex: Long = 0xFFFACC15L,
    val hookEnabled: Boolean = true,
    val customHookText: String = ""
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val historyRepo = HistoryRepository(applicationContext)
        val brain = QwenViralBrain(applicationContext)

        setContent {
            MaterialTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()
                var screen by remember { mutableStateOf(Screen.HOME) }
                var genConfig by remember { mutableStateOf(GenerationConfig()) }
                var editorState by remember { mutableStateOf(ClipEditorState()) }
                var cues by remember { mutableStateOf<List<WordCue>>(emptyList()) }
                var renderedClips by remember { mutableStateOf<List<RenderedClipItem>>(emptyList()) }
                var historyRuns by remember { mutableStateOf<List<PipelineRunRecord>>(historyRepo.loadAll()) }
                var isExporting by remember { mutableStateOf(false) }
                var isTranscribing by remember { mutableStateOf(false) }
                var editorStatus by remember { mutableStateOf("") }
                var pipelineStage by remember { mutableIntStateOf(1) }
                var pipelineMsg by remember { mutableStateOf("Starting...") }
                var showMissingModelsDialog by remember { mutableStateOf<String?>(null) }

                BackHandler(enabled = screen != Screen.HOME) {
                    when (screen) {
                        Screen.EDITOR -> screen = if (renderedClips.isNotEmpty()) Screen.RESULTS else Screen.HOME
                        Screen.RESULTS, Screen.MODELS, Screen.HISTORY -> screen = Screen.HOME
                        Screen.PIPELINE -> {}
                        Screen.HOME -> {}
                    }
                }

                if (showMissingModelsDialog != null) {
                    AlertDialog(
                        onDismissRequest = { showMissingModelsDialog = null },
                        title = { Text("Required AI Models Missing", fontWeight = FontWeight.Bold) },
                        text = { Text(showMissingModelsDialog!!) },
                        confirmButton = {
                            Button(onClick = {
                                showMissingModelsDialog = null
                                screen = Screen.MODELS
                            }) { Text("Open Model Manager") }
                        },
                        dismissButton = {
                            TextButton(onClick = { showMissingModelsDialog = null }) { Text("Cancel") }
                        }
                    )
                }

                fun verifyRequiredModels(): Boolean {
                    val vad = ModelCatalog.models.first { it.id == "silero_vad" }
                    val whisper = ModelCatalog.models.first { it.id == "whisper_tiny_int8" }
                    val activeId = storage.getActiveModelId()
                    val llm = ModelCatalog.models.firstOrNull { it.id == activeId && it.tier != ModelTier.SPEECH }

                    val missing = mutableListOf<String>()
                    if (!storage.isDownloaded(vad)) missing += "• Silero VAD (~2 MB)"
                    if (!storage.isDownloaded(whisper)) missing += "• Whisper Tiny INT8 (~99 MB)"
                    if (llm == null || !storage.isDownloaded(llm)) missing += "• A Qwen 3 model (0.6B, 1.7B, or 4B)"

                    if (missing.isNotEmpty()) {
                        showMissingModelsDialog = "Please download & activate these required models before clipping:\n\n" + missing.joinToString("\n")
                        return false
                    }
                    return true
                }

                fun runFourStepPipeline(
                    uri: Uri,
                    sourceLabel: String,
                    durationMs: Long,
                    heatmapWindows: List<Pair<Long, Long>> = emptyList()
                ) {
                    if (!verifyRequiredModels()) return
                    screen = Screen.PIPELINE
                    pipelineStage = 1
                    pipelineMsg = "1/4: Importing video (${durationMs / 1000}s) & scanning audio..."
                    cues = emptyList()
                    renderedClips = emptyList()

                    scope.launch {
                        val stageLogs = mutableListOf<StageStatusLog>()
                        val dir = storage.modelsDir
                        val clipMs = genConfig.clipDurationSec * 1000L

                        var pcmSamples = FloatArray(0)
                        val step1Res = withContext(Dispatchers.IO) {
                            runCatching {
                                pcmSamples = AudioDecoder.decodeTo16kMonoFloat(
                                    context, uri, 0L, minOf(durationMs, 10 * 60_000L)
                                )
                            }
                        }
                        if (step1Res.isSuccess && pcmSamples.isNotEmpty()) {
                            stageLogs += StageStatusLog("1. Import & Pre-Filter", true, "Decoded ${pcmSamples.size / 16000}s audio (${durationMs / 1000}s video)")
                        } else {
                            stageLogs += StageStatusLog("1. Import & Pre-Filter", false, step1Res.exceptionOrNull()?.message ?: "No audio track found")
                        }

                        pipelineStage = 2
                        pipelineMsg = "2/4: Running Silero VAD + Whisper INT8..."
                        var allCues: List<WordCue> = emptyList()
                        val step2Res = withContext(Dispatchers.IO) {
                            runCatching {
                                val transcriber = SherpaTranscriber(
                                    vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                                    whisperEncoderPath = File(dir, "tiny-encoder.int8.onnx").absolutePath,
                                    whisperDecoderPath = File(dir, "tiny-decoder.int8.onnx").absolutePath,
                                    whisperTokensPath = File(dir, "tiny-tokens.txt").absolutePath
                                )
                                transcriber.transcribeToWordCues(pcmSamples, genConfig.captionLanguage.whisperCode)
                            }
                        }
                        step2Res.onSuccess {
                            allCues = it
                            stageLogs += StageStatusLog("2. Transcribe Audio", it.isNotEmpty(), "Extracted ${it.size} word cues")
                        }.onFailure {
                            stageLogs += StageStatusLog("2. Transcribe Audio", false, it.message ?: "Transcription failed")
                        }
                        cues = allCues

                        pipelineStage = 3
                        pipelineMsg = "3/4: Qwen 3 reasoning & picking top ${genConfig.numClips} moments..."
                        val activeId = storage.getActiveModelId()!!
                        val llmModel = ModelCatalog.models.first { it.id == activeId }
                        val candidates = mutableListOf<GeneratedClipCandidate>()

                        val step3Res = withContext(Dispatchers.IO) {
                            runCatching {
                                val chunkLines = StringBuilder()
                                if (allCues.isNotEmpty()) {
                                    val byTenSec = allCues.groupBy { (it.startUs / 10_000_000L) * 10L }
                                    byTenSec.entries.sortedBy { it.key }.take(24).forEach { (sec, words) ->
                                        val line = words.joinToString(" ") { it.word }
                                        chunkLines.append("[${sec}s-${sec + 10}s] $line\n")
                                    }
                                } else {
                                    chunkLines.append("[0s-${durationMs / 1000}s] Video clip without speech transcript.")
                                }

                                brain.init(File(dir, llmModel.files.first().fileName).absolutePath)
                                val rawReply = brain.selectViralSegments(
                                    timestampedTranscript = chunkLines.toString(),
                                    numClips = genConfig.numClips,
                                    targetClipSec = genConfig.clipDurationSec,
                                    languageHint = genConfig.captionLanguage.label
                                )
                                brain.close()

                                val arrStart = rawReply.indexOf("[")
                                val arrEnd = rawReply.lastIndexOf("]")
                                val jsonArr = if (arrStart >= 0 && arrEnd > arrStart) {
                                    JSONArray(rawReply.substring(arrStart, arrEnd + 1))
                                } else {
                                    error("Qwen returned non-JSON: ${rawReply.take(80)}")
                                }

                                for (i in 0 until minOf(jsonArr.length(), genConfig.numClips)) {
                                    val o = jsonArr.getJSONObject(i)
                                    var st = (o.optLong("start_sec", i * genConfig.clipDurationSec.toLong()) * 1000L)
                                        .coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                                    // Prevent Clip 2 from duplicating Clip 1
                                    if (candidates.any { kotlin.math.abs(it.editorState.startMs - st) < 5000L }) {
                                        val zoneStep = (durationMs / genConfig.numClips.coerceAtLeast(1)).coerceAtLeast(2000L)
                                        st = (i * zoneStep).coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                                    }
                                    val en = (st + clipMs).coerceAtMost(durationMs).coerceAtLeast(st + 2000L).coerceAtMost(durationMs)
                                    val hook = genConfig.customHookText.ifBlank { o.optString("hook_headline", "WAIT FOR IT! 😱🔥") }
                                    candidates += GeneratedClipCandidate(
                                        index = i + 1,
                                        editorState = ClipEditorState(
                                            sourceUriString = uri.toString(),
                                            clipTitle = "Viral Clip #${i + 1}",
                                            totalDurationMs = durationMs.coerceAtLeast(1000L),
                                            windowMinMs = st,
                                            windowMaxMs = en,
                                            startMs = st,
                                            endMs = en,
                                            isVertical916 = genConfig.isVertical916,
                                            resolution = genConfig.resolution,
                                            hookBannerEnabled = genConfig.hookEnabled,
                                            hookText = hook,
                                            captionsEnabled = genConfig.captionsEnabled,
                                            captionLanguage = genConfig.captionLanguage,
                                            activeWordColorHex = genConfig.activeWordColorHex
                                        ),
                                        viralScore = o.optInt("viral_score", 85).coerceIn(50, 99),
                                        summary = o.optString("summary", "High-energy highlight moment."),
                                        whyViral = o.optString("why_viral", "Strong hook and emotional pacing."),
                                        hashtags = "#Shorts #Viral #Trending #Reels"
                                    )
                                }
                            }
                        }

                        if (step3Res.isSuccess && candidates.isNotEmpty()) {
                            stageLogs += StageStatusLog("3. AI Viral Brain", true, "Qwen 3 selected ${candidates.size} peak clip(s)")
                        } else {
                            brain.close()
                            val errReason = step3Res.exceptionOrNull()?.message ?: "No segments parsed"
                            stageLogs += StageStatusLog("3. AI Viral Brain", false, "Fallback windows used ($errReason)")
                            val fallbackWindows = if (heatmapWindows.isNotEmpty()) heatmapWindows.take(genConfig.numClips) else {
                                val count = genConfig.numClips.coerceAtLeast(1)
                                val step = ((durationMs - clipMs).coerceAtLeast(0L)) / count.coerceAtLeast(1)
                                (0 until count).map { i ->
                                    val st = (i * step).coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                                    st to (st + clipMs).coerceAtMost(durationMs)
                                }
                            }
                            fallbackWindows.forEachIndexed { idx, (st, en) ->
                                candidates += GeneratedClipCandidate(
                                    index = idx + 1,
                                    editorState = ClipEditorState(
                                        sourceUriString = uri.toString(),
                                        clipTitle = "Clip #${idx + 1}",
                                        totalDurationMs = durationMs.coerceAtLeast(1000L),
                                        windowMinMs = st,
                                        windowMaxMs = en,
                                        startMs = st,
                                        endMs = en,
                                        isVertical916 = genConfig.isVertical916,
                                        resolution = genConfig.resolution,
                                        hookBannerEnabled = genConfig.hookEnabled,
                                        hookText = genConfig.customHookText.ifBlank { "HIGHLIGHT #${idx + 1} 🔥" },
                                        captionsEnabled = genConfig.captionsEnabled,
                                        captionLanguage = genConfig.captionLanguage,
                                        activeWordColorHex = genConfig.activeWordColorHex
                                    ),
                                    viralScore = 78,
                                    summary = "Selected segment ${st / 1000}s–${en / 1000}s",
                                    whyViral = "Fallback window (Qwen error: ${errReason.take(60)})",
                                    hashtags = "#Shorts #Viral"
                                )
                            }
                        }

                        pipelineStage = 4
                        val outItems = mutableListOf<RenderedClipItem>()
                        var renderSuccessCount = 0
                        var lastRenderErr = ""
                        candidates.forEachIndexed { idx, cand ->
                            pipelineMsg = "4/4: Rendering Clip ${idx + 1}/${candidates.size} with captions..."
                            val clipStartUs = cand.editorState.startMs * 1000L
                            val clipEndUs = cand.editorState.endMs * 1000L
                            val relativeCues = allCues
                                .filter { it.startUs in clipStartUs..clipEndUs }
                                .map { WordCue(it.word, (it.startUs - clipStartUs).coerceAtLeast(0L), (it.endUs - clipStartUs).coerceAtLeast(100_000L)) }

                            val renderRes = runCatching {
                                clipper.renderClipToCacheSuspend(uri, cand.editorState, relativeCues, idx + 1).absolutePath
                            }
                            renderRes.onSuccess { path ->
                                renderSuccessCount++
                                outItems += RenderedClipItem(cand, path)
                            }.onFailure { err ->
                                lastRenderErr = err.message ?: "Render error"
                                outItems += RenderedClipItem(cand, null)
                            }
                        }
                        stageLogs += StageStatusLog(
                            "4. Clip & Caption Render",
                            renderSuccessCount > 0,
                            if (renderSuccessCount > 0) "Rendered $renderSuccessCount/${candidates.size} MP4 clips" else "Render failed: $lastRenderErr"
                        )

                        historyRepo.saveRun(sourceLabel, stageLogs, outItems, allCues)
                        historyRuns = historyRepo.loadAll()
                        renderedClips = outItems
                        screen = Screen.RESULTS
                    }
                }

                when (screen) {
                    Screen.HOME -> HomeScreen(
                        storage = storage,
                        config = genConfig,
                        onConfigChange = { genConfig = it },
                        onOpenModels = { screen = Screen.MODELS },
                        onOpenHistory = {
                            historyRuns = historyRepo.loadAll()
                            screen = Screen.HISTORY
                        },
                        onPickLocalVideo = { uri, dur -> runFourStepPipeline(uri, "Local Video", dur) },
                        onStartFromUrl = { url, onErr ->
                            if (!verifyRequiredModels()) return@HomeScreen
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        Python.getInstance()
                                            .getModule("stream_analyzer")
                                            .callAttr("analyze_youtube_url", url, genConfig.clipDurationSec, genConfig.numClips)
                                            .toString()
                                    }
                                }
                                res.onSuccess { jsonStr ->
                                    val obj = JSONObject(jsonStr)
                                    val title = obj.optString("title", "YouTube Video")
                                    val streamUrl = obj.optString("stream_url", "")
                                    val durMs = obj.optLong("duration_sec", 60L) * 1000L
                                    val cands = obj.optJSONArray("candidates")
                                    val pairs = mutableListOf<Pair<Long, Long>>()
                                    if (cands != null) {
                                        for (i in 0 until cands.length()) {
                                            val item = cands.getJSONObject(i)
                                            pairs += item.optLong("start_ms") to item.optLong("end_ms")
                                        }
                                    }
                                    if (streamUrl.isNotBlank()) {
                                        runFourStepPipeline(Uri.parse(streamUrl), title, durMs, pairs)
                                    } else {
                                        onErr("Could not extract playable stream URL.")
                                    }
                                }.onFailure {
                                    onErr("URL error: ${it.message}")
                                }
                            }
                        }
                    )
                    Screen.MODELS -> ModelManagerScreen(
                        storage = storage,
                        onDone = { screen = Screen.HOME }
                    )
                    Screen.HISTORY -> HistoryScreen(
                        runs = historyRuns,
                        onOpenResults = { run ->
                            cues = run.cues
                            renderedClips = run.clips
                            screen = Screen.RESULTS
                        },
                        onEditClip = { run, item ->
                            cues = run.cues
                            editorState = item.candidate.editorState
                            editorStatus = ""
                            screen = Screen.EDITOR
                        },
                        onDeleteRuns = { ids ->
                            historyRepo.deleteRuns(ids)
                            historyRuns = historyRepo.loadAll()
                        },
                        onDeleteAll = {
                            historyRepo.deleteAll()
                            historyRuns = emptyList()
                        },
                        onBack = { screen = Screen.HOME }
                    )
                    Screen.PIPELINE -> PipelineScreen(
                        currentStage = pipelineStage,
                        stageMessage = pipelineMsg,
                        onCancel = { screen = Screen.HOME }
                    )
                    Screen.RESULTS -> ResultsScreen(
                        clips = renderedClips,
                        onSaveToGallery = { item ->
                            val f = item.renderedFilePath?.let { File(it) }
                            if (f != null && f.exists()) clipper.saveExistingFileToMovies(f) else "Not rendered"
                        },
                        onEditInStudio = { item ->
                            editorState = item.candidate.editorState
                            editorStatus = ""
                            screen = Screen.EDITOR
                        },
                        onBackHome = { screen = Screen.HOME }
                    )
                    Screen.EDITOR -> ClipStudioEditorScreen(
                        initialState = editorState,
                        cues = cues,
                        isExporting = isExporting,
                        isTranscribing = isTranscribing,
                        statusMessage = editorStatus,
                        onTranscribe = { state ->
                            if (!verifyRequiredModels()) return@ClipStudioEditorScreen
                            scope.launch {
                                isTranscribing = true
                                editorStatus = "Running Silero VAD + Whisper..."
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val dir = storage.modelsDir
                                        val transcriber = SherpaTranscriber(
                                            vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                                            whisperEncoderPath = File(dir, "tiny-encoder.int8.onnx").absolutePath,
                                            whisperDecoderPath = File(dir, "tiny-decoder.int8.onnx").absolutePath,
                                            whisperTokensPath = File(dir, "tiny-tokens.txt").absolutePath
                                        )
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
                                    editorStatus = "Transcribe error: ${it.message}"
                                }
                            }
                        },
                        onExport = { updated ->
                            editorState = updated
                            isExporting = true
                            editorStatus = "Rendering 9:16 MP4 via Media3 GPU..."
                            val clipStartUs = updated.startMs * 1000L
                            val relCues = cues
                                .filter { it.startUs in clipStartUs..(updated.endMs * 1000L) }
                                .map { WordCue(it.word, (it.startUs - clipStartUs).coerceAtLeast(0L), (it.endUs - clipStartUs).coerceAtLeast(100_000L)) }
                            clipper.exportToMovies(
                                sourceUri = Uri.parse(updated.sourceUriString),
                                state = updated,
                                cues = relCues,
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
                        onBack = {
                            if (!isExporting) {
                                screen = if (renderedClips.isNotEmpty()) Screen.RESULTS else Screen.HOME
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun HomeScreen(
    storage: ModelStorageManager,
    config: GenerationConfig,
    onConfigChange: (GenerationConfig) -> Unit,
    onOpenModels: () -> Unit,
    onOpenHistory: () -> Unit,
    onPickLocalVideo: (Uri, Long) -> Unit,
    onStartFromUrl: (String, (String) -> Unit) -> Unit
) {
    val context = LocalContext.current
    var videoUrl by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    val activeModel = storage.getActiveModelId() ?: "None (Tap Model Manager)"

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val retriever = MediaMetadataRetriever()
            val durationMs = runCatching {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 30_000L
            }.getOrDefault(30_000L)
            retriever.release()
            onPickLocalVideo(uri, durationMs)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = Color(0xFFF8FAFC),
        topBar = {
            TopAppBar(
                title = { Text("DigiClips Pro", fontWeight = FontWeight.Bold) },
                actions = {
                    TextButton(onClick = onOpenHistory) {
                        Text("History", fontWeight = FontWeight.Bold, color = Color(0xFF4F46E5))
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("VIDEO SOURCE", style = MaterialTheme.typography.labelSmall, color = Color(0xFF4F46E5), fontWeight = FontWeight.Bold)
                    Button(
                        onClick = { videoPicker.launch("video/*") },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Text("Choose Video from Gallery", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = videoUrl,
                        onValueChange = { videoUrl = it },
                        label = { Text("Or Paste YouTube Link") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("LOCAL AI ENGINE", style = MaterialTheme.typography.labelSmall, color = Color(0xFF4F46E5), fontWeight = FontWeight.Bold)
                    Text("Active Brain: $activeModel", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = onOpenModels, modifier = Modifier.fillMaxWidth()) {
                        Text("AI Model Manager (Qwen 3 / Whisper / Silero VAD)")
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Dynamic Auto-Captions", fontWeight = FontWeight.Bold)
                        Switch(checked = config.captionsEnabled, onCheckedChange = { onConfigChange(config.copy(captionsEnabled = it)) })
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CaptionLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = config.captionLanguage == lang,
                                onClick = { onConfigChange(config.copy(captionLanguage = lang)) },
                                label = { Text(lang.label) }
                            )
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Hook Title Header", fontWeight = FontWeight.Bold)
                        Switch(checked = config.hookEnabled, onCheckedChange = { onConfigChange(config.copy(hookEnabled = it)) })
                    }
                    OutlinedTextField(
                        value = config.customHookText,
                        onValueChange = { onConfigChange(config.copy(customHookText = it)) },
                        label = { Text("Custom Hook (blank = AI auto-hook)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CLIP OUTPUT", style = MaterialTheme.typography.labelSmall, color = Color(0xFF4F46E5), fontWeight = FontWeight.Bold)
                    Text("Number of Viral Clips", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        (1..5).forEach { n ->
                            FilterChip(
                                selected = config.numClips == n,
                                onClick = { onConfigChange(config.copy(numClips = n)) },
                                label = { Text("$n") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Text("Clip Length (Per Clip)", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(20, 30, 40, 60).forEach { sec ->
                            FilterChip(
                                selected = config.clipDurationSec == sec,
                                onClick = { onConfigChange(config.copy(clipDurationSec = sec)) },
                                label = { Text("${sec}s") },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    Text("Output Format & Quality", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = config.isVertical916,
                            onClick = { onConfigChange(config.copy(isVertical916 = true)) },
                            label = { Text("9:16 Shorts") },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !config.isVertical916,
                            onClick = { onConfigChange(config.copy(isVertical916 = false)) },
                            label = { Text("16:9 Wide") },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ExportResolution.entries.forEach { res ->
                            FilterChip(
                                selected = config.resolution == res,
                                onClick = { onConfigChange(config.copy(resolution = res)) },
                                label = { Text(res.label.substringBefore(" ")) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            Button(
                onClick = {
                    if (videoUrl.isNotBlank()) {
                        statusText = "Analyzing URL with yt-dlp..."
                        onStartFromUrl(videoUrl) { err -> statusText = err }
                    } else {
                        videoPicker.launch("video/*")
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp)
            ) {
                Text("Generate ${config.numClips} Viral Clip(s) (${config.clipDurationSec}s)", fontWeight = FontWeight.Bold)
            }

            if (statusText.isNotBlank()) {
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = Color(0xFFDC2626))
            }
        }
    }
}
