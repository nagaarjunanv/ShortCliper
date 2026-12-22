package com.digiclips.pro.ai

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import kotlin.coroutines.resume
import kotlin.math.abs

data class FaceSample(val timeMs: Long, val centerX: Float, val centerY: Float, val smileProbability: Float)
data class VisualAnalysisResult(
    val signals: List<HighlightSignal>,
    val faceSamples: List<FaceSample>,
    val sampledFrameCount: Int,
    val sceneCutCount: Int = 0,
    val sceneEngineUsed: String = SceneDetectionEngine.PYSCENEDETECT.name,
    val sceneEngineMessage: String = ""
)

/** Frame sampling for optical flow, sparse face tracking and scene boundaries. */
object VisualSignalExtractor {
    suspend fun analyze(
        context: Context,
        sourceUri: Uri,
        durationMs: Long,
        maxSamples: Int = 240,
        sceneEngineName: String = SceneDetectionEngine.PYSCENEDETECT.name,
        onSceneProgress: (Int, Int) -> Unit = { _, _ -> }
    ): VisualAnalysisResult = withContext(Dispatchers.IO) {
        if (durationMs <= 1_000L) return@withContext VisualAnalysisResult(emptyList(), emptyList(), 0)
        val signals = mutableListOf<HighlightSignal>()
        val facesOut = mutableListOf<FaceSample>()
        val detector = FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
                .build()
        )
        val retriever = MediaMetadataRetriever()
        val motionAnalyzer = OpenCvMotionAnalyzer()
        var sampledCount = 0
        var previousLuma: IntArray? = null
        var previousTimeMs = -1L
        var previousSmile: Float? = null
        try {
            retriever.setDataSource(context, sourceUri)
            val count = maxSamples.coerceIn(4, 360)
            val stepMs = (durationMs / count).coerceAtLeast(1_000L)
            val faceStride = (count / 36).coerceAtLeast(1)
            var timeMs = 0L
            while (timeMs < durationMs && sampledCount < count) {
                val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 320, 180)
                } else retriever.getFrameAtTime(timeMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bitmap != null) {
                    sampledCount++
                    val cvSignals = motionAnalyzer.analyze(bitmap, timeMs, durationMs)
                    if (cvSignals.isNotEmpty()) signals += cvSignals
                    val luma = compute64Luma(bitmap)
                    val prior = previousLuma
                    if (cvSignals.isEmpty() && prior != null && previousTimeMs >= 0L) {
                        val delta = meanAbsDiff(prior, luma)
                        if (delta >= 7.5f && delta < 38f) signals += HighlightSignal(
                            previousTimeMs, timeMs.coerceAtMost(durationMs), "visual_motion",
                            ((delta - 7.5f) / 42f).coerceIn(0f, 1f), 0.42f
                        )
                    }
                    previousLuma = luma
                    previousTimeMs = timeMs

                    if (sampledCount == 1 || sampledCount % faceStride == 0 || sampledCount == count) {
                        val faces = detectFacesSuspend(detector, bitmap)
                        val primary = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                        if (primary != null && bitmap.width > 0 && bitmap.height > 0) {
                            val centerX = (primary.boundingBox.centerX().toFloat() / bitmap.width).coerceIn(0f, 1f)
                            val centerY = (primary.boundingBox.centerY().toFloat() / bitmap.height).coerceIn(0f, 1f)
                            val smile = faces.maxOfOrNull { (it.smilingProbability ?: 0f).coerceIn(0f, 1f) } ?: 0f
                            val area = (primary.boundingBox.width().toFloat() * primary.boundingBox.height() /
                                (bitmap.width.toFloat() * bitmap.height.toFloat())).coerceIn(0f, 1f)
                            facesOut += FaceSample(timeMs, centerX, centerY, smile)
                            val span = (stepMs * faceStride / 2L).coerceAtLeast(700L)
                            signals += HighlightSignal(
                                (timeMs - span).coerceAtLeast(0L), (timeMs + span).coerceAtMost(durationMs),
                                "face_presence", (0.25f + area * 2f + if (faces.size >= 2) 0.12f else 0f).coerceIn(0f, 1f), 0.70f
                            )
                            if (smile >= 0.60f) signals += HighlightSignal(
                                (timeMs - span).coerceAtLeast(0L), (timeMs + span).coerceAtMost(durationMs),
                                "smile_cue", smile, 0.55f
                            )
                            val oldSmile = previousSmile
                            if (oldSmile != null && smile >= 0.45f && abs(smile - oldSmile) >= 0.25f) {
                                signals += HighlightSignal(
                                    (timeMs - span).coerceAtLeast(0L), (timeMs + span).coerceAtMost(durationMs),
                                    "smile_change", abs(smile - oldSmile).coerceIn(0f, 1f), 0.48f
                                )
                            }
                            previousSmile = smile
                        }
                    }
                    bitmap.recycle()
                }
                timeMs += stepMs
            }
        } catch (_: Throwable) {
            // Optional visual analysis must not abort the complete long-to-short job.
        } finally {
            motionAnalyzer.close()
            runCatching { retriever.release() }
            runCatching { detector.close() }
        }

        val selectedEngine = runCatching { SceneDetectionEngine.valueOf(sceneEngineName) }
            .getOrDefault(SceneDetectionEngine.PYSCENEDETECT)
        val sceneResult = runCatching {
            SceneDetectionRunner.detect(context, sourceUri, durationMs, selectedEngine, onSceneProgress)
        }.getOrElse { error ->
            if (selectedEngine == SceneDetectionEngine.TRANSNETV2) {
                SceneDetectionRunner.detect(context, sourceUri, durationMs, SceneDetectionEngine.PYSCENEDETECT, onSceneProgress)
                    .copy(message = "TransNetV2 failed; PySceneDetect fallback used: ${error.message}")
            } else throw error
        }
        signals += sceneResult.boundariesMs.map { cut ->
            HighlightSignal((cut - 900L).coerceAtLeast(0L), (cut + 900L).coerceAtMost(durationMs),
                "scene_cut", 0.62f, if (sceneResult.engineUsed == SceneDetectionEngine.TRANSNETV2) 0.92f else 0.78f)
        }
        VisualAnalysisResult(signals, facesOut, sampledCount, sceneResult.boundariesMs.size,
            sceneResult.engineUsed.name, sceneResult.message)
    }

    suspend fun extractCandidateKeyframes(
        context: Context, sourceUri: Uri, windows: Map<String, Pair<Long, Long>>, cacheDir: File
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (windows.isEmpty()) return@withContext emptyMap()
        val out = mutableMapOf<String, String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, sourceUri)
            windows.forEach { (id, range) ->
                val midMs = (range.first + range.second) / 2L
                val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(midMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST, 512, 512)
                } else retriever.getFrameAtTime(midMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST)
                if (bitmap != null) {
                    val file = File(cacheDir, "cand_frame_$id.jpg")
                    FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                    bitmap.recycle()
                    out[id] = file.absolutePath
                }
            }
        } catch (_: Throwable) {
        } finally { runCatching { retriever.release() } }
        out
    }

    fun estimateFaceCenterX(samples: List<FaceSample>, startMs: Long, endMs: Long): Float? {
        val inRange = samples.filter { it.timeMs in startMs..endMs }
        if (inRange.isEmpty()) return null
        val sorted = inRange.map { it.centerX }.sorted()
        return sorted[sorted.size / 2].coerceIn(0.15f, 0.85f)
    }

    private suspend fun detectFacesSuspend(
        detector: com.google.mlkit.vision.face.FaceDetector, bitmap: Bitmap
    ): List<com.google.mlkit.vision.face.Face> = suspendCancellableCoroutine { cont ->
        detector.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
            .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
    }

    private fun compute64Luma(bitmap: Bitmap): IntArray {
        val w = bitmap.width.coerceAtLeast(1); val h = bitmap.height.coerceAtLeast(1)
        val grid = IntArray(64)
        for (gy in 0 until 8) for (gx in 0 until 8) {
            val x = ((gx + 0.5f) * w / 8f).toInt().coerceIn(0, w - 1)
            val y = ((gy + 0.5f) * h / 8f).toInt().coerceIn(0, h - 1)
            val color = bitmap.getPixel(x, y)
            grid[gy * 8 + gx] = (((color shr 16) and 255) * 30 + ((color shr 8) and 255) * 59 + (color and 255) * 11) / 100
        }
        return grid
    }

    private fun meanAbsDiff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sum = 0L
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum.toFloat() / a.size
    }
}
