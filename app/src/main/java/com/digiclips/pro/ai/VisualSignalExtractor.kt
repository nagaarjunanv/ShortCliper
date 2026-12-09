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

data class FaceSample(
    val timeMs: Long,
    /** Normalized horizontal center of the primary face in 0..1. */
    val centerX: Float,
    /** Normalized vertical center of the primary face in 0..1. */
    val centerY: Float,
    val smileProbability: Float
)

data class VisualAnalysisResult(
    val signals: List<HighlightSignal>,
    val faceSamples: List<FaceSample>,
    val sampledFrameCount: Int
)

/**
 * Lightweight on-device visual signal extractor using MediaMetadataRetriever + ML Kit Face Detection.
 * Samples bounded thumbnails across the video (no full-resolution frame buffering) to produce
 * scene-cut/motion deltas, face presence/reaction signals, and normalized face coordinates for FACE_TRACK.
 */
object VisualSignalExtractor {
    suspend fun analyze(
        context: Context,
        sourceUri: Uri,
        durationMs: Long,
        maxSamples: Int = 24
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
        var sampledCount = 0
        try {
            retriever.setDataSource(context, sourceUri)
            val count = maxSamples.coerceIn(4, 30)
            val stepMs = (durationMs / count).coerceAtLeast(2_000L)
            var prevLuma: IntArray? = null
            var t = 500L
            while (t < durationMs && sampledCount < count) {
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 320, 180)
                } else {
                    retriever.getFrameAtTime(t * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (bmp != null) {
                    sampledCount++
                    val luma = compute64Luma(bmp)
                    prevLuma?.let { prev ->
                        val delta = meanAbsDiff(prev, luma) / 255f
                        if (delta >= 0.14f) {
                            signals += HighlightSignal(
                                startMs = (t - stepMs / 2L).coerceAtLeast(0L),
                                endMs = (t + stepMs / 2L).coerceAtMost(durationMs),
                                kind = "visual_motion",
                                strength = (delta * 2.4f).coerceIn(0.25f, 1f),
                                confidence = 0.78f
                            )
                        }
                    }
                    prevLuma = luma

                    val detected = detectFacesSuspend(detector, bmp)
                    val primary = detected.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
                    if (primary != null && bmp.width > 0 && bmp.height > 0) {
                        val cx = (primary.boundingBox.centerX().toFloat() / bmp.width.toFloat()).coerceIn(0f, 1f)
                        val cy = (primary.boundingBox.centerY().toFloat() / bmp.height.toFloat()).coerceIn(0f, 1f)
                        val smile = (primary.smilingProbability ?: 0f).coerceIn(0f, 1f)
                        facesOut += FaceSample(t, cx, cy, smile)
                        val reactionStrength = (0.45f + smile * 0.55f).coerceIn(0f, 1f)
                        signals += HighlightSignal(
                            startMs = (t - stepMs / 2L).coerceAtLeast(0L),
                            endMs = (t + stepMs / 2L).coerceAtMost(durationMs),
                            kind = "face_reaction",
                            strength = reactionStrength,
                            confidence = 0.82f
                        )
                    }
                    bmp.recycle()
                }
                t += stepMs
            }
        } catch (_: Throwable) {
            // Return whatever signals were safely extracted so audio/transcript pipeline never aborts.
        } finally {
            runCatching { retriever.release() }
            runCatching { detector.close() }
        }
        VisualAnalysisResult(signals, facesOut, sampledCount)
    }

    /** Extracts one JPEG snapshot per candidate window for multimodal models (e.g. Gemma 4 E2B). */
    suspend fun extractCandidateKeyframes(
        context: Context,
        sourceUri: Uri,
        windows: Map<String, Pair<Long, Long>>,
        cacheDir: File
    ): Map<String, String> = withContext(Dispatchers.IO) {
        if (windows.isEmpty()) return@withContext emptyMap()
        val out = mutableMapOf<String, String>()
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, sourceUri)
            windows.forEach { (id, range) ->
                val midMs = (range.first + range.second) / 2L
                val bmp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(midMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 512, 512)
                } else {
                    retriever.getFrameAtTime(midMs * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
                if (bmp != null) {
                    val f = File(cacheDir, "cand_frame_$id.jpg")
                    FileOutputStream(f).use { fos -> bmp.compress(Bitmap.CompressFormat.JPEG, 82, fos) }
                    bmp.recycle()
                    out[id] = f.absolutePath
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { retriever.release() }
        }
        out
    }

    /** Estimates the median horizontal face center inside [startMs..endMs] for FACE_TRACK. */
    fun estimateFaceCenterX(samples: List<FaceSample>, startMs: Long, endMs: Long): Float? {
        val inRange = samples.filter { it.timeMs in startMs..endMs }
        if (inRange.isEmpty()) return null
        val sorted = inRange.map { it.centerX }.sorted()
        return sorted[sorted.size / 2].coerceIn(0.15f, 0.85f)
    }

    private suspend fun detectFacesSuspend(
        detector: com.google.mlkit.vision.face.FaceDetector,
        bitmap: Bitmap
    ): List<com.google.mlkit.vision.face.Face> = suspendCancellableCoroutine { cont ->
        detector.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { faces -> if (cont.isActive) cont.resume(faces) }
            .addOnFailureListener { if (cont.isActive) cont.resume(emptyList()) }
    }

    private fun compute64Luma(bmp: Bitmap): IntArray {
        val w = bmp.width.coerceAtLeast(1)
        val h = bmp.height.coerceAtLeast(1)
        val grid = IntArray(64)
        for (gy in 0 until 8) {
            val py = ((gy + 0.5f) * h / 8f).toInt().coerceIn(0, h - 1)
            for (gx in 0 until 8) {
                val px = ((gx + 0.5f) * w / 8f).toInt().coerceIn(0, w - 1)
                val c = bmp.getPixel(px, py)
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                grid[gy * 8 + gx] = (r * 30 + g * 59 + b * 11) / 100
            }
        }
        return grid
    }

    private fun meanAbsDiff(a: IntArray, b: IntArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var sum = 0L
        for (i in a.indices) sum += abs(a[i] - b[i])
        return sum.toFloat() / a.size.toFloat()
    }
}
