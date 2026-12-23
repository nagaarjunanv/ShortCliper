package com.digiclips.pro.ai

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer
import java.security.MessageDigest

data class YamnetModelLoadResult(
    val detector: YamnetAudioEventDetector?,
    val message: String
)

/**
 * Optional on-device YAMNet audio event analysis.
 * Accepts the app's existing 16 kHz mono PCM stream, samples alternate ~0.975 s windows
 * (~1.95 s inference cadence), and emits timestamped supporting audio-event signals.
 */
class YamnetAudioEventDetector private constructor(modelFile: File) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val options = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(2)
        setInterOpNumThreads(1)
    }
    private val session = environment.createSession(modelFile.absolutePath, options)
    private val inputName = session.inputNames.first()
    private val outputName = session.outputNames.firstOrNull { it.contains("score", ignoreCase = true) } ?: session.outputNames.first()
    private val inputShape: LongArray = run {
        val info = session.inputInfo[inputName]?.info as? TensorInfo
            ?: error("YAMNet input is not a tensor.")
        when (info.shape.size) {
            1 -> longArrayOf(WINDOW_SAMPLES.toLong())
            2 -> longArrayOf(1L, WINDOW_SAMPLES.toLong())
            else -> error("Unsupported YAMNet input shape: ${info.shape.contentToString()}")
        }
    }

    private val window = FloatArray(WINDOW_SAMPLES)
    private var filled = 0
    private var windowStartSample = -1L
    private var expectedNextSample = -1L
    private var windowIndex = 0
    private val signals = mutableListOf<HighlightSignal>()

    @Synchronized
    fun acceptChunk(chunkStartSample: Long, pcm16kMono: FloatArray) {
        if (pcm16kMono.isEmpty()) return
        if (expectedNextSample < 0L || chunkStartSample != expectedNextSample) {
            filled = 0
            windowStartSample = chunkStartSample.coerceAtLeast(0L)
            expectedNextSample = chunkStartSample.coerceAtLeast(0L)
            windowIndex = 0
        }
        for (sample in pcm16kMono) {
            window[filled++] = sample.coerceIn(-1f, 1f)
            expectedNextSample++
            if (filled == WINDOW_SAMPLES) {
                // Sparse mobile inference: every other ~0.975s window. PCM still flows in one
                // decode pass, but ONNX work is halved; YAMNet remains a supporting cue only.
                if (windowIndex++ % INFERENCE_STRIDE == 0) inferWindow()
                System.arraycopy(window, HOP_SAMPLES, window, 0, WINDOW_SAMPLES - HOP_SAMPLES)
                filled = WINDOW_SAMPLES - HOP_SAMPLES
                windowStartSample += HOP_SAMPLES
            }
        }
    }

    @Synchronized
    fun finish(): List<HighlightSignal> = signals.sortedBy { it.startMs }.toList()

    @Synchronized
    fun reset() {
        filled = 0
        windowStartSample = -1L
        expectedNextSample = -1L
        windowIndex = 0
        signals.clear()
    }

    private fun inferWindow() {
        if (windowStartSample < 0L) return
        val tensor = runCatching {
            OnnxTensor.createTensor(environment, FloatBuffer.wrap(window), inputShape)
        }.getOrNull() ?: return
        try {
            val result = session.run(mapOf(inputName to tensor))
            try {
                val value = result.get(outputName).orElse(null) ?: return
                val scores = flatten((value as OnnxTensor).value)
                signals += YamnetSignalMapper.map(scores, windowStartSample)
            } finally {
                result.close()
            }
        } catch (_: Throwable) {
            // A failed model window must not abort the video pipeline.
        } finally {
            tensor.close()
        }
    }

    private fun flatten(value: Any?): FloatArray {
        if (value == null) return FloatArray(0)
        if (value is FloatArray) return value
        if (value is Number) return floatArrayOf(value.toFloat())
        if (!value.javaClass.isArray) return FloatArray(0)
        val out = ArrayList<Float>()
        for (i in 0 until java.lang.reflect.Array.getLength(value)) {
            flatten(java.lang.reflect.Array.get(value, i)).forEach(out::add)
        }
        return out.toFloatArray()
    }

    override fun close() {
        runCatching { session.close() }
        runCatching { options.close() }
    }

    companion object {
        private const val WINDOW_SAMPLES = 15_600
        // Sample alternate non-overlapping windows (~1.95s cadence) to reduce CPU inference.
        private const val INFERENCE_STRIDE = 2
        private const val HOP_SAMPLES = WINDOW_SAMPLES
        private const val MODEL_BYTES = 16_093_603L
        private const val MODEL_SHA256 = "1510041dce24a2e9e84ec546807ac408ae496da6d1ed41bc3ccba649623f8e19"
        private const val MODEL_URL = "https://huggingface.co/rostrumstudios/yamnet/resolve/8a60ee8/yamnet.onnx"

        suspend fun load(context: Context): YamnetModelLoadResult = withContext(Dispatchers.IO) {
            runCatching {
                val (file, downloaded) = ensureModel(context)
                YamnetAudioEventDetector(file) to if (downloaded) {
                    "YAMNet audio-event model downloaded (16 MB) and SHA-256 verified."
                } else {
                    "YAMNet audio-event model reused from local storage."
                }
            }.fold(
                onSuccess = { YamnetModelLoadResult(it.first, it.second) },
                onFailure = {
                    val cause = generateSequence(it as Throwable?) { current -> current.cause }
                        .take(4)
                        .joinToString(" -> ") { err -> "${err.javaClass.simpleName}: ${err.message ?: "no details"}" }
                    YamnetModelLoadResult(null, "YAMNet unavailable; continuing without audio-event classification. $cause")
                }
            )
        }

        private fun ensureModel(context: Context): Pair<File, Boolean> {
            val directory = File(context.filesDir, "local_models").apply { mkdirs() }
            val model = File(directory, "yamnet.onnx")
            if (model.isFile && model.length() == MODEL_BYTES && sha256(model) == MODEL_SHA256) return model to false
            model.delete()
            val part = File(directory, "yamnet.onnx.part")
            val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "DigiClipsPro/21.6.0")
            try {
                connection.connect()
                if (connection.responseCode !in 200..299) error("YAMNet model download HTTP ${connection.responseCode}")
                BufferedInputStream(connection.inputStream).use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            total += read
                            if (total > MODEL_BYTES + 1_000_000L) error("Unexpected YAMNet model size.")
                        }
                        output.fd.sync()
                    }
                }
            } finally {
                connection.disconnect()
            }
            if (part.length() != MODEL_BYTES || sha256(part) != MODEL_SHA256) {
                part.delete()
                error("YAMNet model integrity check failed. Please retry.")
            }
            if (!part.renameTo(model)) {
                part.copyTo(model, overwrite = true)
                part.delete()
            }
            return model to true
        }

        private fun sha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    digest.update(buffer, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
