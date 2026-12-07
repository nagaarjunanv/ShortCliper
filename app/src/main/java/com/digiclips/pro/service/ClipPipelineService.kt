package com.digiclips.pro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chaquo.python.Python
import com.digiclips.pro.ai.*
import com.digiclips.pro.audio.AudioDecoder
import com.digiclips.pro.audio.SherpaTranscriber
import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.editor.*
import com.digiclips.pro.history.HistoryRepository
import com.digiclips.pro.history.StageStatusLog
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.ui.RenderedClipItem
import com.digiclips.pro.video.Media3Clipper
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class PipelineUiState(
    val isRunning: Boolean = false,
    val stage: Int = 1,
    val message: String = "",
    val completedClips: List<RenderedClipItem> = emptyList(),
    val completedCues: List<WordCue> = emptyList(),
    val error: String? = null,
    val finished: Boolean = false
)

class ClipPipelineService : Service() {
    companion object {
        private const val CHANNEL_ID = "digiclips_pipeline_channel"
        private const val NOTIF_ID = 4041
        const val ACTION_START_JOB = "com.digiclips.pro.ACTION_START_JOB"
        const val ACTION_CANCEL_JOB = "com.digiclips.pro.ACTION_CANCEL_JOB"

        private val _state = MutableStateFlow(PipelineUiState())
        val state = _state.asStateFlow()

        fun resetState() {
            _state.value = PipelineUiState()
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var activeJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var cancelRequested = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val jobStore = PipelineJobStore(File(filesDir, "active_job.json"))
        if (intent?.action == ACTION_CANCEL_JOB) {
            cancelRequested = true
            activeJob?.cancel()
            jobStore.updateStatus(JobStatus.CANCELLED, _state.value.stage)
            _state.value = PipelineUiState(isRunning = false, error = "Cancelled by user.", finished = true)
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        cancelRequested = false
        createChannel()
        val notif = buildNotification("Starting 4-step local AI pipeline...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DigiClipsPro::PipelineLock").apply {
            acquire(30 * 60 * 1000L)
        }

        activeJob?.cancel()
        activeJob = serviceScope.launch {
            try {
                val persisted = jobStore.load()
                if (persisted == null) {
                    _state.value = PipelineUiState(isRunning = false, error = "No persisted job found.", finished = true)
                } else {
                    runPersistedJob(persisted, jobStore)
                }
            } catch (_: CancellationException) {
                jobStore.updateStatus(JobStatus.CANCELLED, _state.value.stage)
            } finally {
                releaseWakeLock()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_REDELIVER_INTENT
    }

    private suspend fun runPersistedJob(job: PersistedPipelineJob, jobStore: PipelineJobStore) {
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val historyRepo = HistoryRepository(applicationContext)
        val brain = QwenViralBrain(applicationContext)
        val stageLogs = mutableListOf<StageStatusLog>()
        val dir = storage.modelsDir

        val resolution = runCatching { ExportResolution.valueOf(job.resolutionName) }.getOrDefault(ExportResolution.HD_720)
        val captionLang = runCatching { CaptionLanguage.valueOf(job.captionLanguageName) }.getOrDefault(CaptionLanguage.TANGLISH)

        var activeUri: Uri? = job.sourceUriString.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
        var durationMs = job.durationMs
        var sourceLabel = job.sourceLabel
        val heatmapWindows = mutableListOf<Pair<Long, Long>>()
        val discoverySignals = mutableListOf<HighlightSignal>()
        var youtubeCaptionContext = ""
        var youtubeChapterContext = ""
        val youtubeCaptionEvents = mutableListOf<TimedCaptionEvent>()

        // STAGE 1: Import (YouTube download if URL)
        jobStore.updateStatus(JobStatus.RUNNING, 1)
        updateStatus(1, "Importing video & preparing bounded-memory audio stream...")
        if (job.youtubeUrl.isNotBlank()) {
            val ytRes = withContext(Dispatchers.IO) {
                runCatching {
                    val jsonStr = Python.getInstance()
                        .getModule("stream_analyzer")
                        .callAttr("download_youtube_video", job.youtubeUrl, cacheDir.absolutePath, job.clipDurationSec, job.numClips)
                        .toString()
                    JSONObject(jsonStr)
                }
            }
            ytRes.onSuccess { obj ->
                sourceLabel = obj.optString("title", "YouTube Video")
                durationMs = obj.optLong("duration_sec", 60L) * 1000L
                val localPath = obj.optString("local_path", "")
                if (localPath.isNotBlank() && File(localPath).exists()) {
                    activeUri = Uri.fromFile(File(localPath))
                }
                youtubeCaptionContext = obj.optString("transcript_script", "").take(8_000)
                val captionEvents = obj.optJSONArray("caption_events")
                if (captionEvents != null) {
                    for (i in 0 until captionEvents.length()) {
                        val event = captionEvents.optJSONObject(i) ?: continue
                        val st = event.optLong("start_ms", -1L)
                        val en = event.optLong("end_ms", -1L)
                        val text = event.optString("text", "")
                        if (st >= 0L && text.isNotBlank()) youtubeCaptionEvents += TimedCaptionEvent(st, en, text)
                    }
                }
                val peaks = obj.optJSONArray("heatmap_peaks")
                if (peaks != null) {
                    for (i in 0 until peaks.length()) {
                        val peak = peaks.optJSONObject(i) ?: continue
                        val st = (peak.optDouble("start_sec", -1.0) * 1000.0).toLong()
                        val en = (peak.optDouble("end_sec", -1.0) * 1000.0).toLong()
                        if (st >= 0L && en > st) {
                            discoverySignals += HighlightSignal(st, en, "replay", peak.optDouble("value", 0.0).toFloat().coerceIn(0f, 1f))
                            heatmapWindows += st to en
                        }
                    }
                }
                val chapters = obj.optJSONArray("chapters")
                if (chapters != null) {
                    val chapterLines = mutableListOf<String>()
                    for (i in 0 until chapters.length()) {
                        val chapter = chapters.optJSONObject(i) ?: continue
                        val st = (chapter.optDouble("start_sec", -1.0) * 1000.0).toLong()
                        val en = (chapter.optDouble("end_sec", -1.0) * 1000.0).toLong()
                        val title = chapter.optString("title", "").take(120)
                        if (st >= 0L && en > st) {
                            discoverySignals += HighlightSignal(st, en, "chapter", 0.5f, 0.7f)
                            chapterLines += "${st / 1000}s-${en / 1000}s: $title"
                        }
                    }
                    youtubeChapterContext = chapterLines.joinToString("\n").take(1200)
                }
                // Compatibility with older Python extractor output.
                if (heatmapWindows.isEmpty()) {
                    val cands = obj.optJSONArray("candidates")
                    if (cands != null) for (i in 0 until cands.length()) {
                        val c = cands.optJSONObject(i) ?: continue
                        val st = c.optLong("start_ms", -1L)
                        val en = c.optLong("end_ms", -1L)
                        if (st >= 0L && en > st) {
                            heatmapWindows += st to en
                            discoverySignals += HighlightSignal(st, en, "replay", c.optDouble("heat", 0.5).toFloat().coerceIn(0f, 1f), 0.6f)
                        }
                    }
                }
            }.onFailure { err ->
                stageLogs += StageStatusLog("1. Import & Pre-Filter", false, "YouTube import failed: ${err.message}")
            }
        }

        val targetUri = activeUri
        if (targetUri == null) {
            jobStore.updateStatus(JobStatus.FAILED, 1)
            _state.value = PipelineUiState(isRunning = false, error = "No valid video source available.", finished = true)
            return
        }

        // STAGE 1 & 2 COMBINED STREAMING: Decode complete audio in 60s chunks (no 10-minute cap!) -> RMS bins + Silero VAD + Whisper
        jobStore.updateStatus(JobStatus.RUNNING, 2)
        updateStatus(2, "Streaming audio chunks -> Silero VAD + Whisper (${captionLang.label})...")
        var energySummary = com.digiclips.pro.audio.AudioEnergySummary(5, FloatArray(0), 0)
        var allCues: List<WordCue> = emptyList()
        var vadIntervals: List<VadSpeechInterval> = emptyList()
        var exactTimestamps = false

        val transcriber = buildBestTranscriber(dir)
        val langCode = if (captionLang == CaptionLanguage.TAMIL) "ta" else "en"

        val streamRes = withContext(Dispatchers.IO) {
            runCatching {
                val session = if (transcriber.isReady()) transcriber.createStreamingSession(langCode) else null
                try {
                    energySummary = AudioDecoder.stream16kMonoChunks(
                        context = applicationContext,
                        uri = targetUri,
                        startMs = 0L,
                        endMs = Long.MAX_VALUE,
                        chunkDurationSec = 60,
                        shouldCancel = { cancelRequested }
                    ) { chunkStartSample, pcmChunk ->
                        session?.acceptChunk(chunkStartSample, pcmChunk)
                    }
                    if (session != null) {
                        val out = session.finish()
                        allCues = out.cues
                        vadIntervals = out.vadIntervals
                        exactTimestamps = out.usedExactTokenTimestamps
                    }
                } finally {
                    session?.close()
                }
            }
        }

        var usedYouTubeCaptionFallback = false
        if (allCues.isEmpty() && youtubeCaptionEvents.isNotEmpty()) {
            val captionResult = YouTubeCaptionCueAdapter.toWordCues(youtubeCaptionEvents)
            allCues = captionResult.cues
            if (vadIntervals.isEmpty()) vadIntervals = captionResult.speechIntervals
            usedYouTubeCaptionFallback = allCues.isNotEmpty()
        }

        if (streamRes.isSuccess && energySummary.totalDecodedSec > 0) {
            stageLogs += StageStatusLog("1. Import & Audio Scan", true, "Streamed ${energySummary.totalDecodedSec}s audio in bounded 60s chunks")
            val timingNote = if (exactTimestamps) "exact token timestamps" else "estimated VAD/subtitle-segment timing"
            stageLogs += StageStatusLog("2. Transcribe Audio", allCues.isNotEmpty(), "Extracted ${allCues.size} word cues ($timingNote)")
        } else {
            stageLogs += StageStatusLog("1. Import & Audio Scan", false, streamRes.exceptionOrNull()?.message ?: "Audio stream failed")
            val captionNote = if (usedYouTubeCaptionFallback) "Using ${allCues.size} estimated word cues from YouTube subtitles" else "Skipped: no local transcript or usable YouTube subtitles"
            stageLogs += StageStatusLog("2. Transcribe Audio", allCues.isNotEmpty(), captionNote)
        }

        val discoveredWindows = HighlightDiscovery.discover(
            durationMs = durationMs,
            targetDurationMs = job.clipDurationSec * 1000L,
            rmsBins = energySummary.binRmsValues,
            binDurationSec = energySummary.binDurationSec,
            vadIntervals = vadIntervals,
            externalSignals = discoverySignals,
            limit = 10
        )
        val discoveryEvidence = buildString {
            discoveredWindows.forEachIndexed { index, candidate ->
                append("Candidate ${index + 1}: ${candidate.startMs / 1000.0}-${candidate.endMs / 1000.0}s; ")
                append("pre-rank=${candidate.score}/100; evidence=${candidate.evidence.joinToString(", ").ifBlank { "no independent signal" }}\n")
            }
            if (youtubeChapterContext.isNotBlank()) append("Chapter boundaries:\n$youtubeChapterContext")
            if (discoverySignals.none { it.kind == "replay" }) append("\nReplay heatmap unavailable; do not infer audience replay behaviour.")
        }.take(2600)
        val audioEnergyWindows = discoveredWindows.map { it.startMs to it.endMs }

        // STAGE 3: Chunked Full-Transcript Qwen 3 Candidate Generation + Global Reranking
        jobStore.updateStatus(JobStatus.RUNNING, 3)
        updateStatus(3, "AI Brain ranking story hooks from transcript + discovered signal windows...")
        val activeId = storage.getActiveModelId()
        val llmModel = ModelCatalog.models.firstOrNull { it.id == activeId }
        val rawProposals = mutableListOf<RawClipProposal>()

        val step3Res = withContext(Dispatchers.IO) {
            runCatching {
                requireNotNull(llmModel) { "No on-device reasoning model selected" }
                val chunks = TranscriptChunker.buildChunks(allCues, maxCharsPerChunk = 1400, overlapBuckets = 1)
                require(chunks.isNotEmpty()) { "Empty transcript" }

                brain.init(File(dir, llmModel.files.first().fileName).absolutePath)
                try {
                    chunks.forEachIndexed { idx, chunk ->
                        if (cancelRequested) throw CancellationException()
                        updateStatus(3, "AI Brain scanning transcript chunk ${idx + 1}/${chunks.size} (${chunk.startSec}s-${chunk.endSec}s)...")
                        val chunkStartMs = chunk.startSec * 1000L
                        val chunkEndMs = chunk.endSec * 1000L
                        val chunkCaptionContext = youtubeCaptionEvents
                            .filter { it.endMs >= chunkStartMs && it.startMs <= chunkEndMs }
                            .joinToString("\n") { "[${it.startMs / 1000}s] ${it.text}" }
                            .take(1200)
                            .ifBlank { youtubeCaptionContext.take(1200) }
                        val reply = brain.selectViralSegments(
                            timestampedTranscript = chunk.formattedText,
                            numClips = job.numClips,
                            targetClipSec = job.clipDurationSec,
                            languageHint = captionLang.label,
                            discoveryEvidence = discoveryEvidence,
                            externalCaptionContext = chunkCaptionContext
                        )
                        val arrStart = reply.indexOf("[")
                        val arrEnd = reply.lastIndexOf("]")
                        if (arrStart >= 0 && arrEnd > arrStart) {
                            val jsonArr = JSONArray(reply.substring(arrStart, arrEnd + 1))
                            for (i in 0 until jsonArr.length()) {
                                val o = jsonArr.getJSONObject(i)
                                // Keep fractional-second AI boundaries; VAD snapping below
                                // then refines them to actual spoken phrase boundaries.
                                val stMs = (o.optDouble("start_sec", chunk.startSec.toDouble()) * 1000.0).toLong()
                                val enMs = (o.optDouble("end_sec", stMs / 1000.0 + job.clipDurationSec) * 1000.0).toLong()
                                val hookMs = if (o.has("hook_start_sec") && !o.isNull("hook_start_sec"))
                                    (o.optDouble("hook_start_sec") * 1000.0).toLong() else null
                                rawProposals += RawClipProposal(
                                    startMs = stMs,
                                    endMs = enMs,
                                    hookHeadline = job.customHookText.ifBlank { o.optString("hook_headline", "WAIT FOR THIS! 😱🔥") },
                                    llmScore = o.optInt("viral_score", 80).coerceIn(0, 100),
                                    summary = o.optString("summary", "Highlight segment."),
                                    whyViral = o.optString("why_viral", "Strong spoken hook."),
                                    hookStartMs = hookMs
                                )
                            }
                        }
                    }
                } finally {
                    brain.closeSafely()
                }
            }
        }

        // Top up proposals with audio energy / heatmap windows if Qwen returned fewer than job.numClips
        audioEnergyWindows.forEachIndexed { idx, (st, en) ->
            val firstWords = CueClipper.clipCuesToWindow(allCues, st, en).take(5).joinToString(" ") { it.word }.uppercase()
            val autoHook = job.customHookText.ifBlank { if (firstWords.isNotBlank()) "$firstWords 🔥" else "PEAK MOMENT #${idx + 1} 😱" }
            rawProposals += RawClipProposal(
                startMs = st,
                endMs = en,
                hookHeadline = autoHook,
                llmScore = null,
                summary = "High-energy moment from ${st / 1000}s to ${en / 1000}s.",
                whyViral = "Cheap multi-signal candidate discovery: ${discoveredWindows.getOrNull(idx)?.evidence?.joinToString(", ") ?: "fallback candidate"}. Semantic story ranking is still required."
            )
        }

        // Refine boundaries (honour start_sec/end_sec, snap to VAD, enforce duration limits, deduplicate overlaps)
        val refinedClips = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = rawProposals,
            vadIntervals = vadIntervals,
            videoDurationMs = durationMs,
            targetDurationMs = job.clipDurationSec * 1000L,
            maxClips = job.numClips
        )

        val candidates = refinedClips.mapIndexed { idx, prop ->
            val scored = ViralScorer.scoreClipFromBins(
                energySummary.binRmsValues, energySummary.binDurationSec, allCues, prop.startMs, prop.endMs, prop.llmScore
            )
            GeneratedClipCandidate(
                index = idx + 1,
                editorState = ClipEditorState(
                    sourceUriString = targetUri.toString(),
                    clipTitle = "Viral Clip #${idx + 1}",
                    totalDurationMs = durationMs.coerceAtLeast(1000L),
                    // Keep the complete source range available in the editor. The
                    // AI-recommended trim is separate from the hook marker.
                    windowMinMs = 0L,
                    windowMaxMs = durationMs.coerceAtLeast(1000L),
                    startMs = prop.startMs,
                    endMs = prop.endMs,
                    hookMarkerMs = prop.hookStartMs?.coerceIn(0L, durationMs.coerceAtLeast(1L)),
                    isVertical916 = job.isVertical916,
                    resolution = resolution,
                    hookBannerEnabled = job.hookEnabled,
                    hookText = prop.hookHeadline,
                    captionsEnabled = job.captionsEnabled,
                    captionLanguage = captionLang,
                    activeWordColorHex = job.activeWordColorHex
                ),
                viralScore = scored.totalScore,
                summary = prop.summary,
                whyViral = "${prop.whyViral} (${scored.reasonBreakdown})",
                hashtags = "#Shorts #Viral #Trending #Reels"
            )
        }

        val llmCount = refinedClips.count { it.llmScore != null }
        stageLogs += StageStatusLog(
            "3. AI Viral Brain",
            step3Res.isSuccess && llmCount > 0,
            if (llmCount > 0) "Reranked $llmCount AI + ${candidates.size - llmCount} audio-peak clip(s)" else "Fallback audio-peak selection (${step3Res.exceptionOrNull()?.message ?: "no LLM picks"})"
        )

        // STAGE 4: Render each clip with interval-intersected relative cues
        jobStore.updateStatus(JobStatus.RUNNING, 4)
        val outItems = mutableListOf<RenderedClipItem>()
        var renderSuccessCount = 0
        var lastRenderErr = ""
        candidates.forEachIndexed { idx, cand ->
            if (cancelRequested) throw CancellationException()
            val ratioText = if (job.isVertical916) "9:16" else "16:9"
            updateStatus(4, "Clip ${idx + 1} of ${candidates.size}: Rendering $ratioText (${resolution.label})...")
            val relCues = CueClipper.clipCuesToWindow(allCues, cand.editorState.startMs, cand.editorState.endMs)
            val renderRes = runCatching {
                clipper.renderClipToCacheSuspend(targetUri, cand.editorState, relCues, idx + 1).absolutePath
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
            "4. Editing & Put Captions",
            renderSuccessCount > 0,
            if (renderSuccessCount > 0) "Rendered $renderSuccessCount/${candidates.size} MP4 clips (${resolution.label})" else "Render failed: $lastRenderErr"
        )

        historyRepo.saveRun(sourceLabel, stageLogs, outItems, allCues)
        jobStore.updateStatus(JobStatus.COMPLETED, 4)
        _state.value = PipelineUiState(
            isRunning = false,
            stage = 4,
            message = "Done!",
            completedClips = outItems,
            completedCues = allCues,
            finished = true
        )
    }

    private fun buildBestTranscriber(dir: File): SherpaTranscriber {
        val useSmall = File(dir, "small-encoder.int8.onnx").exists() &&
            File(dir, "small-decoder.int8.onnx").exists() &&
            File(dir, "small-tokens.txt").exists()
        val useBase = File(dir, "base-encoder.int8.onnx").exists() &&
            File(dir, "base-decoder.int8.onnx").exists() &&
            File(dir, "base-tokens.txt").exists()
        return when {
            useSmall -> SherpaTranscriber(
                File(dir, "silero_vad.onnx").absolutePath,
                File(dir, "small-encoder.int8.onnx").absolutePath,
                File(dir, "small-decoder.int8.onnx").absolutePath,
                File(dir, "small-tokens.txt").absolutePath
            )
            useBase -> SherpaTranscriber(
                File(dir, "silero_vad.onnx").absolutePath,
                File(dir, "base-encoder.int8.onnx").absolutePath,
                File(dir, "base-decoder.int8.onnx").absolutePath,
                File(dir, "base-tokens.txt").absolutePath
            )
            else -> SherpaTranscriber(
                File(dir, "silero_vad.onnx").absolutePath,
                File(dir, "tiny-encoder.int8.onnx").absolutePath,
                File(dir, "tiny-decoder.int8.onnx").absolutePath,
                File(dir, "tiny-tokens.txt").absolutePath
            )
        }
    }

    private fun updateStatus(stage: Int, msg: String) {
        _state.value = _state.value.copy(isRunning = true, stage = stage, message = msg, finished = false, error = null)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIF_ID, buildNotification(msg))
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "DigiClips AI Pipeline", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun buildNotification(text: String): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DigiClips Pro")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()

    private fun releaseWakeLock() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
    }

    override fun onDestroy() {
        cancelRequested = true
        activeJob?.cancel()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
