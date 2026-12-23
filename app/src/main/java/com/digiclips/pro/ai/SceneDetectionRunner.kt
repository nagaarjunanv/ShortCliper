package com.digiclips.pro.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.security.MessageDigest
import kotlin.math.abs

/** On-device scene detection plus OpenCV optical-flow signals sampled on the same frame pass. */
object SceneDetectionRunner {
    private const val MODEL_URL = "https://github.com/compilons/videosteno-models/releases/download/transnetv2-v1/transnetv2.onnx"
    private const val MODEL_SHA256 = "43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436"
    private const val MODEL_BYTES = 31_254_511L

    suspend fun detect(context: Context, uri: Uri, durationMs: Long, engine: SceneDetectionEngine, progress: (Int, Int) -> Unit): SceneDetectionResult =
        when (engine) {
            SceneDetectionEngine.PYSCENEDETECT -> detectContent(context, uri, durationMs, progress)
            SceneDetectionEngine.TRANSNETV2 -> detectTransNet(context, uri, durationMs, progress)
        }

    private suspend fun detectContent(context: Context, uri: Uri, durationMs: Long, progress: (Int, Int) -> Unit): SceneDetectionResult {
        val retriever = MediaMetadataRetriever()
        val cuts = mutableListOf<Long>()
        val motionSignals = mutableListOf<HighlightSignal>()
        val motionAnalyzer = OpenCvMotionAnalyzer()
        try {
            retriever.setDataSource(context, uri)
            val total = (durationMs / 1_500L).toInt().coerceAtMost(1200).coerceAtLeast(1)
            val stepMs = (durationMs / total).coerceAtLeast(1_500L)
            var previous: FloatArray? = null
            var lastCut = -1_000L
            for (index in 0 until total) {
                val timeMs = (index * stepMs).coerceAtMost((durationMs - 1L).coerceAtLeast(0L))
                val bitmap = frame(retriever, timeMs, 96, 54)
                if (bitmap != null) {
                    motionSignals += motionAnalyzer.analyze(bitmap, timeMs, durationMs)
                    val current = hsvGrid(bitmap)
                    previous?.let { before ->
                        if (contentScore(before, current) >= 27f && timeMs - lastCut >= 600L) {
                            cuts += timeMs
                            lastCut = timeMs
                        }
                    }
                    previous = current
                    bitmap.recycle()
                }
                if (index % 20 == 0) progress(index + 1, total)
                if (index % 80 == 0) kotlinx.coroutines.yield()
            }
            progress(total, total)
        } finally { runCatching { retriever.release() }; motionAnalyzer.close() }
        return SceneDetectionResult(SceneDetectionEngine.PYSCENEDETECT, cuts.distinct().sorted(), motionSignals = motionSignals)
    }

    private suspend fun detectTransNet(context: Context, uri: Uri, durationMs: Long, progress: (Int, Int) -> Unit): SceneDetectionResult {
        val model = ensureModel(context, progress)
        val env = OrtEnvironment.getEnvironment()
        val options = OrtSession.SessionOptions().apply { setIntraOpNumThreads(2); setInterOpNumThreads(1) }
        val session = env.createSession(model.absolutePath, options)
        val retriever = MediaMetadataRetriever()
        val cuts = mutableListOf<Long>()
        val motionSignals = mutableListOf<HighlightSignal>()
        val motionAnalyzer = OpenCvMotionAnalyzer()
        var lastMotionFrameIndex = -1
        val frameCount = (durationMs / 40L).toInt().coerceAtLeast(1)
        var windowStart = 0
        try {
            retriever.setDataSource(context, uri)
            while (windowStart < frameCount) {
                val input = ByteBuffer.allocateDirect(100 * 27 * 48 * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
                var lastBitmap: Bitmap? = null
                for (offset in 0 until 100) {
                    val frameIndex = (windowStart + offset).coerceAtMost(frameCount - 1)
                    val bitmap = frame(retriever, frameIndex * 40L, 48, 27)
                    val use = bitmap ?: lastBitmap
                    if (use != null) {
                        if (bitmap != null && frameIndex % 12 == 0 && frameIndex > lastMotionFrameIndex) {
                            motionSignals += motionAnalyzer.analyze(bitmap, frameIndex * 40L, durationMs)
                            lastMotionFrameIndex = frameIndex
                        }
                        appendRgb(use, input)
                        if (bitmap != null) {
                            lastBitmap?.recycle()
                            lastBitmap = bitmap
                        }
                    } else repeat(48 * 27) { input.put(0f); input.put(0f); input.put(0f) }
                }
                lastBitmap?.recycle()
                input.flip()
                val tensor = OnnxTensor.createTensor(env, input, longArrayOf(1, 100, 27, 48, 3))
                try {
                    val inputName = session.inputNames.firstOrNull()
                        ?: error("TransNetV2 input tensor missing")
                    val outputName = session.outputNames.firstOrNull { it.contains("single_frame_predictions") }
                        ?: session.outputNames.firstOrNull()
                        ?: error("TransNetV2 output tensor missing")
                    val result = session.run(mapOf(inputName to tensor))
                    try {
                        val outputValue = result.get(outputName).orElseThrow { IllegalStateException("TransNetV2 output tensor missing: $outputName") }
                        val values = flatten((outputValue as OnnxTensor).value)
                        require(values.isNotEmpty() && values.all { it.isFinite() && it in 0f..1f }) {
                            "TransNetV2 returned values outside its expected probability range."
                        }
                        for (i in values.indices) {
                            // The TransNetV2 single-frame head returns probabilities [0, 1].
                            val probability = values[i].toDouble()
                            val timeMs = (windowStart + i) * 40L
                            if (probability >= 0.50 && timeMs > 0L && timeMs < durationMs &&
                                (cuts.isEmpty() || timeMs - cuts.last() >= 480L)) cuts += timeMs
                        }
                    } finally { result.close() }
                } finally { tensor.close() }
                progress((windowStart + 100).coerceAtMost(frameCount), frameCount)
                windowStart += 50
                kotlinx.coroutines.yield()
            }
        } finally {
            runCatching { retriever.release() }
            motionAnalyzer.close()
            runCatching { session.close() }
            runCatching { options.close() }
        }
        return SceneDetectionResult(SceneDetectionEngine.TRANSNETV2, cuts.distinct().sorted(), motionSignals = motionSignals)
    }

    private fun ensureModel(context: Context, progress: (Int, Int) -> Unit): File {
        val directory = File(context.filesDir, "local_models").apply { mkdirs() }
        val model = File(directory, "transnetv2.onnx")
        if (model.isFile && model.length() == MODEL_BYTES && sha256(model) == MODEL_SHA256) return model
        model.delete()
        val part = File(directory, "transnetv2.onnx.part")
        val connection = URL(MODEL_URL).openConnection() as HttpURLConnection
        connection.connectTimeout = 30_000
        connection.readTimeout = 60_000
        connection.setRequestProperty("User-Agent", "DigiClipsPro/21.6.0")
        try {
            connection.connect()
            if (connection.responseCode !in 200..299) error("TransNetV2 model download HTTP ${connection.responseCode}")
            BufferedInputStream(connection.inputStream).use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        total += read
                        if (total > MODEL_BYTES + 1_000_000L) error("Unexpected TransNetV2 model size")
                        progress(total.toInt(), MODEL_BYTES.toInt())
                    }
                    output.fd.sync()
                }
            }
        } finally { connection.disconnect() }
        if (part.length() != MODEL_BYTES || sha256(part) != MODEL_SHA256) {
            part.delete()
            error("TransNetV2 model integrity check failed. Please retry.")
        }
        if (!part.renameTo(model)) { part.copyTo(model, overwrite = true); part.delete() }
        return model
    }

    private fun frame(retriever: MediaMetadataRetriever, timeMs: Long, width: Int, height: Int): Bitmap? {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1)
            retriever.getScaledFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, width, height)
        else retriever.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
        if (bitmap == null) return null
        if (bitmap.width == width && bitmap.height == height) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    private fun hsvGrid(bitmap: Bitmap): FloatArray {
        val values = FloatArray(64 * 3)
        val hsv = FloatArray(3)
        for (y in 0 until 8) for (x in 0 until 8) {
            val px = ((x + 0.5f) * bitmap.width / 8f).toInt().coerceIn(0, bitmap.width - 1)
            val py = ((y + 0.5f) * bitmap.height / 8f).toInt().coerceIn(0, bitmap.height - 1)
            android.graphics.Color.colorToHSV(bitmap.getPixel(px, py), hsv)
            val at = (y * 8 + x) * 3
            values[at] = hsv[0] / 360f
            values[at + 1] = hsv[1]
            values[at + 2] = hsv[2]
        }
        return values
    }

    private fun contentScore(a: FloatArray, b: FloatArray): Float {
        var total = 0f
        for (i in 0 until 64) {
            val at = i * 3
            val hue = abs(a[at] - b[at]).let { minOf(it, 1f - it) } * 255f
            total += (hue + abs(a[at + 1] - b[at + 1]) * 255f + abs(a[at + 2] - b[at + 2]) * 255f) / 3f
        }
        return total / 64f
    }

    private fun appendRgb(bitmap: Bitmap, output: FloatBuffer) {
        val pixels = IntArray(48 * 27)
        bitmap.getPixels(pixels, 0, 48, 0, 0, 48, 27)
        pixels.forEach { color ->
            output.put(((color shr 16) and 255).toFloat())
            output.put(((color shr 8) and 255).toFloat())
            output.put((color and 255).toFloat())
        }
    }

    private fun flatten(value: Any?): List<Float> {
        if (value == null) return emptyList()
        if (value is Number) return listOf(value.toFloat())
        if (!value.javaClass.isArray) return emptyList()
        return buildList {
            for (i in 0 until java.lang.reflect.Array.getLength(value)) addAll(flatten(java.lang.reflect.Array.get(value, i)))
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
