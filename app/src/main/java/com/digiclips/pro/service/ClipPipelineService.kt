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
        val notif = buildNotification("Starting 4-step AI pipeline...")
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
        val heatmapWindows = mutableListOf<Pair<Long, Long>>()

        // STEP 1: Import (or YouTube download) + Audio Decode
        updateStatus(1, "1/4: Importing video & scanning audio...")
        val ytUrl = pendingYoutubeUrl
        if (!ytUrl.isNullOrBlank()) {
            updateStatus(1, "1/4: Downloading YouTube video with yt-dlp...")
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
                val localPath = obj.optString("local_path", "")
                if (localPath.isNotBlank() && File(localPath).exists()) {
                    activeUri = Uri.fromFile(File(localPath))
                }
                val cands = obj.optJSONArray("candidates")
                if (cands != null) {
                    for (i in 0 until cands.length()) {
                        val c = cands.getJSONObject(i)
                        heatmapWindows += c.optLong("start_ms") to c.optLong("end_ms")
                    }
                }
            }.onFailure { err ->
                stageLogs += StageStatusLog("1. Import & Pre-Filter", false, "YouTube download failed: ${err.message}")
            }
        }

        val targetUri = activeUri
        if (targetUri == null) {
            _state.value = PipelineUiState(isRunning = false, error = "No valid video file or YouTube download failed.", finished = true)
            return
        }

        var pcmSamples = FloatArray(0)
        val step1Audio = withContext(Dispatchers.IO) {
            runCatching {
                pcmSamples = AudioDecoder.decodeTo16kMonoFloat(
                    applicationContext, targetUri, 0L, minOf(durationMs, 10 * 60_000L)
                )
            }
        }
        if (step1Audio.isSuccess && pcmSamples.isNotEmpty()) {
            stageLogs += StageStatusLog("1. Import & Pre-Filter", true, "Ready: ${pcmSamples.size / 16000}s audio (${durationMs / 1000}s video)")
        } else {
            stageLogs += StageStatusLog("1. Import & Pre-Filter", false, step1Audio.exceptionOrNull()?.message ?: "No audio decoded")
        }

        // STEP 2: Transcribe with Silero VAD + Whisper INT8
        updateStatus(2, "2/4: Transcribing with Silero VAD + Whisper INT8...")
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
                        vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                        whisperEncoderPath = File(dir, "small-encoder.int8.onnx").absolutePath,
                        whisperDecoderPath = File(dir, "small-decoder.int8.onnx").absolutePath,
                        whisperTokensPath = File(dir, "small-tokens.txt").absolutePath
                    )
                    useBase -> SherpaTranscriber(
                        vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                        whisperEncoderPath = File(dir, "base-encoder.int8.onnx").absolutePath,
                        whisperDecoderPath = File(dir, "base-decoder.int8.onnx").absolutePath,
                        whisperTokensPath = File(dir, "base-tokens.txt").absolutePath
                    )
                    else -> SherpaTranscriber(
                        vadModelPath = File(dir, "silero_vad.onnx").absolutePath,
                        whisperEncoderPath = File(dir, "tiny-encoder.int8.onnx").absolutePath,
                        whisperDecoderPath = File(dir, "tiny-decoder.int8.onnx").absolutePath,
                        whisperTokensPath = File(dir, "tiny-tokens.txt").absolutePath
                    )
                }
                transcriber.transcribeToWordCues(pcmSamples, if (cfg.captionLanguage == CaptionLanguage.TAMIL) "ta" else "en")
            }
        }
        // Free PCM buffer immediately to prevent OOM before loading Qwen 3!
        pcmSamples = FloatArray(0)
        System.gc()

        step2Res.onSuccess {
            allCues = it
            stageLogs += StageStatusLog("2. Transcribe Audio", it.isNotEmpty(), "Extracted ${it.size} word cues")
        }.onFailure {
            stageLogs += StageStatusLog("2. Transcribe Audio", false, it.message ?: "Transcription failed")
        }

        // STEP 3: Qwen 3 Viral Brain (CPU-safe + /no_think + 25s timeout)
        updateStatus(3, "3/4: Qwen 3 picking top ${cfg.numClips} distinct moments...")
        val activeId = storage.getActiveModelId()
        val llmModel = ModelCatalog.models.firstOrNull { it.id == activeId }
        val candidates = mutableListOf<GeneratedClipCandidate>()
        val clipMs = cfg.clipDurationSec * 1000L

        val step3Res = withContext(Dispatchers.IO) {
            runCatching {
                requireNotNull(llmModel) { "No Qwen 3 model selected" }
                val chunkLines = StringBuilder()
                if (allCues.isNotEmpty()) {
                    val byTenSec = allCues.groupBy { (it.startUs / 10_000_000L) * 10L }
                    byTenSec.entries.sortedBy { it.key }.take(8).forEach { (sec, words) ->
                        chunkLines.append("[${sec}s-${sec + 10}s] ${words.joinToString(" ") { it.word }}\n")
                    }
                } else {
                    chunkLines.append("[0s-${durationMs / 1000}s] Video clip without speech.")
                }

                brain.init(File(dir, llmModel.files.first().fileName).absolutePath)
                val rawReply = brain.selectViralSegments(
                    timestampedTranscript = chunkLines.toString(),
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
                    error("Non-JSON reply: ${rawReply.take(80)}")
                }

                for (i in 0 until minOf(jsonArr.length(), cfg.numClips)) {
                    val o = jsonArr.getJSONObject(i)
                    var st = (o.optLong("start_sec", i * cfg.clipDurationSec.toLong()) * 1000L)
                        .coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                    if (candidates.any { abs(it.editorState.startMs - st) < 5000L }) {
                        val zoneStep = (durationMs / cfg.numClips.coerceAtLeast(1)).coerceAtLeast(2000L)
                        st = (i * zoneStep).coerceIn(0L, (durationMs - 2000L).coerceAtLeast(0L))
                    }
                    val en = (st + clipMs).coerceAtMost(durationMs).coerceAtLeast(st + 2000L).coerceAtMost(durationMs)
                    val hook = cfg.customHookText.ifBlank { o.optString("hook_headline", "WAIT FOR IT! 😱🔥") }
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
                        viralScore = o.optInt("viral_score", 85).coerceIn(50, 99),
                        summary = o.optString("summary", "High-energy moment."),
                        whyViral = o.optString("why_viral", "Strong hook and pacing."),
                        hashtags = "#Shorts #Viral #Trending #Reels"
                    )
                }
            }
        }
        brain.closeSafely()

        if (step3Res.isSuccess && candidates.isNotEmpty()) {
            stageLogs += StageStatusLog("3. AI Viral Brain", true, "Qwen 3 selected ${candidates.size} distinct clip(s)")
        } else {
            val errReason = step3Res.exceptionOrNull()?.message ?: "Fallback"
            stageLogs += StageStatusLog("3. AI Viral Brain", false, "Fallback windows ($errReason)")
            val fallbackWindows = if (heatmapWindows.isNotEmpty()) heatmapWindows.take(cfg.numClips) else {
                val count = cfg.numClips.coerceAtLeast(1)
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
                        hookText = cfg.customHookText.ifBlank { "HIGHLIGHT #${idx + 1} 🔥" },
                        captionsEnabled = cfg.captionsEnabled,
                        captionLanguage = cfg.captionLanguage,
                        activeWordColorHex = cfg.activeWordColorHex
                    ),
                    viralScore = 78,
                    summary = "Selected segment ${st / 1000}s–${en / 1000}s",
                    whyViral = "Fallback window ($errReason)",
                    hashtags = "#Shorts #Viral"
                )
            }
        }

        // STEP 4: Render clips
        updateStatus(4, "4/4: Rendering ${candidates.size} clip(s) with captions...")
        val outItems = mutableListOf<RenderedClipItem>()
        var renderSuccessCount = 0
        var lastRenderErr = ""
        candidates.forEachIndexed { idx, cand ->
            updateStatus(4, "4/4: Rendering Clip ${idx + 1}/${candidates.size} (${cfg.resolution.label})...")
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
            "4. Clip & Caption Render",
            renderSuccessCount > 0,
            if (renderSuccessCount > 0) "Rendered $renderSuccessCount/${candidates.size} MP4 clips" else "Render failed: $lastRenderErr"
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
