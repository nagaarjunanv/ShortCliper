package com.digiclips.pro.ui

import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.digiclips.pro.ai.CueClipper
import com.digiclips.pro.audio.AudioDecoder
import com.digiclips.pro.audio.SherpaTranscriber
import com.digiclips.pro.editor.*
import com.digiclips.pro.history.HistoryRepository
import com.digiclips.pro.history.PipelineRunRecord
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.models.ModelTier
import com.digiclips.pro.service.ClipPipelineService
import com.digiclips.pro.service.JobStatus
import com.digiclips.pro.service.PersistedPipelineJob
import com.digiclips.pro.service.PipelineJobStore
import com.digiclips.pro.video.Media3Clipper
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class Screen { HOME, MODELS, BRAND_STUDIO, PIPELINE, RESULTS, HISTORY, EDITOR }
enum class SourceMode { LOCAL, YOUTUBE_VOD, LIVE_STREAM }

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
        val brandRepo = BrandKitRepository(applicationContext)

        setContent {
            var isDarkStudio by remember { mutableStateOf(true) }
            val palette = if (isDarkStudio) DarkStudioPalette else LightStudioPalette
            CompositionLocalProvider(LocalStudioColors provides palette) {
                MaterialTheme(
                    colorScheme = if (isDarkStudio) {
                        darkColorScheme(
                            primary = palette.accent,
                            onPrimary = Color.White,
                            background = palette.bg,
                            onBackground = palette.textPrimary,
                            surface = palette.surface,
                            onSurface = palette.textPrimary,
                            surfaceVariant = palette.surfaceElevated,
                            onSurfaceVariant = palette.textSecondary,
                            outline = palette.border
                        )
                    } else {
                        lightColorScheme(
                            primary = palette.accent,
                            onPrimary = Color.White,
                            background = palette.bg,
                            onBackground = palette.textPrimary,
                            surface = palette.surface,
                            onSurface = palette.textPrimary,
                            surfaceVariant = palette.surfaceElevated,
                            onSurfaceVariant = palette.textSecondary,
                            outline = palette.border
                        )
                    }
                ) {
                    val context = LocalContext.current
                    val scope = rememberCoroutineScope()
                    val pipelineState by ClipPipelineService.state.collectAsState()

                    var screen by remember { mutableStateOf(if (pipelineState.isRunning) Screen.PIPELINE else Screen.HOME) }
                    var genConfig by remember { mutableStateOf(GenerationConfig()) }
                    var editorState by remember { mutableStateOf(ClipEditorState()) }
                    var cues by remember { mutableStateOf<List<WordCue>>(emptyList()) }
                    var renderedClips by remember { mutableStateOf<List<RenderedClipItem>>(emptyList()) }
                    var historyRuns by remember { mutableStateOf<List<PipelineRunRecord>>(historyRepo.loadAll()) }
                    var isExporting by remember { mutableStateOf(false) }
                    var isTranscribing by remember { mutableStateOf(false) }
                    var editorStatus by remember { mutableStateOf("") }
                    var homeError by remember { mutableStateOf("") }
                    var showMissingModelsDialog by remember { mutableStateOf<String?>(null) }

                    LaunchedEffect(pipelineState.finished, pipelineState.error) {
                        if (pipelineState.finished && screen == Screen.PIPELINE) {
                            if (pipelineState.error != null) {
                                homeError = pipelineState.error!!
                                screen = Screen.HOME
                            } else {
                                renderedClips = pipelineState.completedClips
                                cues = pipelineState.completedCues
                                historyRuns = historyRepo.loadAll()
                                screen = Screen.RESULTS
                            }
                            ClipPipelineService.resetState()
                        }
                    }

                    BackHandler(enabled = screen != Screen.HOME) {
                        when (screen) {
                            Screen.EDITOR -> screen = if (renderedClips.isNotEmpty()) Screen.RESULTS else Screen.HOME
                            Screen.RESULTS, Screen.MODELS, Screen.BRAND_STUDIO, Screen.HISTORY -> screen = Screen.HOME
                            Screen.PIPELINE, Screen.HOME -> {}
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
                        val whisperTiny = ModelCatalog.models.first { it.id == "whisper_tiny_int8" }
                        val whisperBase = ModelCatalog.models.first { it.id == "whisper_base_int8" }
                        val whisperSmall = ModelCatalog.models.first { it.id == "whisper_small_int8" }
                        val activeId = storage.getActiveModelId()
                        val llm = ModelCatalog.models.firstOrNull { it.id == activeId && it.tier != ModelTier.SPEECH }

                        val missing = mutableListOf<String>()
                        if (!storage.isDownloaded(vad)) missing += "• Silero VAD (~2 MB)"
                        if (!storage.isDownloaded(whisperTiny) && !storage.isDownloaded(whisperBase) && !storage.isDownloaded(whisperSmall)) {
                            missing += "• Whisper Tiny (~99 MB), Base (~161 MB), or Small (~375 MB)"
                        }
                        if (llm == null || !storage.isDownloaded(llm)) {
                            missing += "• An AI Brain model (Qwen 2.5 1.5B, Gemma 4 E2B, or Qwen 3 0.6B)"
                        }

                        if (missing.isNotEmpty()) {
                            showMissingModelsDialog = "Please download & activate these required models before clipping:\n\n" + missing.joinToString("\n")
                            return false
                        }
                        return true
                    }

                    val jobStore = remember { PipelineJobStore(File(context.filesDir, "active_job.json")) }
                    fun startBackgroundPipeline(uri: Uri?, youtubeUrl: String?, label: String, durMs: Long, sourceMode: SourceMode) {
                        if (sourceMode == SourceMode.LOCAL && !verifyRequiredModels()) return
                        homeError = ""
                        ClipPipelineService.resetState()
                        jobStore.save(
                            PersistedPipelineJob(
                                jobId = System.currentTimeMillis().toString(),
                                sourceUriString = uri?.toString() ?: "",
                                youtubeUrl = youtubeUrl ?: "",
                                sourceLabel = label,
                                durationMs = durMs,
                                numClips = genConfig.numClips,
                                clipDurationSec = genConfig.clipDurationSec,
                                isVertical916 = genConfig.isVertical916,
                                resolutionName = genConfig.resolution.name,
                                captionsEnabled = genConfig.captionsEnabled,
                                captionLanguageName = genConfig.captionLanguage.name,
                                activeWordColorHex = genConfig.activeWordColorHex,
                                hookEnabled = genConfig.hookEnabled,
                                customHookText = genConfig.customHookText,
                                sourceModeName = sourceMode.name,
                                status = JobStatus.QUEUED,
                                lastStage = 0
                            )
                        )

                        val intent = Intent(context, ClipPipelineService::class.java).apply {
                            action = ClipPipelineService.ACTION_START_JOB
                        }
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            context.startForegroundService(intent)
                        } else {
                            context.startService(intent)
                        }
                        screen = Screen.PIPELINE
                    }

                    when (screen) {
                        Screen.HOME -> HomeScreen(
                            storage = storage,
                            brandRepo = brandRepo,
                            config = genConfig,
                            errorText = homeError,
                            onConfigChange = { genConfig = it },
                            onOpenModels = { screen = Screen.MODELS },
                            onOpenBrandStudio = { screen = Screen.BRAND_STUDIO },
                            isDarkStudio = isDarkStudio,
                            onToggleTheme = { isDarkStudio = !isDarkStudio },
                            onOpenHistory = {
                                historyRuns = historyRepo.loadAll()
                                screen = Screen.HISTORY
                            },
                            onPickLocalVideo = { uri, dur ->
                                val fileName = resolveVideoDisplayName(context, uri)
                                startBackgroundPipeline(uri, null, fileName, dur, SourceMode.LOCAL)
                            },
                            onStartFromUrl = { url, mode -> startBackgroundPipeline(null, url, if (mode == SourceMode.LIVE_STREAM) "YouTube Live Stream" else "YouTube Video", 60_000L, mode) }
                        )
                        Screen.MODELS -> ModelManagerScreen(storage = storage, onDone = { screen = Screen.HOME })
                        Screen.BRAND_STUDIO -> BrandStudioScreen(repo = brandRepo, onBack = { screen = Screen.HOME })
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
                            currentStage = pipelineState.stage,
                            stageMessage = pipelineState.message.ifBlank { "Running in background..." },
                            onCancel = {
                                val cancelIntent = Intent(context, ClipPipelineService::class.java).apply {
                                    action = ClipPipelineService.ACTION_CANCEL_JOB
                                }
                                context.startService(cancelIntent)
                                screen = Screen.HOME
                            }
                        )
                        Screen.RESULTS -> ResultsScreen(
                            clips = renderedClips,
                            onSaveToGallery = { item ->
                                val f = item.renderedFilePath?.let { File(it) }
                                if (f != null && f.isFile && f.exists() && f.length() > 0L) {
                                    clipper.saveExistingFileToMovies(f)
                                } else {
                                    "Rendered clip is missing or empty. Export it again before saving."
                                }
                            },
                            onExportSrt = { item ->
                                val rel = CueClipper.clipCuesToWindow(cues, item.candidate.editorState.startMs, item.candidate.editorState.endMs)
                                if (rel.isEmpty()) {
                                    "No captions to export."
                                } else {
                                    fun fmt(us: Long): String {
                                        val ms = us / 1000L
                                        val h = ms / 3600000L
                                        val m = (ms % 3600000L) / 60000L
                                        val s = (ms % 60000L) / 1000L
                                        val r = ms % 1000L
                                        return "%02d:%02d:%02d,%03d".format(h, m, s, r)
                                    }
                                    val sb = StringBuilder()
                                    rel.forEachIndexed { i, c ->
                                        sb.append("${i + 1}\n${fmt(c.startUs)} --> ${fmt(c.endUs)}\n${c.word}\n\n")
                                    }
                                    val outDir = File(context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOCUMENTS), "DigiClipsPro").apply { mkdirs() }
                                    val f = File(outDir, "Clip_${item.candidate.index}_${System.currentTimeMillis()}.srt")
                                    f.writeText(sb.toString())
                                    "Exported .SRT: ${f.name}"
                                }
                            },
                            onEditInStudio = { item ->
                                editorState = item.candidate.editorState
                                editorStatus = ""
                                screen = Screen.EDITOR
                            },
                            onOpenHistory = {
                                historyRuns = historyRepo.loadAll()
                                screen = Screen.HISTORY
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
                                            val prefix = when {
                                                File(dir, "small-encoder.int8.onnx").exists() &&
                                                    File(dir, "small-decoder.int8.onnx").exists() &&
                                                    File(dir, "small-tokens.txt").exists() -> "small"
                                                File(dir, "base-encoder.int8.onnx").exists() &&
                                                    File(dir, "base-decoder.int8.onnx").exists() &&
                                                    File(dir, "base-tokens.txt").exists() -> "base"
                                                else -> "tiny"
                                            }
                                            val transcriber = SherpaTranscriber(
                                                vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                                                whisperEncoderPath = File(dir, "$prefix-encoder.int8.onnx").absolutePath,
                                                whisperDecoderPath = File(dir, "$prefix-decoder.int8.onnx").absolutePath,
                                                whisperTokensPath = File(dir, "$prefix-tokens.txt").absolutePath
                                            )
                                            val pcm = AudioDecoder.decodeTo16kMonoFloat(
                                                context, Uri.parse(state.sourceUriString), state.startMs, state.endMs
                                            )
                                            val localCues = transcriber.transcribeToWordCues(pcm, state.captionLanguage.whisperCode)
                                            val sourceOffsetUs = state.startMs * 1000L
                                            localCues.map { cue ->
                                                cue.copy(startUs = cue.startUs + sourceOffsetUs, endUs = cue.endUs + sourceOffsetUs)
                                            }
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
                            onExport = { updated, editedCues ->
                                editorState = updated
                                cues = editedCues
                                isExporting = true
                                editorStatus = "Rendering 9:16 MP4 via Media3 GPU..."
                                val relCues = CueClipper.clipCuesToWindow(editedCues, updated.startMs, updated.endMs)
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
}

@Composable
fun HomeScreen(
    storage: ModelStorageManager,
    brandRepo: BrandKitRepository,
    config: GenerationConfig,
    errorText: String,
    onConfigChange: (GenerationConfig) -> Unit,
    isDarkStudio: Boolean,
    onToggleTheme: () -> Unit,
    onOpenModels: () -> Unit,
    onOpenBrandStudio: () -> Unit,
    onOpenHistory: () -> Unit,
    onPickLocalVideo: (Uri, Long) -> Unit,
    onStartFromUrl: (String, SourceMode) -> Unit
) {
    val sc = StudioTheme.colors
    val context = LocalContext.current
    var videoUrl by remember { mutableStateOf("") }
    var sourceMode by remember { mutableStateOf(SourceMode.LOCAL) }
    val activeModelId = storage.getActiveModelId()
    val activeModelName = ModelCatalog.models.firstOrNull { it.id == activeModelId }?.name ?: "None (Tap Model Manager)"
    val activeBrand = remember(brandRepo) { brandRepo.getActivePreset() }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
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
        containerColor = sc.bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = sc.surface, titleContentColor = sc.textPrimary),
                title = { Text("DigiClips Pro", fontWeight = FontWeight.Bold) },
                actions = {
                    TextButton(onClick = onToggleTheme) {
                        Text(if (isDarkStudio) "Light" else "Dark", color = sc.textSecondary, fontWeight = FontWeight.SemiBold)
                    }
                    TextButton(onClick = onOpenHistory) {
                        Text("History", fontWeight = FontWeight.Bold, color = sc.accent)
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
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.horizontalGradient(listOf(Color(0xFF4F46E5), Color(0xFF7C3AED), Color(0xFF2563EB))),
                        RoundedCornerShape(18.dp)
                    )
                    .padding(16.dp)
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("ON-DEVICE VIRAL STUDIO", color = Color(0xFFE0E7FF), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Text("Turn Long Videos into Viral Shorts", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Qwen 2.5 / Gemma 4 · VAD · Whisper · Audio & Visual Signals", color = Color(0xFFC7D2FE), style = MaterialTheme.typography.bodySmall)
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = sc.surface),
                border = BorderStroke(1.dp, sc.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("VIDEO SOURCE", style = MaterialTheme.typography.labelSmall, color = sc.accent, fontWeight = FontWeight.Bold)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(SourceMode.LOCAL, SourceMode.YOUTUBE_VOD, SourceMode.LIVE_STREAM).forEach { mode ->
                            FilterChip(
                                selected = sourceMode == mode,
                                onClick = { sourceMode = mode },
                                label = { Text(when (mode) {
                                    SourceMode.LOCAL -> "Local"
                                    SourceMode.YOUTUBE_VOD -> "YouTube VOD"
                                    SourceMode.LIVE_STREAM -> "Live Stream"
                                }, style = MaterialTheme.typography.labelSmall) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (sourceMode == SourceMode.LOCAL) {
                        Button(
                            onClick = { videoPicker.launch(arrayOf("video/*")) },
                            colors = ButtonDefaults.buttonColors(containerColor = sc.accent),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().height(48.dp)
                        ) { Text("Choose Video from Gallery", fontWeight = FontWeight.SemiBold) }
                    } else {
                        OutlinedTextField(
                            value = videoUrl,
                            onValueChange = { videoUrl = it },
                            label = { Text(if (sourceMode == SourceMode.LIVE_STREAM) "Paste YouTube Live URL" else "Paste YouTube Video URL") },
                            placeholder = { Text("https://www.youtube.com/live/...") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Text(
                            if (sourceMode == SourceMode.LIVE_STREAM)
                                "Checks that the stream is live, monitors chat activity, then captures an HLS clip when a real spike is detected."
                            else
                                "Uses the recovered APK workflow: metadata and timed captions first, then selected HLS/DASH clip windows.",
                            color = sc.textSecondary, style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // AI Brain + Brand Studio Quick Cards
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(
                    onClick = onOpenModels,
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = sc.surface),
                    border = BorderStroke(1.dp, sc.border),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("AI BRAIN", style = MaterialTheme.typography.labelSmall, color = sc.accent, fontWeight = FontWeight.Bold)
                        Text(activeModelName.substringBefore(" ("), color = sc.textPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text("Qwen 2.5 · Gemma 4 · VAD", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                    }
                }
                Card(
                    onClick = onOpenBrandStudio,
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = sc.surface),
                    border = BorderStroke(1.dp, sc.border),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("BRAND STUDIO", style = MaterialTheme.typography.labelSmall, color = sc.accent, fontWeight = FontWeight.Bold)
                        Text(activeBrand.name, color = sc.textPrimary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, maxLines = 1)
                        Text("Logo · Text · Watermark", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = sc.surface),
                border = BorderStroke(1.dp, sc.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Dynamic Auto-Captions", color = sc.textPrimary, fontWeight = FontWeight.Bold)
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
                        Text("Hook Title Header", color = sc.textPrimary, fontWeight = FontWeight.Bold)
                        Switch(checked = config.hookEnabled, onCheckedChange = { onConfigChange(config.copy(hookEnabled = it)) })
                    }
                    Text("Select Caption Style:", color = sc.textPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(
                            Triple("Viral Yellow", "VIRAL MOMENT", 0xFFFACC15L),
                            Triple("Neon Cyan", "NEXT LEVEL", 0xFF22D3EEL),
                            Triple("Modern Clean", "TRENDING", 0xFFFFFFFFL),
                            Triple("Energy Lime", "INSANE", 0xFF4ADE80L),
                            Triple("Sunset Amber", "MUST WATCH", 0xFFFB923CL)
                        ).forEach { (styleName, sample, hex) ->
                            val sel = config.activeWordColorHex == hex
                            Card(
                                onClick = { onConfigChange(config.copy(activeWordColorHex = hex)) },
                                border = BorderStroke(if (sel) 2.dp else 1.dp, if (sel) sc.accent else sc.border),
                                colors = CardDefaults.cardColors(containerColor = if (sel) sc.accentSoft else sc.surfaceElevated)
                            ) {
                                Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Box(Modifier.background(Color(0xFF0F172A), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp)) {
                                        Text(sample, color = Color(hex), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.ExtraBold)
                                    }
                                    Text(styleName, color = sc.textPrimary, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("WAIT FOR IT! 😱🔥", "HE DID NOT EXPECT THIS 😂", "INSANE CLUTCH 🔥").forEach { preset ->
                            AssistChip(onClick = { onConfigChange(config.copy(customHookText = preset)) }, label = { Text(preset, style = MaterialTheme.typography.labelSmall) })
                        }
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
                colors = CardDefaults.cardColors(containerColor = sc.surface),
                border = BorderStroke(1.dp, sc.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("CLIP OUTPUT", style = MaterialTheme.typography.labelSmall, color = sc.accent, fontWeight = FontWeight.Bold)
                    Text("Number of Viral Clips", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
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

                    Text("Clip Length (Per Clip)", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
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

                    Text("Output Format & Quality", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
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
                    when (sourceMode) {
                        SourceMode.LOCAL -> videoPicker.launch(arrayOf("video/*"))
                        SourceMode.YOUTUBE_VOD -> if (videoUrl.isNotBlank()) onStartFromUrl(videoUrl, SourceMode.YOUTUBE_VOD)
                        SourceMode.LIVE_STREAM -> if (videoUrl.isNotBlank()) onStartFromUrl(videoUrl, SourceMode.LIVE_STREAM)
                    }
                },
                enabled = sourceMode == SourceMode.LOCAL || videoUrl.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = sc.accent),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().height(54.dp)
            ) {
                Text(
                    when (sourceMode) {
                        SourceMode.LOCAL -> "Analyze Local Video"
                        SourceMode.YOUTUBE_VOD -> "Find & Download Viral Clips"
                        SourceMode.LIVE_STREAM -> "Start Live Monitoring"
                    },
                    fontWeight = FontWeight.Bold
                )
            }

            if (errorText.isNotBlank()) {
                Text(errorText, style = MaterialTheme.typography.bodySmall, color = sc.danger)
            }
        }
    }
}

private fun resolveVideoDisplayName(context: android.content.Context, uri: Uri): String {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        }
    }.getOrNull()
    val raw = queried?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "Local Video"
    return raw.substringBeforeLast('.').ifBlank { raw }
}
