package com.digiclips.pro.ai

import android.graphics.Bitmap
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.Video
import kotlin.math.sqrt

/**
 * OpenCV is packaged in the APK. Initialize its native runtime once per process; it is not a
 * separately downloaded model. All analyzers share this initialization result.
 */
private object OpenCvRuntime {
    val available: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
    }
}

/**
 * Low-resolution Farneback optical flow. Separates local movement from the average frame-wide
 * vector so camera pans are not mistaken for subject action. This is motion analysis, not semantic
 * action recognition.
 */
class OpenCvMotionAnalyzer : AutoCloseable {
    private var previousGray: Mat? = null
    private var previousTimeMs = -1L
    private val available = OpenCvRuntime.available
    val isAvailable: Boolean get() = available

    fun analyze(bitmap: Bitmap, timeMs: Long, durationMs: Long): List<HighlightSignal> {
        if (!available || bitmap.isRecycled || timeMs < 0L) return emptyList()
        val rgba = Mat()
        val gray = Mat()
        val small = Mat()
        try {
            Utils.bitmapToMat(bitmap, rgba)
            Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
            Imgproc.resize(gray, small, Size(160.0, 90.0), 0.0, 0.0, Imgproc.INTER_AREA)
        } catch (_: Throwable) {
            rgba.release(); gray.release(); small.release()
            return emptyList()
        } finally {
            rgba.release(); gray.release()
        }

        val previous = previousGray
        val fromMs = previousTimeMs
        val signals = mutableListOf<HighlightSignal>()
        if (previous != null && fromMs >= 0L && timeMs > fromMs) {
            val diff = Mat()
            val flow = Mat()
            val channels = ArrayList<Mat>(2)
            val centeredX = Mat()
            val centeredY = Mat()
            val magnitude = Mat()
            try {
                Core.absdiff(previous, small, diff)
                val frameDelta = Core.mean(diff).`val`[0]
                if (frameDelta < 42.0) {
                    Video.calcOpticalFlowFarneback(previous, small, flow, 0.5, 3, 15, 2, 5, 1.1, 0)
                    Core.split(flow, channels)
                    if (channels.size >= 2) {
                        val meanX = Core.mean(channels[0]).`val`[0]
                        val meanY = Core.mean(channels[1]).`val`[0]
                        Core.subtract(channels[0], Scalar(meanX), centeredX)
                        Core.subtract(channels[1], Scalar(meanY), centeredY)
                        Core.magnitude(centeredX, centeredY, magnitude)
                        val local = Core.mean(magnitude).`val`[0]
                        val global = sqrt(meanX * meanX + meanY * meanY)
                        val localStrength = ((local - 0.12) / 3.8).toFloat().coerceIn(0f, 1f)
                        val globalStrength = (global / 7.0).toFloat().coerceIn(0f, 1f)
                        if (localStrength >= 0.10f) signals += HighlightSignal(fromMs, timeMs.coerceAtMost(durationMs), "visual_motion", localStrength, 0.72f)
                        if (globalStrength >= 0.12f) signals += HighlightSignal(fromMs, timeMs.coerceAtMost(durationMs), "camera_motion", globalStrength, 0.65f)
                    }
                }
            } catch (_: Throwable) {
                // OpenCV is optional; other analysis signals remain usable.
            } finally {
                diff.release(); flow.release(); channels.forEach { it.release() }
                centeredX.release(); centeredY.release(); magnitude.release(); previous.release()
            }
        } else {
            previous?.release()
        }
        previousGray = small
        previousTimeMs = timeMs
        return signals
    }

    override fun close() {
        runCatching { previousGray?.release() }
        previousGray = null
        previousTimeMs = -1L
    }
}
