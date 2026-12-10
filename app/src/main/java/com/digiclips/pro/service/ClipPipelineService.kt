package com.digiclips.pro.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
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
import com.digiclips.pro.video.SelectiveWindowMuxer
import android.media.MediaMetadataRetriever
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
                } else if (persisted.status == JobStatus.COMPLETED || persisted.status == JobStatus.CANCELLED) {
                    _state.value = PipelineUiState(isRunning = false, stage = persisted.lastStage, message = "Previous job ${persisted.status.name.lowercase()}.", finished = true)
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
        val activeBrandPreset = BrandKitRepository(applicationContext).getActivePreset()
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
        var foundationMomentContext = ""
        var foundationEngineStatus = "not-run"
        var youtubeSourceReused = false
        val youtubeCaptionEvents = mutableListOf<TimedCaptionEvent>()
        var liveSourceCaptured = false

        // STAGE 1: Source router. Live URLs must NEVER enter the VOD full-download path.
        jobStore.updateStatus(JobStatus.RUNNING, 1)
        updateStatus(1, "Identifying source: local video, YouTube VOD or live stream...")
        if (job.youtubeUrl.isNotBlank()) {
            val liveResult = withContext(Dispatchers.IO) {
                runCatching {
                    val adapter = Python.getInstance().getModule("foundation_adapter")
                    val check = JSONObject(adapter.callAttr("check_live_stream", job.youtubeUrl).toString())
                    if (check.optString("status") == "success" && check.optBoolean("is_live")) {
                        val requested = listOf(10, 20, 30).minByOrNull { kotlin.math.abs(it - job.clipDurationSec) } ?: 20
                        val captured = JSONObject(adapter.callAttr(
                            "capture_live_on_hype", job.youtubeUrl, cacheDir.absolutePath,
                            requested, 180, 4
                        ).toString())
                        if (captured.optString("status") != "success") {
                            throw IllegalStateException(captured.optString("message", "Live capture did not complete."))
                        }
                        val path = captured.optString("raw_snippet_path", "")
                        if (path.isBlank() || !File(path).exists() || File(path).length() < 30_000L) {
                            throw IllegalStateException("Live HLS capture returned no usable media file.")
                        }
                        Triple(captured, path, requested)
                    } else null
                }
            }
            liveResult.onSuccess { result ->
                if (result != null) {
                    val (capture, path, capturedDuration) = result
                    activeUri = Uri.fromFile(File(path))
                    durationMs = capturedDuration * 1000L
                    sourceLabel = capture.optString("title", "Live stream capture")
                    liveSourceCaptured = true
                    foundationEngineStatus = "live-chat-spike+hls-capture"
                    foundationMomentContext = "Live chat hype=${capture.optInt("hype_level", 0)}; comments=${capture.optInt("comments_in_window", 0)}; trigger=${capture.optString("trigger", "live_chat_hype_spike")}" 
                }
            }.onFailure { err ->
                stageLogs += StageStatusLog("1. Source routing", false, "Live source failed: ${err.message}")
                jobStore.updateStatus(JobStatus.FAILED, 1)
                _state.value = PipelineUiState(isRunning = false, error = err.message ?: "Live stream capture failed.", finished = true)
                return
            }
        }

        // STAGE 1: YouTube VOD import. Live capture has already produced a bounded TS source.
        if (job.youtubeUrl.isNotBlank() && !liveSourceCaptured) {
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
                foundationEngineStatus = obj.optString("foundation_status", "not-reported")
                youtubeSourceReused = obj.optBoolean("source_reused", false)
                val recoveredClips = obj.optJSONArray("foundation_clips")
                val recoveredLines = mutableListOf<String>()
                if (recoveredClips != null) {
                    for (i in 0 until recoveredClips.length()) {
                        val moment = recoveredClips.optJSONObject(i) ?: continue
                        val st = (moment.optDouble("start_sec", -1.0) * 1000.0).toLong()
                        val en = (moment.optDouble("end_sec", -1.0) * 1000.0).toLong()
                        if (st < 0L || en <= st || (durationMs > 0L && st >= durationMs)) continue
                        val score = moment.optInt("viral_score", 0).coerceIn(0, 100)
                        val hasTranscript = moment.optString("transcript_text", "").isNotBlank()
                        val confidence = if (hasTranscript) 0.82f else 0.55f
                        discoverySignals += HighlightSignal(
                            startMs = st.coerceAtLeast(0L),
                            endMs = en.coerceAtMost(durationMs.takeIf { it > 0L } ?: en),
                            kind = "foundation_moment",
                            strength = (score / 100f).coerceIn(0f, 1f),
                            confidence = confidence
                        )
                        val hook = moment.optString("hook_title", "").take(100)
                        val summary = moment.optString("summary", "").take(220)
                        val why = moment.optString("why_viral", "").take(220)
                        recoveredLines += "${st / 1000}s-${en / 1000}s score=$score hook=$hook summary=$summary why=$why"
                    }
                }
                foundationMomentContext = recoveredLines.joinToString("\n").take(1800)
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

        // STAGE 1 & 2 COMBINED STREAMING: Decode complete audio in 60s chunks -> RMS bins + Silero VAD + Whisper
        jobStore.updateStatus(JobStatus.RUNNING, 2)
        updateStatus(2, "Streaming audio -> Silero VAD + Whisper (${captionLang.label})...")
        var energySummary = com.digiclips.pro.audio.AudioEnergySummary(1, FloatArray(0), 0)
        var allCues: List<WordCue> = emptyList()
        var vadIntervals: List<VadSpeechInterval> = emptyList()
        var exactTimestamps = false
        var whisperDecodeCount = 0
        var vadProcessingMs = 0L
        var whisperDecodeMs = 0L

        val transcriberChoice = buildBestTranscriber(dir, durationMs)
        val transcriber = transcriberChoice.first
        val asrModelName = transcriberChoice.second
        val langCode = if (captionLang == CaptionLanguage.TAMIL) "ta" else "en"

        val audioStageStartedAt = SystemClock.elapsedRealtime()
        val sourceFileForCache = targetUri.path?.let(::File)
        val cacheKey = AudioAnalysisCache.fingerprint(
            sourceUri = targetUri.toString(),
            sourceFile = sourceFileForCache,
            durationMs = durationMs,
            language = langCode,
            modelProfile = "sherpa-whisper-v2:$asrModelName:" + (dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }
                ?.joinToString(",") { "${it.name}:${it.length()}:${it.lastModified()}" } ?: "no-model-files"),
            sourceRevision = getSourceRevision(targetUri)
        )
        val audioCache = AudioAnalysisCache(File(filesDir, "analysis_cache/audio"))
        val cachedAudio = audioCache.load(cacheKey)
        val streamRes: Result<Unit> = if (cachedAudio != null) {
            energySummary = cachedAudio.energy
            allCues = cachedAudio.cues
            vadIntervals = cachedAudio.vadIntervals
            exactTimestamps = cachedAudio.exactTimestamps
            whisperDecodeCount = cachedAudio.whisperDecodeCount
            vadProcessingMs = cachedAudio.vadProcessingMs
            whisperDecodeMs = cachedAudio.whisperDecodeMs
            Result.success(Unit)
        } else withContext(Dispatchers.IO) {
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
                        whisperDecodeCount = out.whisperDecodeCount
                        vadProcessingMs = out.vadProcessingMs
                        whisperDecodeMs = out.whisperDecodeMs
                    }
                } finally {
                    session?.close()
                }
            }
        }
        if (cachedAudio == null && streamRes.isSuccess && energySummary.totalDecodedSec > 0) {
            audioCache.save(
                cacheKey,
                CachedAudioAnalysis(energySummary, allCues, vadIntervals, exactTimestamps, whisperDecodeCount, vadProcessingMs, whisperDecodeMs)
            )
            audioCache.prune()
        }

        // HLS live captures can be shorter than the requested window at stream edges.
        // Trust the decoded media duration so candidate bounds and Media3 export cannot overrun.
        if (liveSourceCaptured && energySummary.totalDecodedSec > 0) {
            durationMs = energySummary.totalDecodedSec * 1000L
        }

        var usedYouTubeCaptionFallback = false
        if (allCues.isEmpty() && youtubeCaptionEvents.isNotEmpty()) {
            val captionResult = YouTubeCaptionCueAdapter.toWordCues(youtubeCaptionEvents)
            allCues = captionResult.cues
            if (vadIntervals.isEmpty()) vadIntervals = captionResult.speechIntervals
            usedYouTubeCaptionFallback = allCues.isNotEmpty()
        }

        // Recovered APK content scorer runs on Pro's own word timestamps for BOTH local
        // files and YouTube VOD. This is not another ASR pass: it reuses allCues directly.
        if (allCues.isNotEmpty() && durationMs > 0L) {
            runCatching {
                val cueArray = JSONArray()
                allCues.forEach { cue ->
                    cueArray.put(JSONObject().apply {
                        put("start_sec", cue.startUs / 1_000_000.0)
                        put("end_sec", cue.endUs / 1_000_000.0)
                        put("word", cue.word)
                    })
                }
                val recovered = JSONObject(Python.getInstance().getModule("foundation_adapter")
                    .callAttr("analyze_transcript_cues", cueArray.toString(), durationMs / 1000.0,
                        job.numClips, job.clipDurationSec, "[]").toString())
                val clips = recovered.optJSONArray("clips")
                var accepted = 0
                if (recovered.optString("status") == "success" && clips != null) {
                    for (i in 0 until clips.length()) {
                        val moment = clips.optJSONObject(i) ?: continue
                        val st = (moment.optDouble("start_sec", -1.0) * 1000.0).toLong()
                        val en = (moment.optDouble("end_sec", -1.0) * 1000.0).toLong()
                        if (st < 0L || en <= st || st >= durationMs) continue
                        val boundedEnd = en.coerceAtMost(durationMs)
                        if (boundedEnd <= st) continue
                        val score = moment.optInt("viral_score", 0).coerceIn(0, 100)
                        discoverySignals += HighlightSignal(st, boundedEnd, "recovered_content", (score / 100f), 0.82f)
                        foundationMomentContext += "\nASR-scored ${st / 1000}s-${boundedEnd / 1000}s score=$score hook=${moment.optString("hook_title", "").take(90)} why=${moment.optString("why_viral", "").take(160)}"
                        accepted++
                    }
                }
                foundationEngineStatus = if (accepted > 0) "recovered-content-scorer:$accepted" else "recovered-content-scorer:no-candidates"
                stageLogs += StageStatusLog("Recovered APK moment scorer", accepted > 0,
                    "Words=${allCues.size}; grouped cues=${recovered.optInt("grouped_cues", 0)}; moments=$accepted")
            }.onFailure { err ->
                foundationEngineStatus = "recovered-content-scorer-error"
                stageLogs += StageStatusLog("Recovered APK moment scorer", false, err.message ?: "Scoring failed")
            }
        }

        // Visual & Face signal scan (scene-motion deltas + ML Kit face/smile presence)
        updateStatus(2, "Scanning visual scene motion & face reactions...")
        val visualResult = VisualSignalExtractor.analyze(applicationContext, targetUri, durationMs)
        discoverySignals += visualResult.signals

        val audioStageElapsedMs = SystemClock.elapsedRealtime() - audioStageStartedAt
        if (streamRes.isSuccess && energySummary.totalDecodedSec > 0) {
            val cacheNote = if (cachedAudio != null) "; reused cached audio analysis" else "; cached for reuse"
            val sourceNote = if (youtubeSourceReused) "; reused metadata-validated YouTube source" else ""
            stageLogs += StageStatusLog("1. Import & Audio+Visual Scan", true, "Audio=${energySummary.totalDecodedSec}s + ${visualResult.sampledFrameCount} visual frames / ${visualResult.faceSamples.size} face hits (${audioStageElapsedMs}ms)$sourceNote$cacheNote")
            val timingNote = if (exactTimestamps) "exact token timestamps" else "estimated VAD/subtitle-segment timing"
            stageLogs += StageStatusLog("2. Transcribe Audio", allCues.isNotEmpty(), "ASR=$asrModelName; Words=${allCues.size}; VAD segments=${vadIntervals.size}; Whisper decodes=$whisperDecodeCount; VAD=${vadProcessingMs}ms; Whisper decode=${whisperDecodeMs}ms${if (cachedAudio != null) " (cache hit)" else ""} ($timingNote)")
        } else {
            stageLogs += StageStatusLog("1. Import & Audio+Visual Scan", false, streamRes.exceptionOrNull()?.message ?: "Audio stream failed")
            val captionNote = if (usedYouTubeCaptionFallback) "Using ${allCues.size} estimated word cues from YouTube subtitles" else "Skipped: no local transcript or usable YouTube subtitles"
            stageLogs += StageStatusLog("2. Transcribe Audio", allCues.isNotEmpty(), captionNote)
        }

        val emotionMassTerms = setOf(
            "haha", "hahaha", "lol", "bro", "dei", "machan", "mass", "super",
            "vera", "semma", "thala", "goosebumps", "wow", "omg", "cry",
            "emotional", "love", "amma", "appa", "twist", "shock", "crazy"
        )
        allCues.asSequence()
            .filter { cue ->
                val w = cue.word.trim().lowercase().trimEnd('.', ',', '!', '?')
                cue.word.trim().endsWith("!") || cue.word.trim().endsWith("?") || w in emotionMassTerms
            }
            .take(80)
            .forEach { cue ->
                val at = cue.startUs / 1000L
                discoverySignals += HighlightSignal(
                    startMs = (at - 3_000L).coerceAtLeast(0L),
                    endMs = (at + 4_000L).coerceAtMost(durationMs),
                    kind = "dialogue",
                    strength = 0.75f,
                    confidence = if (cue.isEstimatedTiming) 0.45f else 0.70f
                )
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
            if (foundationMomentContext.isNotBlank()) append("\nRecovered DigiClips moment analysis (supporting signal, not ground truth):\n$foundationMomentContext")
            if (discoverySignals.none { it.kind == "replay" }) append("\nReplay heatmap unavailable; do not infer audience replay behaviour.")
        }.take(2600)

        // STAGE 3: Multi-signal candidate discovery -> one compact LLM rank pass over top 3 candidates.
        jobStore.updateStatus(JobStatus.RUNNING, 3)
        val activeId = storage.getActiveModelId()
        val llmModel = ModelCatalog.models.firstOrNull { it.id == activeId }
        updateStatus(3, "AI Brain (${llmModel?.name?.substringBefore(" (") ?: "Signal"}) ranking top candidates...")
        val aiStageStartedAt = SystemClock.elapsedRealtime()
        val cheapWindows = discoveredWindows.sortedByDescending { it.score }
        val rankedWindows = cheapWindows.take(3)
        val candidateIds = rankedWindows.mapIndexed { index, candidate -> "C${index + 1}" to candidate }.toMap()
        val candidateTranscripts = buildString {
            candidateIds.forEach { (id, candidate) ->
                append("\n$id | SOURCE ${candidate.startMs / 1000.0}s-${candidate.endMs / 1000.0}s | PRE-SCORE ${candidate.score}/100\n")
                append("Evidence: ${candidate.evidence.joinToString(", ")}\n")
                val cues = CueClipper.clipCuesToWindow(allCues, candidate.startMs, candidate.endMs)
                if (cues.isEmpty()) append("[No transcript available for this candidate]\n")
                else cues.forEach { cue ->
                    append("[${cue.startUs / 1_000_000.0}s] ${cue.word} ")
                }
                append("\n")
            }
        }
        val candidateKeyframes = if (llmModel?.isMultimodal == true && candidateIds.isNotEmpty()) {
            VisualSignalExtractor.extractCandidateKeyframes(
                context = applicationContext,
                sourceUri = targetUri,
                windows = candidateIds.mapValues { it.value.startMs to it.value.endMs },
                cacheDir = cacheDir
            )
        } else emptyMap()

        val rawProposals = mutableListOf<RawClipProposal>()
        var aiFailureReason = ""
        val step3Res = withContext(Dispatchers.IO) {
            runCatching {
                if (llmModel != null && candidateIds.isNotEmpty() && allCues.isNotEmpty()) {
                    brain.init(
                        modelPath = File(dir, llmModel.files.first().fileName).absolutePath,
                        supportsVision = llmModel.isMultimodal
                    )
                    try {
                        val rankingReply = brain.rankCandidateWindows(
                            candidateContext = candidateTranscripts,
                            languageHint = captionLang.label,
                            discoveryEvidence = discoveryEvidence,
                            candidateKeyframes = candidateKeyframes
                        )
                        var parsedItems = AiResponseParser.parseRankingAndStoryboard(rankingReply)
                        // Single-candidate fallback for smaller models (e.g. Qwen 3 0.6B) if batch JSON failed
                        if (parsedItems.isEmpty()) {
                            val fallbackItems = mutableListOf<ParsedAiCandidate>()
                            for ((id, window) in candidateIds.entries.take(job.numClips.coerceAtMost(2))) {
                                val singleTranscript = CueClipper.clipCuesToWindow(allCues, window.startMs, window.endMs)
                                    .joinToString(" ") { "[${it.startUs / 1_000_000.0}s] ${it.word}" }
                                val singleReply = runCatching {
                                    brain.analyzeSingleCandidateStoryboard(
                                        candidateId = id,
                                        candidateContext = singleTranscript,
                                        languageHint = captionLang.label,
                                        imagePath = candidateKeyframes[id]
                                    )
                                }.getOrDefault("")
                                fallbackItems += AiResponseParser.parseRankingAndStoryboard(singleReply)
                            }
                            parsedItems = fallbackItems
                        }
                        if (parsedItems.isNotEmpty()) {
                            val parsed = parsedItems.mapNotNull { item ->
                                val window = candidateIds[item.candidateId] ?: return@mapNotNull null
                                val hookMs = item.hookStartSec?.let { (it * 1000.0).toLong() }
                                    ?.takeIf { it in window.startMs..window.endMs }
                                val sb = ClipStoryboard(
                                    hookLine = item.hookLine,
                                    hookContent = item.hookContent,
                                    mainContent = item.mainContent,
                                    ctaOrPayoff = item.payoff
                                )
                                val summaryText = item.summary.ifBlank {
                                    listOf(item.hookContent, item.mainContent).filter { it.isNotBlank() }.joinToString(" -> ")
                                        .ifBlank { "Selected candidate window." }
                                }
                                RawClipProposal(
                                    startMs = window.startMs,
                                    endMs = window.endMs,
                                    hookHeadline = item.hookLine,
                                    llmScore = (item.score ?: window.score).coerceIn(0, 100),
                                    summary = summaryText,
                                    whyViral = item.reason.ifBlank { "Ranked from story, hook, visual and payoff evidence." },
                                    hookStartMs = hookMs,
                                    storyboard = sb
                                )
                            }
                            rawProposals += parsed
                            for (window in discoveredWindows.sortedByDescending { it.score }) {
                                if (rawProposals.size >= job.numClips) break
                                if (rawProposals.none { it.startMs == window.startMs }) {
                                    val tx = CueClipper.clipCuesToWindow(allCues, window.startMs, window.endMs).joinToString(" ") { it.word }
                                    val sb = AiResponseParser.buildDeterministicStoryboard(tx, window.evidence.joinToString(", "))
                                    rawProposals += RawClipProposal(
                                        startMs = window.startMs,
                                        endMs = window.endMs,
                                        hookHeadline = sb.hookLine,
                                        llmScore = null,
                                        summary = sb.mainContent.ifBlank { "Signal-ranked candidate window." },
                                        whyViral = "Multi-signal fallback: ${window.evidence.joinToString(", ")}",
                                        storyboard = sb
                                    )
                                }
                            }
                        }
                        val rankedProposals = rawProposals.filter { it.llmScore != null }.sortedByDescending { it.llmScore ?: 0 }.take(job.numClips)
                        if (rankedProposals.isNotEmpty() && job.customHookText.isBlank()) {
                            val hookContext = buildString {
                                rankedProposals.forEachIndexed { index, proposal ->
                                    val id = candidateIds.entries.firstOrNull { it.value.startMs == proposal.startMs }?.key ?: "C${index + 1}"
                                    append("\n$id | ${proposal.startMs / 1000.0}s-${proposal.endMs / 1000.0}s\n")
                                    CueClipper.clipCuesToWindow(allCues, proposal.startMs, proposal.endMs)
                                        .forEach { append(it.word).append(' ') }
                                    append("\n")
                                }
                            }
                            val hookReply = brain.generateHookOptions(hookContext, captionLang.label)
                            val hookMap = AiResponseParser.parseHookOptions(hookReply)
                            for (index in rawProposals.indices) {
                                val proposal = rawProposals[index]
                                val id = candidateIds.entries.firstOrNull { it.value.startMs == proposal.startMs }?.key ?: continue
                                val transcript = CueClipper.clipCuesToWindow(allCues, proposal.startMs, proposal.endMs).joinToString(" ") { it.word }
                                val selectedHook = HookOptionSelector.select(hookMap[id].orEmpty() + listOfNotNull(proposal.hookHeadline.takeIf { it.isNotBlank() }), transcript)
                                    ?: HookOptionSelector.fallbackFromTranscript(transcript)
                                if (selectedHook.isNotBlank()) {
                                    rawProposals[index] = proposal.copy(
                                        hookHeadline = selectedHook,
                                        storyboard = proposal.storyboard.copy(hookLine = selectedHook)
                                    )
                                }
                            }
                        }
                    } finally {
                        brain.closeSafely()
                    }
                } else {
                    aiFailureReason = if (llmModel == null) "No on-device reasoning model selected" else "No transcript/candidate text available"
                }
            }
        }
        step3Res.exceptionOrNull()?.let { aiFailureReason = it.message ?: "AI ranking failed" }
        candidateKeyframes.values.forEach { runCatching { File(it).delete() } }

        if (rawProposals.isEmpty()) {
            cheapWindows.forEach { window ->
                if (rawProposals.size >= job.numClips) return@forEach
                val tx = CueClipper.clipCuesToWindow(allCues, window.startMs, window.endMs).joinToString(" ") { it.word }
                val sb = AiResponseParser.buildDeterministicStoryboard(tx, window.evidence.joinToString(", "))
                rawProposals += RawClipProposal(
                    startMs = window.startMs,
                    endMs = window.endMs,
                    hookHeadline = if (job.customHookText.isNotBlank()) job.customHookText else sb.hookLine,
                    llmScore = null,
                    summary = sb.mainContent.ifBlank { "Candidate window ${window.startMs / 1000}s-${window.endMs / 1000}s." },
                    whyViral = "Multi-signal ranking only: ${window.evidence.joinToString(", ").ifBlank { "no independent signal" }}",
                    storyboard = sb
                )
            }
        }

        for (index in rawProposals.indices) {
            val proposal = rawProposals[index]
            val transcript = CueClipper.clipCuesToWindow(allCues, proposal.startMs, proposal.endMs).joinToString(" ") { it.word }
            val grounded = HookOptionSelector.select(listOf(proposal.hookHeadline), transcript)
            val fallback = grounded ?: HookOptionSelector.fallbackFromTranscript(transcript)
            if (fallback.isNotBlank()) {
                val updatedSb = if (proposal.storyboard.hookContent.isBlank() && proposal.storyboard.mainContent.isBlank()) {
                    AiResponseParser.buildDeterministicStoryboard(transcript).copy(hookLine = fallback)
                } else {
                    proposal.storyboard.copy(hookLine = fallback)
                }
                rawProposals[index] = proposal.copy(hookHeadline = fallback, storyboard = updatedSb)
            }
        }

        val refinedClips = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = rawProposals,
            vadIntervals = vadIntervals,
            videoDurationMs = durationMs,
            targetDurationMs = job.clipDurationSec * 1000L,
            maxClips = job.numClips,
            cues = allCues
        )
        // YouTube VOD: download only the final selected HLS/DASH windows for rendering.
        // The full source remains the analysis source in this release so ASR/visual scoring
        // and original timestamps stay reliable; window files are used for final Media3 exports.
        data class SelectedWindowSource(val uri: Uri, val offsetMs: Long, val durationMs: Long)
        val selectedWindowSources = mutableMapOf<Long, SelectedWindowSource>()
        val candidateOriginalWindows = mutableMapOf<Int, Pair<Long, Long>>()
        if (job.youtubeUrl.isNotBlank() && !liveSourceCaptured && refinedClips.isNotEmpty()) {
            updateStatus(3, "Downloading only selected YouTube clip windows...")
            val selectiveResult = withContext(Dispatchers.IO) {
                runCatching {
                    val moments = JSONArray()
                    refinedClips.forEach { proposal ->
                        moments.put(JSONObject().apply {
                            put("start_sec", proposal.startMs / 1000.0)
                            put("end_sec", proposal.endMs / 1000.0)
                            put("viral_score", proposal.llmScore ?: 0)
                            put("transcript_text", CueClipper.clipCuesToWindow(allCues, proposal.startMs, proposal.endMs).joinToString(" ") { it.word })
                        })
                    }
                    val raw = Python.getInstance().getModule("foundation_adapter").callAttr(
                        "download_selected_windows", job.youtubeUrl, cacheDir.absolutePath,
                        moments.toString(), job.clipDurationSec, resolution.height, "original"
                    ).toString()
                    JSONObject(raw)
                }
            }
            selectiveResult.onSuccess { result ->
                val windows = result.optJSONArray("clips")
                var muxedCount = 0
                if (result.optString("status") == "success" && result.optBoolean("windowed_mode") && windows != null) {
                    for (i in 0 until minOf(windows.length(), refinedClips.size)) {
                        val item = windows.optJSONObject(i) ?: continue
                        val videoPath = item.optString("window_video_path", "")
                        val audioPath = item.optString("window_audio_path", "")
                        if (videoPath.isBlank() || !File(videoPath).exists()) continue
                        val output = File(cacheDir, "selected_vod_window_${System.currentTimeMillis()}_${i + 1}.mp4")
                        val muxed = runCatching {
                            SelectiveWindowMuxer.mux(
                                File(videoPath), audioPath.takeIf { it.isNotBlank() }?.let { File(it) }, output,
                                item.optLong("video_trim_start_ms", 0L), item.optLong("audio_trim_start_ms", 0L)
                            )
                        }.getOrNull() ?: continue
                        val retriever = MediaMetadataRetriever()
                        val mediaDuration = try {
                            retriever.setDataSource(muxed.file.absolutePath)
                            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                        } finally { retriever.release() }
                        if (mediaDuration < 1_000L) continue
                        val offsetMs = ((item.optDouble("offset_in_snippet", 0.0) * 1000.0).toLong() + muxed.videoStartOffsetMs).coerceAtLeast(0L)
                        val proposal = refinedClips[i]
                        if (offsetMs + (proposal.endMs - proposal.startMs) > mediaDuration + 500L) continue
                        selectedWindowSources[proposal.startMs] = SelectedWindowSource(Uri.fromFile(muxed.file), offsetMs, mediaDuration)
                        muxedCount++
                    }
                }
                stageLogs += StageStatusLog(
                    "YouTube selective VOD download", muxedCount > 0,
                    if (muxedCount > 0) "Downloaded and muxed $muxedCount/${refinedClips.size} selected HLS/DASH windows for export; full source was still used for analysis in this release."
                    else "Selective HLS/DASH windows unavailable; retaining validated full-source rendering fallback (${result.optString("message", result.optString("status", "no window files"))})."
                )
            }.onFailure { err ->
                stageLogs += StageStatusLog("YouTube selective VOD download", false,
                    "Window download failed; retaining full-source rendering fallback: ${err.message}")
            }
        }

        val aiStageElapsedMs = SystemClock.elapsedRealtime() - aiStageStartedAt
        val llmCount = refinedClips.count { it.llmScore != null }
        stageLogs += StageStatusLog(
            "3. AI Viral Brain",
            llmCount > 0 || refinedClips.isNotEmpty(),
            "Brain=${llmModel?.name?.substringBefore(" (") ?: "Signals"}; recovered-engine=$foundationEngineStatus; windows=${rankedWindows.size}; LLM-ranked=$llmCount; selected=${refinedClips.joinToString { "${(it.endMs - it.startMs) / 1000}s" }}; elapsed=${aiStageElapsedMs}ms${if (aiFailureReason.isNotBlank()) "; $aiFailureReason" else ""}"
        )

        val candidates = refinedClips.mapIndexed { idx, prop ->
            candidateOriginalWindows[idx + 1] = prop.startMs to prop.endMs
            val selectedSource = selectedWindowSources[prop.startMs]
            val renderSourceUri = selectedSource?.uri ?: targetUri
            val renderStartMs = selectedSource?.offsetMs ?: prop.startMs
            val renderEndMs = if (selectedSource != null) {
                (renderStartMs + (prop.endMs - prop.startMs)).coerceAtMost(selectedSource.durationMs)
            } else prop.endMs
            val renderDurationMs = selectedSource?.durationMs ?: durationMs
            val scored = ViralScorer.scoreClipFromBins(
                energySummary.binRmsValues, energySummary.binDurationSec, allCues, prop.startMs, prop.endMs, prop.llmScore
            )
            val keyframes = MotionKeyframePlanner.build(
                cues = allCues,
                rmsBins = energySummary.binRmsValues,
                binDurationSec = energySummary.binDurationSec,
                clipStartMs = prop.startMs,
                clipEndMs = prop.endMs
            )
            val faceCenter = VisualSignalExtractor.estimateFaceCenterX(visualResult.faceSamples, prop.startMs, prop.endMs) ?: 0.5f
            val clipTx = CueClipper.clipCuesToWindow(allCues, prop.startMs, prop.endMs).joinToString(" ") { it.word }
            val matchedVariety = prop.hookVariety ?: HookOptionSelector.detectBestVariety(clipTx, prop.whyViral, prop.summary)
            val baseState = ClipEditorState(
                sourceUriString = renderSourceUri.toString(),
                clipTitle = "Viral Clip #${idx + 1}",
                totalDurationMs = renderDurationMs.coerceAtLeast(1000L),
                windowMinMs = if (selectedSource != null) 0L else prop.startMs,
                windowMaxMs = if (selectedSource != null) renderDurationMs else prop.endMs,
                startMs = renderStartMs,
                endMs = renderEndMs,
                hookMarkerMs = prop.hookStartMs?.let { hook ->
                    if (selectedSource != null) (renderStartMs + (hook - prop.startMs)).coerceIn(renderStartMs, renderEndMs)
                    else hook.coerceIn(prop.startMs, prop.endMs)
                },
                motionKeyframes = keyframes,
                faceTrackCenterX = faceCenter,
                isVertical916 = job.isVertical916,
                resolution = resolution,
                hookBannerEnabled = job.hookEnabled,
                hookVariety = matchedVariety,
                hookTextColorHex = matchedVariety.defaultTextColorHex,
                hookBgColorHex = matchedVariety.defaultBgColorHex,
                showHookBackground = matchedVariety.defaultShowBg,
                hookText = job.customHookText.ifBlank { prop.hookHeadline.ifBlank { "WAIT FOR IT" } },
                captionsEnabled = job.captionsEnabled,
                captionLanguage = captionLang,
                activeWordColorHex = job.activeWordColorHex
            )
            GeneratedClipCandidate(
                index = idx + 1,
                editorState = activeBrandPreset.applyTo(baseState),
                viralScore = scored.totalScore,
                summary = prop.summary,
                whyViral = "${prop.whyViral} (${scored.reasonBreakdown})",
                hashtags = "#Shorts #Viral #Trending #Reels",
                storyboard = prop.storyboard
            )
        }

        // STAGE 4: Render each clip with interval-intersected relative cues
        jobStore.updateStatus(JobStatus.RUNNING, 4)
        val renderStageStartedAt = SystemClock.elapsedRealtime()
        val outItems = mutableListOf<RenderedClipItem>()
        var renderSuccessCount = 0
        var lastRenderErr = ""
        candidates.forEachIndexed { idx, cand ->
            if (cancelRequested) throw CancellationException()
            val ratioText = if (job.isVertical916) "9:16" else "16:9"
            updateStatus(4, "Clip ${idx + 1} of ${candidates.size}: Rendering $ratioText (${resolution.label})...")
            val originalWindow = candidateOriginalWindows[cand.index]
            val relCues = if (originalWindow != null) {
                CueClipper.clipCuesToWindow(allCues, originalWindow.first, originalWindow.second)
            } else CueClipper.clipCuesToWindow(allCues, cand.editorState.startMs, cand.editorState.endMs)
            val renderUri = Uri.parse(cand.editorState.sourceUriString)
            val renderRes = runCatching {
                clipper.renderClipToCacheSuspend(renderUri, cand.editorState, relCues, idx + 1).absolutePath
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
            if (renderSuccessCount > 0) "Rendered $renderSuccessCount/${candidates.size} MP4 clips (${resolution.label}); requested=${job.clipDurationSec}s; elapsed=${SystemClock.elapsedRealtime() - renderStageStartedAt}ms" else "Render failed: $lastRenderErr"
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

    private fun buildBestTranscriber(dir: File, durationMs: Long): Pair<SherpaTranscriber, String> {
        fun exists(vararg names: String) = names.all { File(dir, it).isFile && File(dir, it).length() > 0L }
        val hasTiny = exists("tiny-encoder.int8.onnx", "tiny-decoder.int8.onnx", "tiny-tokens.txt")
        val hasBase = exists("base-encoder.int8.onnx", "base-decoder.int8.onnx", "base-tokens.txt")
        val hasSmall = exists("small-encoder.int8.onnx", "small-decoder.int8.onnx", "small-tokens.txt")
        val profile = AsrModelSelector.choose(hasTiny, hasBase, hasSmall, durationMs)
            ?: com.digiclips.pro.ai.WhisperProfile.TINY
        val prefix = when (profile) {
            com.digiclips.pro.ai.WhisperProfile.TINY -> "tiny"
            com.digiclips.pro.ai.WhisperProfile.BASE -> "base"
            com.digiclips.pro.ai.WhisperProfile.SMALL -> "small"
        }
        return SherpaTranscriber(
            File(dir, "silero_vad.onnx").absolutePath,
            File(dir, "$prefix-encoder.int8.onnx").absolutePath,
            File(dir, "$prefix-decoder.int8.onnx").absolutePath,
            File(dir, "$prefix-tokens.txt").absolutePath
        ) to "whisper_${prefix}_int8"
    }

    private fun getSourceRevision(uri: Uri): String = runCatching {
        contentResolver.query(
            uri,
            arrayOf(OpenableColumns.SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED),
            null, null, null
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use ""
            val sizeIndex = cursor.getColumnIndex(OpenableColumns.SIZE)
            val modifiedIndex = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
            val size = if (sizeIndex >= 0 && !cursor.isNull(sizeIndex)) cursor.getLong(sizeIndex) else -1L
            val modified = if (modifiedIndex >= 0 && !cursor.isNull(modifiedIndex)) cursor.getLong(modifiedIndex) else -1L
            "$size:$modified"
        }.orEmpty()
    }.getOrDefault("")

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
