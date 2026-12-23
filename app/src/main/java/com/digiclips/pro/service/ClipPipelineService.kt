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
        // YouTube VOD and Live now route through the recovered APK engines as their
        // primary execution path. The previous Pro candidate/Qwen pipeline is local-only.
        when (job.sourceModeName) {
            "YOUTUBE_VOD" -> { runRecoveredVodJob(job, jobStore); return }
            "LIVE_STREAM" -> { runRecoveredLiveJob(job, jobStore); return }
        }
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val historyRepo = HistoryRepository(applicationContext)
        val activeBrandPreset = BrandKitRepository(applicationContext).getActivePreset()
        val brain = QwenViralBrain(applicationContext)
        val stageLogs = mutableListOf<StageStatusLog>()
        val dir = storage.modelsDir

        val resolution = runCatching { ExportResolution.valueOf(job.resolutionName) }.getOrDefault(ExportResolution.FHD_1080)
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
        val recoveredLocalProposals = mutableListOf<RawClipProposal>()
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
        val asrPrefix = asrModelName.removePrefix("whisper_").removeSuffix("_int8")
        val asrModelFiles = listOf(
            "silero_vad.onnx",
            "$asrPrefix-encoder.int8.onnx",
            "$asrPrefix-decoder.int8.onnx",
            "$asrPrefix-tokens.txt"
        ).joinToString(",") { name ->
            val file = File(dir, name)
            "${file.name}:${file.length()}:${file.lastModified()}"
        }

        val audioStageStartedAt = SystemClock.elapsedRealtime()
        val sourceFileForCache = targetUri.path?.let(::File)
        val cacheKey = AudioAnalysisCache.fingerprint(
            sourceUri = targetUri.toString(),
            sourceFile = sourceFileForCache,
            durationMs = durationMs,
            language = langCode,
            // Only ASR/VAD assets affect transcript output. Installing YAMNet, TransNetV2
            // or Qwen must not invalidate an otherwise reusable audio-analysis cache.
            modelProfile = "sherpa-whisper-v2:$asrModelName:$asrModelFiles",
            sourceRevision = getSourceRevision(targetUri)
        )
        val audioCache = AudioAnalysisCache(File(filesDir, "analysis_cache/audio"))
        val cachedAudio = audioCache.load(cacheKey)
        updateStatus(2, if (cachedAudio != null) {
            "Reusing cached audio, VAD, transcript & YAMNet analysis..."
        } else {
            "Preparing on-device YAMNet laughter, applause & reaction detection..."
        })
        // YAMNet shares the first audio decode pass. Never decode the whole source a second
        // time just because the audio cache was hit; older cache entries simply omit YAMNet.
        val yamnetLoad = if (cachedAudio == null && durationMs >= 10_000L) {
            YamnetAudioEventDetector.load(applicationContext)
        } else {
            YamnetModelLoadResult(null, if (cachedAudio != null) {
                "YAMNet reused from cache when available; second full-source decode skipped."
            } else {
                "Skipped for sources shorter than 10 seconds."
            })
        }
        val yamnetDetector = yamnetLoad.detector
        var yamnetChunkCount = 0
        var yamnetSignals: List<HighlightSignal> = cachedAudio?.yamnetSignals.orEmpty()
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
                        if (yamnetDetector != null) {
                            yamnetChunkCount++
                            yamnetDetector.acceptChunk(chunkStartSample, pcmChunk)
                        }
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
        if (cachedAudio == null && yamnetDetector != null && yamnetChunkCount > 0) {
            yamnetSignals = yamnetDetector.finish()
        }
        val yamnetReady = yamnetSignals.isNotEmpty()
        discoverySignals += yamnetSignals
        val eventCounts = yamnetSignals.groupingBy { it.kind }.eachCount()
        stageLogs += StageStatusLog(
            "Audio event detection",
            yamnetReady,
            if (cachedAudio != null && yamnetReady) {
                "YAMNet events reused from audio cache: ${eventCounts["laughter"] ?: 0} laughter, ${eventCounts["applause"] ?: 0} applause, ${eventCounts["cheering"] ?: 0} cheering and ${eventCounts["vocal_reaction"] ?: 0} vocal-reaction windows."
            } else if (cachedAudio != null) {
                "Skipped YAMNet re-inference on cache hit to avoid a second full-source audio decode. ${yamnetLoad.message}"
            } else if (yamnetReady) {
                "YAMNet sparse 521-class scan complete: ${eventCounts["laughter"] ?: 0} laughter, ${eventCounts["applause"] ?: 0} applause, ${eventCounts["cheering"] ?: 0} cheering and ${eventCounts["vocal_reaction"] ?: 0} vocal-reaction windows. ${yamnetLoad.message}"
            } else if (yamnetDetector != null) "No audio samples reached YAMNet; no event signals were emitted."
            else yamnetLoad.message
        )
        yamnetDetector?.close()
        if (cachedAudio == null && streamRes.isSuccess && energySummary.totalDecodedSec > 0) {
            audioCache.save(
                cacheKey,
                CachedAudioAnalysis(energySummary, allCues, vadIntervals, exactTimestamps, whisperDecodeCount, vadProcessingMs, whisperDecodeMs, yamnetSignals)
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
                        val hook = moment.optString("hook_title", "").take(140)
                        val summary = moment.optString("summary", "").take(260)
                        val why = moment.optString("why_viral", moment.optString("reason", "APK transcript content scoring")).take(320)
                        val transcript = moment.optString("transcript_text", "")
                        discoverySignals += HighlightSignal(st, boundedEnd, "recovered_content", (score / 100f), 0.90f)
                        val storyboard = AiResponseParser.buildDeterministicStoryboard(transcript, why).copy(
                            hookLine = hook.ifBlank { AiResponseParser.buildDeterministicStoryboard(transcript, why).hookLine }
                        )
                        recoveredLocalProposals += RawClipProposal(
                            startMs = st,
                            endMs = boundedEnd,
                            hookHeadline = hook,
                            llmScore = score,
                            summary = summary.ifBlank { storyboard.mainContent },
                            whyViral = why,
                            storyboard = storyboard
                        )
                        foundationMomentContext += "\nASR-scored ${st / 1000}s-${boundedEnd / 1000}s score=$score hook=$hook why=${why.take(160)}"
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

        val audioProcessingElapsedMs = SystemClock.elapsedRealtime() - audioStageStartedAt

        // Visual scan: OpenCV optical flow + sparse ML Kit face tracking + scene boundaries
        updateStatus(2, "Scanning OpenCV optical flow, face tracking & scene boundaries...")
        val visualStageStartedAt = SystemClock.elapsedRealtime()
        val visualResult = VisualSignalExtractor.analyze(
            applicationContext, targetUri, durationMs,
            sceneEngineName = job.sceneDetectionEngineName,
            onSceneProgress = { done, total -> updateStatus(2, "Scene detection (${job.sceneDetectionEngineName}): $done / $total frames...") }
        )
        val visualProcessingElapsedMs = SystemClock.elapsedRealtime() - visualStageStartedAt
        discoverySignals += visualResult.signals

        val audioStageElapsedMs = audioProcessingElapsedMs + visualProcessingElapsedMs
        if (streamRes.isSuccess && energySummary.totalDecodedSec > 0) {
            val cacheNote = if (cachedAudio != null) "; reused cached audio analysis" else "; cached for reuse"
            val sourceNote = if (youtubeSourceReused) "; reused metadata-validated YouTube source" else ""
            stageLogs += StageStatusLog("1. Import & Audio+Visual Scan", true, "Audio=${energySummary.totalDecodedSec}s; audio/cache/model work=${audioProcessingElapsedMs}ms; visual scan=${visualProcessingElapsedMs}ms; total=${audioStageElapsedMs}ms; ${visualResult.sampledFrameCount} face frames / ${visualResult.sceneCutCount} scene cuts via ${visualResult.sceneEngineUsed}$sourceNote$cacheNote${if (visualResult.sceneEngineMessage.isNotBlank()) "; ${visualResult.sceneEngineMessage}" else ""}")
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
            if (foundationMomentContext.isNotBlank()) append("\nRecovered DigiClips transcript moments (primary local source when transcript scoring succeeds; signals are not ground truth):\n$foundationMomentContext")
            if (discoverySignals.none { it.kind == "replay" }) append("\nReplay heatmap unavailable; do not infer audience replay behaviour.")
        }.take(2600)

        // STAGE 3: Multi-signal candidate discovery -> one compact LLM rank pass over top 3 candidates.
        jobStore.updateStatus(JobStatus.RUNNING, 3)
        val activeId = storage.getActiveModelId()
        val llmModel = ModelCatalog.models.firstOrNull { it.id == activeId }
        updateStatus(3, if (job.youtubeUrl.isBlank() && recoveredLocalProposals.isNotEmpty()) {
            "APK content engine selecting local moments; checking audio/visual signals..."
        } else {
            "AI Brain (${llmModel?.name?.substringBefore(" (") ?: "Signal"}) ranking top candidates..."
        })
        val aiStageStartedAt = SystemClock.elapsedRealtime()
        val cheapWindows = discoveredWindows.sortedByDescending { it.score }
        val useRecoveredLocalPrimary = job.youtubeUrl.isBlank() && !liveSourceCaptured && recoveredLocalProposals.isNotEmpty()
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
        val candidateKeyframes = if (!useRecoveredLocalPrimary && llmModel?.isMultimodal == true && candidateIds.isNotEmpty()) {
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
                if (useRecoveredLocalPrimary) {
                    // Local clips now use the recovered APK content-moment windows as the primary
                    // selection source. Local audio/visual discovery only adjusts confidence; Qwen
                    // cannot silently replace these timestamps with the previous Pro top-3 windows.
                    val fused = recoveredLocalProposals.map { apkMoment ->
                        val overlap = discoveredWindows.maxByOrNull { window ->
                            val intersection = (minOf(apkMoment.endMs, window.endMs) - maxOf(apkMoment.startMs, window.startMs)).coerceAtLeast(0L)
                            val union = (maxOf(apkMoment.endMs, window.endMs) - minOf(apkMoment.startMs, window.startMs)).coerceAtLeast(1L)
                            intersection.toFloat() / union.toFloat()
                        }
                        val hasOverlap = overlap != null && run {
                            val intersection = (minOf(apkMoment.endMs, overlap.endMs) - maxOf(apkMoment.startMs, overlap.startMs)).coerceAtLeast(0L)
                            intersection.toFloat() / (apkMoment.endMs - apkMoment.startMs).coerceAtLeast(1L).toFloat() >= 0.35f
                        }
                        val blendedScore = if (hasOverlap) {
                            ((apkMoment.llmScore ?: 0) * 0.78f + overlap!!.score * 0.22f).toInt().coerceIn(0, 100)
                        } else (apkMoment.llmScore ?: 0)
                        val evidence = if (hasOverlap) overlap!!.evidence.joinToString(", ") else "transcript-only APK moment"
                        apkMoment.copy(
                            llmScore = blendedScore,
                            whyViral = (apkMoment.whyViral + "; local signal check: " + evidence).take(420)
                        )
                    }.sortedByDescending { it.llmScore ?: 0 }.take(job.numClips)
                    rawProposals += fused
                    // If the recovered transcript scorer returns fewer moments than requested,
                    // fill only the remaining slots with distinct multi-signal windows. These are
                    // explicit fallbacks and never displace the APK-scored moments.
                    for (window in cheapWindows) {
                        if (rawProposals.size >= job.numClips) break
                        val overlapsSelected = rawProposals.any { selected ->
                            kotlin.math.abs(selected.startMs - window.startMs) < job.clipDurationSec * 600L
                        }
                        if (overlapsSelected) continue
                        val text = CueClipper.clipCuesToWindow(allCues, window.startMs, window.endMs).joinToString(" ") { it.word }
                        val storyboard = AiResponseParser.buildDeterministicStoryboard(text, window.evidence.joinToString(", "))
                        rawProposals += RawClipProposal(
                            startMs = window.startMs,
                            endMs = window.endMs,
                            hookHeadline = storyboard.hookLine,
                            llmScore = window.score,
                            summary = storyboard.mainContent.ifBlank { "Multi-signal fallback candidate." },
                            whyViral = "Backup only; APK transcript scorer supplied fewer moments: ${window.evidence.joinToString(", ")}",
                            storyboard = storyboard
                        )
                    }
                    if (fused.isEmpty()) aiFailureReason = "Recovered APK local scorer returned no usable transcript moments; filled from local audio/visual signals"
                } else if (llmModel != null && candidateIds.isNotEmpty() && allCues.isNotEmpty()) {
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
        val llmCount = if (useRecoveredLocalPrimary) 0 else refinedClips.count { it.llmScore != null }
        stageLogs += StageStatusLog(
            "3. AI Viral Brain",
            refinedClips.isNotEmpty(),
            "Brain=${if (useRecoveredLocalPrimary) "APK transcript content engine + local signal fusion" else llmModel?.name?.substringBefore(" (") ?: "Signals"}; recovered-engine=$foundationEngineStatus; windows=${rankedWindows.size}; APK-local-primary=${if (useRecoveredLocalPrimary) recoveredLocalProposals.size else 0}; LLM-ranked=$llmCount; selected=${refinedClips.joinToString { "${(it.endMs - it.startMs) / 1000}s" }}; elapsed=${aiStageElapsedMs}ms${if (aiFailureReason.isNotBlank()) "; $aiFailureReason" else ""}"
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
                energySummary.binRmsValues, energySummary.binDurationSec, allCues, prop.startMs, prop.endMs,
                if (useRecoveredLocalPrimary) null else prop.llmScore
            )
            val keyframes = MotionKeyframePlanner.build(
                cues = allCues,
                rmsBins = energySummary.binRmsValues,
                binDurationSec = energySummary.binDurationSec,
                clipStartMs = prop.startMs,
                clipEndMs = prop.endMs,
                signals = visualResult.signals + yamnetSignals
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

    private data class RecoveredClipSource(
        val file: File,
        val startMs: Long,
        val endMs: Long,
        val title: String,
        val score: Int,
        val hook: String,
        val summary: String,
        val reason: String
    )

    private suspend fun runRecoveredVodJob(job: PersistedPipelineJob, jobStore: PipelineJobStore) {
        val stageLogs = mutableListOf<StageStatusLog>()
        try {
            jobStore.updateStatus(JobStatus.RUNNING, 1)
            updateStatus(1, "APK engine: metadata, subtitles, heatmap & chapters...")
            val workDir = File(cacheDir, "apk_vod_${job.jobId}").apply { mkdirs() }
            val adapter = Python.getInstance().getModule("foundation_adapter")
            // Stage 1 is metadata-only: no video bytes are downloaded here.
            val metadata = withContext(Dispatchers.IO) {
                JSONObject(adapter.callAttr("analyze_metadata", job.youtubeUrl, workDir.absolutePath,
                    job.numClips, job.clipDurationSec, "").toString())
            }
            if (metadata.optString("status") != "success") {
                throw IllegalStateException(metadata.optString("message", "Recovered APK VOD metadata analysis failed."))
            }
            stageLogs += StageStatusLog("1. APK metadata & transcript analysis", true,
                "Metadata-only preflight; title=${metadata.optString("title")}; transcript=${metadata.optBoolean("content_analyzed")}; duration=${metadata.optLong("duration")}s")

            jobStore.updateStatus(JobStatus.RUNNING, 2)
            updateStatus(2, "APK engine: downloading only selected HLS/DASH windows...")
            val momentArray = metadata.optJSONArray("clips") ?: JSONArray()
            val downloaded = withContext(Dispatchers.IO) {
                runCatching {
                    JSONObject(adapter.callAttr("download_selected_windows", job.youtubeUrl, workDir.absolutePath,
                        momentArray.toString(), job.clipDurationSec, resolutionHeight(job.resolutionName), "original").toString())
                }.getOrElse { JSONObject().put("status", "error").put("message", it.message ?: "Selected-window download failed") }
            }
            val moments = downloaded.optJSONArray("clips") ?: momentArray
            val sources = mutableListOf<RecoveredClipSource>()
            val rawPath = downloaded.optString("raw_snippet_path", "")
            val windowed = downloaded.optBoolean("windowed_mode")
            for (i in 0 until moments.length()) {
                val moment = moments.optJSONObject(i) ?: continue
                var file: File? = null
                var startMs = 0L
                var endMs = job.clipDurationSec * 1000L
                val videoPath = moment.optString("window_video_path", "")
                val audioPath = moment.optString("window_audio_path", "")
                if (videoPath.isNotBlank() && File(videoPath).isFile && File(videoPath).length() > 30_000L) {
                    val videoFile = File(videoPath)
                    val audioFile = audioPath.takeIf { it.isNotBlank() && File(it).isFile }?.let(::File)
                    var muxVideoOffsetMs = 0L
                    file = if (audioFile != null) {
                        val muxed = File(workDir, "selected_${i + 1}.mp4")
                        val muxResult = runCatching { SelectiveWindowMuxer.mux(videoFile, audioFile, muxed) }.getOrNull()
                        if (muxResult != null) {
                            muxVideoOffsetMs = muxResult.videoStartOffsetMs
                            muxResult.file
                        } else videoFile
                    } else videoFile
                    startMs = ((moment.optDouble("offset_in_snippet", 0.0) * 1000.0).toLong() + muxVideoOffsetMs).coerceAtLeast(0L)
                } else if (windowed && i == 0 && rawPath.isNotBlank() && File(rawPath).isFile) {
                    file = File(rawPath)
                    startMs = (moment.optDouble("offset_in_snippet", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                } else if (!windowed && rawPath.isNotBlank() && File(rawPath).isFile) {
                    file = File(rawPath)
                    startMs = (moment.optDouble("start_sec", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                }
                if (file == null) continue
                val sourceDuration = readMediaDurationMs(file)
                if (sourceDuration <= 0L) continue
                endMs = (startMs + job.clipDurationSec * 1000L).coerceAtMost(sourceDuration)
                if (endMs - startMs < 4_000L) continue
                sources += RecoveredClipSource(
                    file = file,
                    startMs = startMs,
                    endMs = endMs,
                    title = "${metadata.optString("title", "YouTube Clip")} · Clip ${i + 1}",
                    score = moment.optInt("viral_score", 0).coerceIn(0, 100),
                    hook = moment.optString("hook_title", "").take(100),
                    summary = moment.optString("summary", "").take(220),
                    reason = moment.optString("why_viral", moment.optString("reason", "APK recovered moment scorer")).take(260)
                )
                if (sources.size >= job.numClips.coerceIn(1, 5)) break
            }

            // Only use a full-source download if the APK's selective-window extraction
            // cannot produce local media (unsupported YouTube format/manifest).
            if (sources.isEmpty()) {
                updateStatus(2, "Selected-window extraction unavailable; using guarded full-source fallback...")
                val fallback = withContext(Dispatchers.IO) {
                    JSONObject(Python.getInstance().getModule("stream_analyzer")
                        .callAttr("download_youtube_video", job.youtubeUrl, workDir.absolutePath,
                            job.clipDurationSec, job.numClips).toString())
                }
                val full = fallback.optString("local_path", "")
                if (full.isBlank() || !File(full).isFile || File(full).length() < 30_000L) {
                    throw IllegalStateException(fallback.optString("message", "Neither selected windows nor guarded fallback produced media."))
                }
                val fullFile = File(full)
                val fallbackMoments = metadata.optJSONArray("clips") ?: JSONArray()
                for (i in 0 until fallbackMoments.length()) {
                    val m = fallbackMoments.optJSONObject(i) ?: continue
                    val st = (m.optDouble("start_sec", 0.0) * 1000.0).toLong().coerceAtLeast(0L)
                    val en = (st + job.clipDurationSec * 1000L).coerceAtMost(readMediaDurationMs(fullFile))
                    if (en - st < 4_000L) continue
                    sources += RecoveredClipSource(fullFile, st, en, "${fallback.optString("title", "YouTube Video")} · Clip ${i + 1}",
                        m.optInt("viral_score", 0).coerceIn(0, 100), m.optString("hook_title", ""),
                        m.optString("summary", ""), m.optString("why_viral", m.optString("reason", "APK scorer")))
                    if (sources.size >= job.numClips.coerceIn(1, 5)) break
                }
                stageLogs += StageStatusLog("2. Selected-window fallback", false,
                    "Selective HLS/DASH windows unavailable; full-source fallback was used for rendering.")
            } else {
                stageLogs += StageStatusLog("2. Selected HLS/DASH windows", true,
                    "Downloaded ${sources.size} selected clip window(s); full VOD download was not required for this path.")
            }
            if (sources.isEmpty()) throw IllegalStateException("APK engine returned no usable clip windows.")

            // YAMNet adds independent audio-event evidence to the transcript-selected windows.
            updateStatus(2, "YAMNet: checking selected windows for laughter, applause and reactions...")
            val yamnetLoad = YamnetAudioEventDetector.load(applicationContext)
            val yamnet = yamnetLoad.detector
            var yamnetValidatedWindows = 0
            val audioRefined = if (yamnet != null) sources.map { source ->
                yamnet.reset()
                val eventResult = runCatching {
                    val decoded = withContext(Dispatchers.IO) {
                        AudioDecoder.stream16kMonoChunks(
                            context = applicationContext,
                            uri = Uri.fromFile(source.file),
                            startMs = source.startMs,
                            endMs = source.endMs,
                            chunkDurationSec = 20,
                            shouldCancel = { cancelRequested }
                        ) { sampleStart, pcm -> yamnet.acceptChunk(sampleStart, pcm) }
                    }
                    decoded.totalDecodedSec to yamnet.finish()
                }
                val eventSignals = eventResult.getOrNull()?.second.orEmpty()
                if ((eventResult.getOrNull()?.first ?: 0) > 0) yamnetValidatedWindows++
                val eventPeak = eventSignals.maxOfOrNull { signal ->
                    val categoryWeight = when (signal.kind) {
                        "laughter" -> 1.0f
                        "applause", "cheering" -> 0.78f
                        "vocal_reaction" -> 0.72f
                        else -> 0f
                    }
                    signal.strength * signal.confidence * categoryWeight
                } ?: 0f
                if (eventPeak >= 0.10f) source.copy(
                    score = ((source.score * 0.82f) + (eventPeak * 100f * 0.18f)).toInt().coerceIn(0, 100),
                    reason = (source.reason + "; YAMNet audio-event support ${(eventPeak * 100).toInt()}/100").take(360)
                ) else source
            } else sources
            yamnet?.close()
            stageLogs += StageStatusLog(
                "3. YAMNet audio-event validation",
                yamnetValidatedWindows > 0,
                if (yamnet != null) "Classified audio in $yamnetValidatedWindows selected VOD window(s); model is on-device after first verified download."
                else yamnetLoad.message
            )

            // Visual validation of transcript-selected VOD windows. Optical flow is a
            // secondary cue only; it cannot manufacture semantic action or replace context.
            updateStatus(2, "OpenCV: validating visual activity in selected clip windows...")
            var openCvValidatedWindows = 0
            val visuallyRefined = audioRefined.map { source ->
                val motionScan = OpenCvVideoMotionScanner.scan(source.file, source.startMs, source.endMs)
                if (motionScan.engineAvailable && motionScan.sampledFrames >= 2) openCvValidatedWindows++
                val localMotion = motionScan.signals.asSequence()
                    .filter { it.kind == "visual_motion" }
                    .maxOfOrNull { it.strength * it.confidence } ?: 0f
                if (localMotion >= 0.12f) {
                    val adjusted = ((source.score * 0.88f) + (localMotion * 100f * 0.12f)).toInt().coerceIn(0, 100)
                    source.copy(
                        score = adjusted,
                        reason = (source.reason + "; OpenCV local-motion support ${(localMotion * 100).toInt()}/100 (secondary visual cue)").take(360)
                    )
                } else source
            }.sortedByDescending { it.score }
            stageLogs += StageStatusLog(
                "3. OpenCV visual validation",
                openCvValidatedWindows > 0,
                "OpenCV available for $openCvValidatedWindows/${visuallyRefined.size} selected VOD window(s). Local optical-flow activity can adjust score by at most 12%; no semantic action is inferred."
            )
            renderRecoveredSources(job, jobStore, metadata.optString("title", "YouTube Video"), visuallyRefined, stageLogs)
        } catch (cancelled: CancellationException) {
            jobStore.updateStatus(JobStatus.CANCELLED, _state.value.stage)
            throw cancelled
        } catch (t: Throwable) {
            jobStore.updateStatus(JobStatus.FAILED, _state.value.stage)
            _state.value = PipelineUiState(isRunning = false, error = t.message ?: "APK VOD pipeline failed.", finished = true)
        }
    }

    private suspend fun runRecoveredLiveJob(job: PersistedPipelineJob, jobStore: PipelineJobStore) {
        val stageLogs = mutableListOf<StageStatusLog>()
        val adapter = Python.getInstance().getModule("foundation_adapter")
        var monitoringStarted = false
        try {
            jobStore.updateStatus(JobStatus.RUNNING, 1)
            updateStatus(1, "APK Live engine: verifying active broadcast...")
            val preflight = withContext(Dispatchers.IO) {
                JSONObject(adapter.callAttr("check_live_stream", job.youtubeUrl).toString())
            }
            if (preflight.optString("status") != "success" || !preflight.optBoolean("is_live")) {
                throw IllegalStateException(preflight.optString("message", "This URL is not an active YouTube live stream."))
            }
            val started = withContext(Dispatchers.IO) {
                JSONObject(adapter.callAttr("start_live_monitoring", job.youtubeUrl).toString())
            }
            if (started.optString("status") != "success") {
                throw IllegalStateException(started.optString("message", "Live chat is unavailable or disabled for this stream."))
            }
            monitoringStarted = true
            val workDir = File(cacheDir, "apk_live_${job.jobId}").apply { mkdirs() }
            val deadline = SystemClock.elapsedRealtime() + 300_000L
            var capture: JSONObject? = null
            while (SystemClock.elapsedRealtime() < deadline && !cancelRequested) {
                val poll = withContext(Dispatchers.IO) {
                    JSONObject(adapter.callAttr("poll_live_chat").toString())
                }
                if (poll.optString("status") == "success") {
                    val comments = poll.optInt("comments_in_window", 0)
                    val hype = poll.optInt("hype_level", 0)
                    updateStatus(1, "LIVE · ${preflight.optString("title", "YouTube stream")} · chat $comments · hype $hype/100")
                    if (poll.optBoolean("is_spike")) {
                        updateStatus(2, "Chat spike detected. Capturing live HLS segment...")
                        val captured = withContext(Dispatchers.IO) {
                            JSONObject(adapter.callAttr("capture_live_clip", job.youtubeUrl,
                                workDir.absolutePath, job.clipDurationSec.coerceIn(10, 60)).toString())
                        }
                        if (captured.optString("status") == "success") {
                            captured.put("hype_level", hype)
                            captured.put("comments_in_window", comments)
                            captured.put("trigger", "live_chat_hype_spike")
                            capture = captured
                            break
                        }
                        throw IllegalStateException(captured.optString("message", "HLS capture failed after chat spike."))
                    }
                } else {
                    updateStatus(1, "LIVE · waiting for chat activity...")
                }
                delay(4_000L)
            }
            if (cancelRequested) throw CancellationException()
            val result = capture ?: throw IllegalStateException("No live chat spike detected within 5 minutes. No clip was fabricated.")
            val path = result.optString("raw_snippet_path", "")
            val file = File(path)
            if (!file.isFile || file.length() < 30_000L) throw IllegalStateException("Live HLS capture returned no playable media file.")
            stageLogs += StageStatusLog("1. Live preflight & chat monitor", true,
                "Live chat spike detected; hype=${result.optInt("hype_level")}; comments=${result.optInt("comments_in_window")}; trigger=${result.optString("trigger")}")
            val duration = readMediaDurationMs(file)
            if (duration < 4_000L) throw IllegalStateException("Captured live segment is too short or has unreadable duration.")
            val source = RecoveredClipSource(file, 0L, minOf(duration, job.clipDurationSec * 1000L),
                result.optString("title", preflight.optString("title", "Live Stream Capture")), result.optInt("hype_level", 0).coerceIn(0, 100),
                "LIVE CHAT SPIKE", "Captured from a detected live-chat activity spike.",
                "APK live engine: ${result.optInt("comments_in_window")} comments in the monitoring window.")
            renderRecoveredSources(job, jobStore, source.title, listOf(source), stageLogs)
        } catch (cancelled: CancellationException) {
            jobStore.updateStatus(JobStatus.CANCELLED, _state.value.stage)
            throw cancelled
        } catch (t: Throwable) {
            jobStore.updateStatus(JobStatus.FAILED, _state.value.stage)
            _state.value = PipelineUiState(isRunning = false, error = t.message ?: "APK Live pipeline failed.", finished = true)
        } finally {
            if (monitoringStarted) {
                withContext(NonCancellable + Dispatchers.IO) { runCatching { adapter.callAttr("stop_live_monitoring") } }
            }
        }
    }

    private suspend fun renderRecoveredSources(
        job: PersistedPipelineJob,
        jobStore: PipelineJobStore,
        sourceLabel: String,
        sources: List<RecoveredClipSource>,
        stageLogs: MutableList<StageStatusLog>
    ) {
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val historyRepo = HistoryRepository(applicationContext)
        val brand = BrandKitRepository(applicationContext).getActivePreset()
        val resolution = runCatching { ExportResolution.valueOf(job.resolutionName) }.getOrDefault(ExportResolution.HD_720)
        val captionLang = runCatching { CaptionLanguage.valueOf(job.captionLanguageName) }.getOrDefault(CaptionLanguage.TANGLISH)
        val langCode = captionLang.whisperCode
        val outItems = mutableListOf<RenderedClipItem>()
        val allCues = mutableListOf<WordCue>()
        jobStore.updateStatus(JobStatus.RUNNING, 3)
        updateStatus(3, "APK moments selected. Transcribing only selected clips when local speech models are available...")
        val transcriber = buildBestTranscriber(storage.modelsDir, job.clipDurationSec * 1000L).first
        var asrAvailable = transcriber.isReady()
        var renderFailures = 0
        sources.forEachIndexed { index, source ->
            if (cancelRequested) throw CancellationException()
            val cues = mutableListOf<WordCue>()
            if (asrAvailable) {
                runCatching {
                    val session = transcriber.createStreamingSession(langCode)
                    try {
                        AudioDecoder.stream16kMonoChunks(
                            applicationContext, Uri.fromFile(source.file), source.startMs, source.endMs,
                            20, { cancelRequested }
                        ) { sampleStart, pcm -> session.acceptChunk(sampleStart, pcm) }
                        cues += session.finish().cues
                    } finally { session.close() }
                }.onFailure { asrAvailable = false }
            }
            allCues += cues
            val sourceDuration = readMediaDurationMs(source.file)
            val hook = job.customHookText.ifBlank { source.hook }
            val base = ClipEditorState(
                sourceUriString = Uri.fromFile(source.file).toString(),
                clipTitle = source.title,
                totalDurationMs = sourceDuration,
                windowMinMs = 0L,
                windowMaxMs = sourceDuration,
                startMs = source.startMs,
                endMs = source.endMs,
                isVertical916 = job.isVertical916,
                resolution = resolution,
                hookBannerEnabled = job.hookEnabled && hook.isNotBlank(),
                hookText = hook,
                captionsEnabled = job.captionsEnabled && cues.isNotEmpty(),
                captionLanguage = captionLang,
                activeWordColorHex = job.activeWordColorHex
            )
            val storyboard = ClipStoryboard(
                hookLine = hook,
                hookContent = source.summary,
                mainContent = source.summary,
                ctaOrPayoff = source.reason
            )
            val candidate = GeneratedClipCandidate(
                index = index + 1,
                editorState = brand.applyTo(base),
                viralScore = source.score,
                summary = source.summary.ifBlank { "Selected by the recovered APK viral-moment engine." },
                whyViral = source.reason,
                hashtags = "#Shorts #Reels #Viral #DigiClips",
                storyboard = storyboard
            )
            updateStatus(4, "Rendering APK-selected clip ${index + 1}/${sources.size}...")
            val rendered = runCatching { clipper.renderClipToCacheSuspend(Uri.fromFile(source.file), candidate.editorState, cues, index + 1).absolutePath }
            if (rendered.isSuccess) outItems += RenderedClipItem(candidate, rendered.getOrNull())
            else { renderFailures++; outItems += RenderedClipItem(candidate, null) }
        }
        stageLogs += StageStatusLog("3. Selected-clip transcription", true,
            if (asrAvailable) "Transcribed selected clip windows only; ${allCues.size} word cues." else "Speech model files unavailable or transcription failed; captions were skipped without blocking clip rendering.")
        stageLogs += StageStatusLog("4. Media3 render & brand", renderFailures < sources.size,
            "Rendered ${sources.size - renderFailures}/${sources.size} APK-selected clip(s) at ${resolution.label}.")
        historyRepo.saveRun(sourceLabel, stageLogs, outItems, allCues)
        jobStore.updateStatus(if (renderFailures == sources.size) JobStatus.FAILED else JobStatus.COMPLETED, 4)
        _state.value = PipelineUiState(
            isRunning = false, stage = 4,
            message = "APK pipeline complete: ${sources.size - renderFailures}/${sources.size} clips rendered.",
            completedClips = outItems, completedCues = allCues,
            error = if (renderFailures == sources.size) "All APK-selected clips failed to render." else null,
            finished = true
        )
    }

    private fun readMediaDurationMs(file: File): Long = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally { retriever.release() }
    }.getOrDefault(0L)

    private fun resolutionHeight(name: String): Int = when (name) {
        "SD_480" -> 480
        "FHD_1080" -> 1080
        else -> 720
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
