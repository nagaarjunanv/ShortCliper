package com.digiclips.pro.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.tensorflow.lite.Interpreter
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

data class YamnetModelLoadResult(
    val detector: YamnetAudioEventDetector?,
    val message: String
)

/**
 * Optional on-device YAMNet audio-event analysis using Google's mobile TFLite model.
 *
 * This deliberately does not use ONNX Runtime: Sherpa-ONNX owns its own native ORT
 * runtime, and loading a second ORT JNI/runtime pair caused Android linker symbol clashes.
 * Input is mono 16 kHz float PCM; one fixed 0.975 s frame produces 521 AudioSet scores.
 */
class YamnetAudioEventDetector private constructor(modelFile: File) : AutoCloseable {
    private val interpreter: Interpreter = Interpreter(
        modelFile,
        Interpreter.Options().setNumThreads(2)
    )

    private val inputIndex = 0
    private val outputIndex = 0
    private val inputShape = interpreter.getInputTensor(inputIndex).shape()
    private val outputShape = interpreter.getOutputTensor(outputIndex).shape()

    init {
        require(inputShape.contentEquals(intArrayOf(WINDOW_SAMPLES))) {
            "Unsupported YAMNet TFLite input shape: ${inputShape.contentToString()}"
        }
        require(outputShape.contentEquals(intArrayOf(1, CLASS_COUNT))) {
            "Unsupported YAMNet TFLite output shape: ${outputShape.contentToString()}"
        }
    }

    private val inputBuffer = ByteBuffer.allocateDirect(WINDOW_SAMPLES * Float.SIZE_BYTES)
        .order(ByteOrder.nativeOrder())
    private val output = Array(1) { FloatArray(CLASS_COUNT) }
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
                // Sparse cadence is retained to limit CPU use on mobile devices.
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
        inputBuffer.clear()
        for (sample in window) inputBuffer.putFloat(sample)
        inputBuffer.rewind()
        try {
            interpreter.run(inputBuffer, output)
            signals += YamnetSignalMapper.map(output[0], windowStartSample)
        } catch (_: Throwable) {
            // A failed window must not abort the user's video pipeline.
        }
    }

    override fun close() {
        runCatching { interpreter.close() }
    }

    companion object {
        private const val WINDOW_SAMPLES = 15_600
        private const val CLASS_COUNT = 521
        private const val INFERENCE_STRIDE = 2
        private const val HOP_SAMPLES = WINDOW_SAMPLES
        private const val MODEL_BYTES = 4_126_810L
        private const val MODEL_SHA256 = "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"
        private const val MODEL_URL = "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/latest/yamnet.tflite"

        suspend fun load(context: Context): YamnetModelLoadResult = withContext(Dispatchers.IO) {
            runCatching {
                val (file, downloaded) = ensureModel(context)
                YamnetAudioEventDetector(file) to if (downloaded) {
                    "YAMNet TFLite model downloaded (4.1 MB) and SHA-256 verified."
                } else {
                    "YAMNet TFLite model reused from local storage."
                }
            }.fold(
                onSuccess = { YamnetModelLoadResult(it.first, it.second) },
                onFailure = {
                    val cause = generateSequence(it as Throwable?) { current -> current.cause }
                        .take(4)
                        .joinToString(" -> ") { err ->
                            "${err.javaClass.simpleName}: ${err.message ?: "no details"}"
                        }
                    YamnetModelLoadResult(null, "YAMNet unavailable; continuing without audio-event classification. $cause")
                }
            )
        }

        private fun ensureModel(context: Context): Pair<File, Boolean> {
            val directory = File(context.filesDir, "local_models").apply { mkdirs() }
            val model = File(directory, "yamnet.tflite")
            if (model.isFile && model.length() == MODEL_BYTES && sha256(model) == MODEL_SHA256) {
                return model to false
            }
            model.delete()
            val part = File(directory, "yamnet.tflite.part")
            val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 30_000
            connection.readTimeout = 120_000
            connection.setRequestProperty("User-Agent", "DigiClipsPro/21.6.2")
            try {
                connection.connect()
                if (connection.responseCode !in 200..299) {
                    error("YAMNet model download HTTP ${connection.responseCode}")
                }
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
