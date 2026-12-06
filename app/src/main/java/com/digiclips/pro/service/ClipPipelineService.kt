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
import com.digiclips.pro.ai.QwenViralBrain
import com.digiclips.pro.ai.ViralScorer
import com.digiclips.pro.audio.AudioDecoder
import com.digiclips.pro.audio.SherpaTranscriber
import com.digiclips.pro.editor.*
import com.digiclips.pro.history.HistoryRepository
import com.digiclips.pro.history.StageStatusLog
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.ui.GenerationConfig
import com.digiclips.pro.ui.RenderedClipItem
import com.digiclips.pro.video.Media3Clipper
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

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
        private val _state = MutableStateFlow(PipelineUiState())
        val state = _state.asStateFlow()

        var pendingUri: Uri? = null
        var pendingYoutubeUrl: String? = null
        var pendingDurationMs: Long = 30_000L
        var pendingLabel: String = "Video"
        var pendingConfig: GenerationConfig = GenerationConfig()

        fun resetState() {
            _state.value = PipelineUiState()
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notif = buildNotification("Analyzing video & picking viral moments...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notif)
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DigiClipsPro::PipelineLock").apply {
            acquire(15 * 60 * 1000L)
        }

        serviceScope.launch {
            runPipeline()
            releaseWakeLock()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun runPipeline() {
        val storage = ModelStorageManager(applicationContext)
        val clipper = Media3Clipper(applicationContext)
        val historyRepo = HistoryRepository(applicationContext)
        val brain = QwenViralBrain(applicationContext)
        val cfg = pendingConfig
        val stageLogs = mutableListOf<StageStatusLog>()
        val dir = storage.modelsDir

        var activeUri = pendingUri
        var durationMs = pendingDurationMs
        var sourceLabel = pendingLabel
        var ytScript = ""
        val preWindows = mutableListOf<Pair<Long, Long>>()

        // STAGE 1: Import + Heatmap / Script + RMS Audio Peak Scan
        updateStatus(1, "Analyzing video & picking top ${cfg.numClips} viral moments...")
        val ytUrl = pendingYoutubeUrl
        if (!ytUrl.isNullOrBlank()) {
            updateStatus(1, "Importing ${cfg.resolution.label} stream & captions via yt-dlp...")
            val ytRes = withContext(Dispatchers.IO) {
                runCatching {
                    val jsonStr = Python.getInstance()
                        .getModule("stream_analyzer")
                        .callAttr("download_youtube_video", ytUrl, cacheDir.absolutePath, cfg.clipDurationSec, cfg.numClips)
                        .toString()
                    JSONObject(jsonStr)
                }
            }
            ytRes.onSuccess { obj ->
                sourceLabel = obj.optString("title", "YouTube Video")
                durationMs = obj.optLong("duration_sec", 60L) * 1000L
                ytScript = obj.optString("transcript_script", "")
                val localPath = obj.optString("local_path", "")
                if (localPath.isNotBlank() && File(localPath).exists()) {
                    activeUri = Uri.fromFile(File(localPath))
                }
                val cands = obj.optJSONArray("candidates")
                if (cands != null) {
                    for (i in 0 until cands.length()) {
                        val c = cands.getJSONObject(i)
                        preWindows += c.optLong("start_ms") to c.optLong("end_ms")
                    }
                }
            }.onFailure { err ->
                stageLogs += StageStatusLog("1. Import & Pre-Filter", false, "YouTube import failed: ${err.message}")
            }
        }

        val targetUri = activeUri
        if (targetUri == null) {
            _state.value = PipelineUiState(isRunning = false, error = "No valid video file or YouTube download failed.", finished = true)
            return
        }

        updateStatus(1, "Scanning audio energy peaks across ${durationMs / 1000}s video...")
        var pcmSamples = FloatArray(0)
        val step1Audio = withContext(Dispatchers.IO) {
            runCatching {
                pcmSamples = AudioDecoder.decodeTo16kMonoFloat(
                    applicationContext, targetUri, 0L, minOf(durationMs, 10 * 60_000L)
                )
            }
        }
        if (preWindows.isEmpty() && pcmSamples.isNotEmpty()) {
            preWindows += ViralScorer.findAudioEnergyWindows(pcmSamples, durationMs, cfg.clipDurationSec, cfg.numClips)
        }
        if (step1Audio.isSuccess && pcmSamples.isNotEmpty()) {
            stageLogs += StageStatusLog(
                "1. Import & Pre-Filter",
                true,
                "Scanned ${pcmSamples.size / 16000}s audio • Found ${preWindows.size} peak window(s)"
            )
        } else {
            stageLogs += StageStatusLog("1. Import & Pre-Filter", false, step1Audio.exceptionOrNull()?.message ?: "No audio decoded")
        }

        // STAGE 2: Transcribe Audio with Silero VAD + Whisper INT8
        updateStatus(2, "Transcribing speech with Silero VAD + Whisper (${cfg.captionLanguage.label})...")
        var allCues: List<WordCue> = emptyList()
        val step2Res = withContext(Dispatchers.IO) {
            runCatching {
                val useSmall = File(dir, "small-encoder.int8.onnx").exists() &&
                    File(dir, "small-decoder.int8.onnx").exists() &&
                    File(dir, "small-tokens.txt").exists()
                val useBase = File(dir, "base-encoder.int8.onnx").exists() &&
                    File(dir, "base-decoder.int8.onnx").exists() &&
                    File(dir, "base-tokens.txt").exists()
                val transcriber = when {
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
                val langCode = if (cfg.captionLanguage == CaptionLanguage.TAMIL) "ta" else "en"
                transcriber.transcribeToWordCues(pcmSamples, langCode)
            }
        }
        step2Res.onSuccess {
            allCues = it
            stageLogs += StageStatusLog("2. Transcribe Audio", it.isNotEmpty(), "Extracted ${it.size} deduplicated word cues")
        }.onFailure {
            stageLogs += StageStatusLog("2. Transcribe Audio", false, it.message ?: "Transcription failed")
        }

        // STAGE 3: AI Viral Brain analyzing script + transparent multi-signal scoring
        updateStatus(3, "AI Brain analyzing full video script for top ${cfg.numClips} viral moments...")
        val activeId = storage.getActiveModelId()
        val llmModel = ModelCatalog.models.firstOrNull { it.id == activeId }
        val candidates = mutableListOf<GeneratedClipCandidate>()
        val clipMs = cfg.clipDurationSec * 1000L

        val step3Res = withContext(Dispatchers.IO) {
            runCatching {
                requireNotNull(llmModel) { "No Qwen 3 model selected" }
                val scriptForLlm = if (ytScript.isNotBlank()) {
                    ytScript
                } else if (allCues.isNotEmpty()) {
                    val sb = StringBuilder()
                    val byBucket = allCues.groupBy { (it.startUs / 15_000_000L) * 15L }
                    byBucket.entries.sortedBy { it.key }.take(10).forEach { (sec, words) ->
                        sb.append("[${sec}s-${sec + 15}s] ${words.joinToString(" ") { it.word }.take(110)}\n")
                    }
                    sb.toString()
                } else {
                    "[0s-${durationMs / 1000}s] Video clip."
                }

                brain.init(File(dir, llmModel.files.first().fileName).absolutePath)
                val rawReply = brain.selectViralSegments(
                    timestampedTranscript = scriptForLlm,
                    numClips = cfg.numClips,
                    targetClipSec = cfg.clipDurationSec,
                    languageHint = cfg.captionLanguage.label
                )
                brain.closeSafely()

                val arrStart = rawReply.indexOf("[")
                val arrEnd = rawReply.lastIndexOf("]")
                val jsonArr = if (arrStart >= 0 && arrEnd > arrStart) {
                    JSONArray(rawReply.substring(arrStart, arrEnd + 1))
                } else {
                    error("Non-JSON reply: ${rawReply.take(60)}")
                }

                for (i in 0 until minOf(jsonArr.length(), cfg.numClips)) {
                    val o = jsonArr.getJSONObject(i)
                    var st = (o.optLong("start_sec", preWindows.getOrNull(i)?.first?.div(1000L) ?: (i * cfg.clipDurationSec.toLong())) * 1000L)
                        .coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                    if (candidates.any { abs(it.editorState.startMs - st) < (clipMs * 0.5).toLong() }) {
                        st = preWindows.getOrNull(i)?.first ?: ((i * (durationMs / cfg.numClips.coerceAtLeast(1))).coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L)))
                    }
                    val en = (st + clipMs).coerceAtMost(durationMs).coerceAtLeast(st + 2000L).coerceAtMost(durationMs)
                    val hook = cfg.customHookText.ifBlank { o.optString("hook_headline", "WAIT FOR THIS! 😱🔥") }
                    val qwenRawScore = o.optInt("viral_score", 84)
                    val scored = ViralScorer.scoreClip(pcmSamples, allCues, st, en, qwenRawScore)

                    candidates += GeneratedClipCandidate(
                        index = i + 1,
                        editorState = ClipEditorState(
                            sourceUriString = targetUri.toString(),
                            clipTitle = "Viral Clip #${i + 1}",
                            totalDurationMs = durationMs.coerceAtLeast(1000L),
                            windowMinMs = st,
                            windowMaxMs = en,
                            startMs = st,
                            endMs = en,
                            isVertical916 = cfg.isVertical916,
                            resolution = cfg.resolution,
                            hookBannerEnabled = cfg.hookEnabled,
                            hookText = hook,
                            captionsEnabled = cfg.captionsEnabled,
                            captionLanguage = cfg.captionLanguage,
                            activeWordColorHex = cfg.activeWordColorHex
                        ),
                        viralScore = scored.totalScore,
                        summary = o.optString("summary", "Peak highlight from ${st / 1000}s to ${en / 1000}s."),
                        whyViral = "${o.optString("why_viral", "Strong hook.")} (${scored.reasonBreakdown})",
                        hashtags = "#Shorts #Viral #Trending #Reels"
                    )
                }
            }
        }
        brain.closeSafely()

        // Always guarantee exact cfg.numClips distinct clips by topping up from RMS audio-energy / heatmap windows
        if (candidates.size < cfg.numClips) {
            val topUpPool = if (preWindows.isNotEmpty()) preWindows else ViralScorer.findAudioEnergyWindows(pcmSamples, durationMs, cfg.clipDurationSec, cfg.numClips)
            for ((st, en) in topUpPool) {
                if (candidates.size >= cfg.numClips) break
                if (candidates.none { abs(it.editorState.startMs - st) < 4000L }) {
                    val idx = candidates.size
                    val scored = ViralScorer.scoreClip(pcmSamples, allCues, st, en, null)
                    val firstWords = allCues.filter { it.startUs in (st * 1000L)..(en * 1000L) }.take(5).joinToString(" ") { it.word }.uppercase()
                    val autoHook = cfg.customHookText.ifBlank { if (firstWords.isNotBlank()) "$firstWords 🔥" else "PEAK MOMENT #${idx + 1} 😱" }
                    candidates += GeneratedClipCandidate(
                        index = idx + 1,
                        editorState = ClipEditorState(
                            sourceUriString = targetUri.toString(),
                            clipTitle = "Viral Clip #${idx + 1}",
                            totalDurationMs = durationMs.coerceAtLeast(1000L),
                            windowMinMs = st,
                            windowMaxMs = en,
                            startMs = st,
                            endMs = en,
                            isVertical916 = cfg.isVertical916,
                            resolution = cfg.resolution,
                            hookBannerEnabled = cfg.hookEnabled,
                            hookText = autoHook,
                            captionsEnabled = cfg.captionsEnabled,
                            captionLanguage = cfg.captionLanguage,
                            activeWordColorHex = cfg.activeWordColorHex
                        ),
                        viralScore = scored.totalScore,
                        summary = "High-energy moment from ${st / 1000}s to ${en / 1000}s.",
                        whyViral = scored.reasonBreakdown,
                        hashtags = "#Shorts #Viral #Trending #Reels"
                    )
                }
            }
        }

        if (step3Res.isSuccess && candidates.isNotEmpty()) {
            stageLogs += StageStatusLog("3. AI Viral Brain", true, "Qwen 3 + Multi-Signal Scorer delivered ${candidates.size}/${cfg.numClips} distinct clip(s)")
        } else {
            val errReason = step3Res.exceptionOrNull()?.message ?: "Fallback"
            stageLogs += StageStatusLog("3. AI Viral Brain", false, "Audio-energy peaks used ($errReason)")
            val windows = if (preWindows.isNotEmpty()) preWindows.take(cfg.numClips) else listOf(0L to clipMs.coerceAtMost(durationMs))
            windows.forEachIndexed { idx, (st, en) ->
                val scored = ViralScorer.scoreClip(pcmSamples, allCues, st, en, null)
                val firstWords = allCues.filter { it.startUs in (st * 1000L)..(en * 1000L) }.take(5).joinToString(" ") { it.word }.uppercase()
                val autoHook = cfg.customHookText.ifBlank { if (firstWords.isNotBlank()) "$firstWords 🔥" else "PEAK MOMENT #${idx + 1} 😱" }
                candidates += GeneratedClipCandidate(
                    index = idx + 1,
                    editorState = ClipEditorState(
                        sourceUriString = targetUri.toString(),
                        clipTitle = "Clip #${idx + 1}",
                        totalDurationMs = durationMs.coerceAtLeast(1000L),
                        windowMinMs = st,
                        windowMaxMs = en,
                        startMs = st,
                        endMs = en,
                        isVertical916 = cfg.isVertical916,
                        resolution = cfg.resolution,
                        hookBannerEnabled = cfg.hookEnabled,
                        hookText = autoHook,
                        captionsEnabled = cfg.captionsEnabled,
                        captionLanguage = cfg.captionLanguage,
                        activeWordColorHex = cfg.activeWordColorHex
                    ),
                    viralScore = scored.totalScore,
                    summary = "High-energy audio peak from ${st / 1000}s to ${en / 1000}s.",
                    whyViral = scored.reasonBreakdown,
                    hashtags = "#Shorts #Viral #Trending"
                )
            }
        }

        // Free PCM buffer before GPU video encoding
        pcmSamples = FloatArray(0)
        System.gc()

        // STAGE 4: Render each clip with live sub-step status matching reference recording
        val outItems = mutableListOf<RenderedClipItem>()
        var renderSuccessCount = 0
        var lastRenderErr = ""
        candidates.forEachIndexed { idx, cand ->
            val ratioText = if (cfg.isVertical916) "9:16" else "16:9"
            updateStatus(4, "Clip ${idx + 1} of ${candidates.size}: Rendering $ratioText (${cfg.resolution.label}) clip with blurred background & captions...")
            val clipStartUs = cand.editorState.startMs * 1000L
            val clipEndUs = cand.editorState.endMs * 1000L
            val relCues = allCues
                .filter { it.startUs in clipStartUs..clipEndUs }
                .map { WordCue(it.word, (it.startUs - clipStartUs).coerceAtLeast(0L), (it.endUs - clipStartUs).coerceAtLeast(100_000L)) }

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
            if (renderSuccessCount > 0) "Rendered $renderSuccessCount/${candidates.size} MP4 clips (${cfg.resolution.label})" else "Render failed: $lastRenderErr"
        )

        historyRepo.saveRun(sourceLabel, stageLogs, outItems, allCues)
        _state.value = PipelineUiState(
            isRunning = false,
            stage = 4,
            message = "Done!",
            completedClips = outItems,
            completedCues = allCues,
            finished = true
        )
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
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }
}
