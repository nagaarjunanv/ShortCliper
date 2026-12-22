package com.digiclips.pro.ai

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class OpenCvMotionScanResult(
    val engineAvailable: Boolean,
    val sampledFrames: Int,
    val signals: List<HighlightSignal>
)

/** Motion-only visual validation for selected VOD windows; does not rerun scene detection. */
object OpenCvVideoMotionScanner {
    suspend fun scan(file: File, startMs: Long, endMs: Long, sampleCount: Int = 16): OpenCvMotionScanResult =
        withContext(Dispatchers.IO) {
            if (!file.isFile || endMs <= startMs) return@withContext OpenCvMotionScanResult(false, 0, emptyList())
            val retriever = MediaMetadataRetriever()
            val analyzer = OpenCvMotionAnalyzer()
            val output = mutableListOf<HighlightSignal>()
            var sampled = 0
            val available = analyzer.isAvailable
            try {
                if (!available) return@withContext OpenCvMotionScanResult(false, 0, emptyList())
                retriever.setDataSource(file.absolutePath)
                val count = sampleCount.coerceIn(4, 24)
                val span = endMs - startMs
                for (i in 0 until count) {
                    val at = (startMs + (span * i / (count - 1).coerceAtLeast(1)))
                        .coerceAtMost((endMs - 1L).coerceAtLeast(startMs))
                    val bitmap: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(at * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST, 320, 180)
                    } else retriever.getFrameAtTime(at * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                    if (bitmap != null) {
                        sampled++
                        output += analyzer.analyze(bitmap, at, endMs)
                        bitmap.recycle()
                    }
                    if (i % 4 == 0) kotlinx.coroutines.yield()
                }
            } catch (_: Throwable) {
                // A failed optional visual pass must never discard the transcript-selected clip.
            } finally {
                analyzer.close()
                runCatching { retriever.release() }
            }
            OpenCvMotionScanResult(available, sampled, output)
        }
}
