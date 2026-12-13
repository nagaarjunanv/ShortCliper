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
    var showCreativeSettings by remember { mutableStateOf(false) }
    val activeModelId = storage.getActiveModelId()
    val activeModelName = ModelCatalog.models.firstOrNull { it.id == activeModelId }?.name ?: "Choose an AI model"
    val activeBrand = remember(brandRepo) { brandRepo.getActivePreset() }

    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val retriever = MediaMetadataRetriever()
            val durationMs = try {
                retriever.setDataSource(context, uri)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 30_000L
            } catch (_: Exception) {
                30_000L
            } finally {
                runCatching { retriever.release() }
            }
            onPickLocalVideo(uri, durationMs)
        }
    }

    @Composable
    fun SectionCard(content: @Composable ColumnScope.() -> Unit) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = sc.surface),
            border = BorderStroke(1.dp, sc.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(13.dp), content = content)
        }
    }

    @Composable
    fun SectionHeading(title: String, subtitle: String? = null, trailing: (@Composable () -> Unit)? = null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, color = sc.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                if (!subtitle.isNullOrBlank()) Text(subtitle, color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
            }
            trailing?.invoke()
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = sc.bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = sc.bg, titleContentColor = sc.textPrimary),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(0.dp)) {
                        Text("DigiClips", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.ExtraBold)
                        Text("CREATOR WORKSPACE", style = MaterialTheme.typography.labelSmall, color = sc.textSecondary, fontWeight = FontWeight.Bold)
                    }
                },
                actions = {
                    TextButton(onClick = onToggleTheme) { Text(if (isDarkStudio) "Light" else "Dark", color = sc.textSecondary) }
                    TextButton(onClick = onOpenHistory) { Text("Projects", color = sc.accent, fontWeight = FontWeight.Bold) }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(innerPadding).verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(26.dp),
                colors = CardDefaults.cardColors(containerColor = sc.surfaceElevated),
                border = BorderStroke(1.dp, sc.border)
            ) {
                Box(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(sc.accent.copy(alpha = 0.22f), sc.surfaceElevated, sc.surface)))) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Surface(color = sc.accentSoft, shape = RoundedCornerShape(50)) {
                            Text("ON-DEVICE VIDEO STUDIO", Modifier.padding(horizontal = 11.dp, vertical = 6.dp), color = sc.accent, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                        Text("Make your next\nstandout moment.", color = sc.textPrimary, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.ExtraBold)
                        Text("Find the strongest moments, shape the story, and export ready-to-post clips.", color = sc.textSecondary, style = MaterialTheme.typography.bodyMedium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onOpenModels, shape = RoundedCornerShape(13.dp), border = BorderStroke(1.dp, sc.border)) {
                                Text("AI Brain", color = sc.textPrimary)
                            }
                            OutlinedButton(onClick = onOpenBrandStudio, shape = RoundedCornerShape(13.dp), border = BorderStroke(1.dp, sc.border)) {
                                Text("Brand Studio", color = sc.textPrimary)
                            }
                        }
                    }
                }
            }

            SectionCard {
                SectionHeading("Start a project", "Choose where your footage comes from")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf(SourceMode.LOCAL, SourceMode.YOUTUBE_VOD, SourceMode.LIVE_STREAM).forEach { mode ->
                        val selected = sourceMode == mode
                        val label = when (mode) { SourceMode.LOCAL -> "Device"; SourceMode.YOUTUBE_VOD -> "YouTube"; SourceMode.LIVE_STREAM -> "Live" }
                        Surface(
                            onClick = { sourceMode = mode },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(14.dp),
                            color = if (selected) sc.accentSoft else sc.surfaceElevated,
                            border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) sc.accent else sc.border)
                        ) {
                            Column(Modifier.padding(vertical = 12.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(when (mode) { SourceMode.LOCAL -> "▣"; SourceMode.YOUTUBE_VOD -> "▶"; SourceMode.LIVE_STREAM -> "●" }, color = if (selected) sc.accent else sc.textSecondary, style = MaterialTheme.typography.titleLarge)
                                Text(label, color = if (selected) sc.accent else sc.textPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                when (sourceMode) {
                    SourceMode.LOCAL -> {
                        Text("Select a video from your device. Long recordings are supported within available storage and device limits.", color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { videoPicker.launch(arrayOf("video/*")) }, modifier = Modifier.fillMaxWidth().height(50.dp), shape = RoundedCornerShape(15.dp), colors = ButtonDefaults.buttonColors(containerColor = sc.accent)) {
                            Text("Choose video", fontWeight = FontWeight.Bold)
                        }
                    }
                    SourceMode.YOUTUBE_VOD, SourceMode.LIVE_STREAM -> {
                        OutlinedTextField(
                            value = videoUrl,
                            onValueChange = { videoUrl = it },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            label = { Text(if (sourceMode == SourceMode.LIVE_STREAM) "Live stream URL" else "YouTube video URL") },
                            placeholder = { Text(if (sourceMode == SourceMode.LIVE_STREAM) "youtube.com/live/..." else "youtube.com/watch?v=...") }
                        )
                        Text(
                            if (sourceMode == SourceMode.LIVE_STREAM) "Monitor the live chat and capture moments when audience activity rises. The stream must be publicly accessible."
                            else "Review video metadata and available timed signals before downloading selected moments.",
                            color = sc.textSecondary, style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            SectionCard {
                SectionHeading("Output", "Set the clip count, duration and delivery format")
                Text("CLIPS", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    (1..5).forEach { n ->
                        FilterChip(selected = config.numClips == n, onClick = { onConfigChange(config.copy(numClips = n)) }, label = { Text("$n") }, modifier = Modifier.weight(1f))
                    }
                }
                Text("LENGTH PER CLIP", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf(20, 30, 40, 60).forEach { sec ->
                        FilterChip(selected = config.clipDurationSec == sec, onClick = { onConfigChange(config.copy(clipDurationSec = sec)) }, label = { Text("${sec}s") }, modifier = Modifier.weight(1f))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = config.isVertical916, onClick = { onConfigChange(config.copy(isVertical916 = true)) }, label = { Text("9:16 Shorts") }, modifier = Modifier.weight(1f))
                    FilterChip(selected = !config.isVertical916, onClick = { onConfigChange(config.copy(isVertical916 = false)) }, label = { Text("16:9 Wide") }, modifier = Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    ExportResolution.entries.forEach { res ->
                        FilterChip(selected = config.resolution == res, onClick = { onConfigChange(config.copy(resolution = res)) }, label = { Text(res.label.substringBefore(" ")) }, modifier = Modifier.weight(1f))
                    }
                }
            }

            SectionCard {
                SectionHeading("Creative controls", "Captions and opening hook", trailing = {
                    TextButton(onClick = { showCreativeSettings = !showCreativeSettings }) { Text(if (showCreativeSettings) "Less" else "Customize", color = sc.accent) }
                })
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Dynamic captions", color = sc.textPrimary, fontWeight = FontWeight.SemiBold)
                        Text("Animated word highlighting", color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = config.captionsEnabled, onCheckedChange = { onConfigChange(config.copy(captionsEnabled = it)) })
                }
                if (config.captionsEnabled) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        CaptionLanguage.entries.forEach { lang ->
                            FilterChip(selected = config.captionLanguage == lang, onClick = { onConfigChange(config.copy(captionLanguage = lang)) }, label = { Text(lang.label) })
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Opening hook", color = sc.textPrimary, fontWeight = FontWeight.SemiBold)
                        Text("Add a title before the main clip", color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                    }
                    Switch(checked = config.hookEnabled, onCheckedChange = { onConfigChange(config.copy(hookEnabled = it)) })
                }
                if (showCreativeSettings) {
                    Text("HIGHLIGHT COLOUR", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        listOf("Yellow" to 0xFFFACC15L, "Cyan" to 0xFF22D3EEL, "White" to 0xFFFFFFFFL, "Lime" to 0xFF4ADE80L, "Amber" to 0xFFFB923CL).forEach { (name, hex) ->
                            FilterChip(selected = config.activeWordColorHex == hex, onClick = { onConfigChange(config.copy(activeWordColorHex = hex)) }, label = { Text(name) })
                        }
                    }
                    OutlinedTextField(value = config.customHookText, onValueChange = { onConfigChange(config.copy(customHookText = it)) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), label = { Text("Custom hook (optional)") }, placeholder = { Text("Leave blank to use the selected moment") }, singleLine = false, minLines = 1, maxLines = 2)
                }
            }

            Button(
                onClick = {
                    when (sourceMode) {
                        SourceMode.LOCAL -> videoPicker.launch(arrayOf("video/*"))
                        SourceMode.YOUTUBE_VOD, SourceMode.LIVE_STREAM -> if (videoUrl.isNotBlank()) onStartFromUrl(videoUrl.trim(), sourceMode)
                    }
                },
                enabled = sourceMode == SourceMode.LOCAL || videoUrl.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(56.dp),
                shape = RoundedCornerShape(17.dp),
                colors = ButtonDefaults.buttonColors(containerColor = sc.accent)
            ) {
                Text(when (sourceMode) { SourceMode.LOCAL -> "Analyze video"; SourceMode.YOUTUBE_VOD -> "Find my best moments"; SourceMode.LIVE_STREAM -> "Start live monitoring" }, fontWeight = FontWeight.Bold)
            }
            if (errorText.isNotBlank()) {
                Surface(color = sc.danger.copy(alpha = 0.10f), shape = RoundedCornerShape(13.dp), border = BorderStroke(1.dp, sc.danger.copy(alpha = 0.35f))) {
                    Text(errorText, Modifier.padding(12.dp), color = sc.danger, style = MaterialTheme.typography.bodySmall)
                }
            }
            Text("Private by design · Your editing controls stay on this device", Modifier.fillMaxWidth(), color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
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
