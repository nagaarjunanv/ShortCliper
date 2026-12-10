package com.digiclips.pro.video

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/** Muxes the recovered downloader's selected video/audio fragments into one seekable MP4.
 * Timestamps are rebased to the earliest retained sample so the clip remains locally timed.
 */
object SelectiveWindowMuxer {
    data class Result(val file: File, val videoStartOffsetMs: Long)

    fun mux(videoFile: File, audioFile: File?, outputFile: File,
            videoTrimStartMs: Long = 0L, audioTrimStartMs: Long = 0L): Result {
        require(videoFile.exists() && videoFile.length() > 30_000L) { "Selected video window is missing or too small." }
        if (audioFile == null || !audioFile.exists() || audioFile.length() < 5_000L) return Result(videoFile, 0L)

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)
            val vTrack = findTrack(videoExtractor, "video/")
                ?: throw IllegalStateException("Selected window has no video track.")
            val aTrack = findTrack(audioExtractor, "audio/")
                ?: throw IllegalStateException("Selected window has no audio track.")
            val vFormat = videoExtractor.getTrackFormat(vTrack)
            val aFormat = audioExtractor.getTrackFormat(aTrack)
            videoExtractor.selectTrack(vTrack)
            audioExtractor.selectTrack(aTrack)
            val vTrimUs = videoTrimStartMs.coerceAtLeast(0L) * 1000L
            val aTrimUs = audioTrimStartMs.coerceAtLeast(0L) * 1000L
            videoExtractor.seekTo(vTrimUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            audioExtractor.seekTo(aTrimUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            val vFirst = firstSampleAtOrAfter(videoExtractor, vTrimUs)
                ?: throw IllegalStateException("Selected video fragment contains no retained samples.")
            val aFirst = firstSampleAtOrAfter(audioExtractor, aTrimUs)
                ?: throw IllegalStateException("Selected audio fragment contains no retained samples.")
            val baseUs = minOf(vFirst, aFirst)
            val videoStartOffsetMs = (((vFirst ?: baseUs) - baseUs).coerceAtLeast(0L) / 1000L)
            videoExtractor.seekTo(vTrimUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            audioExtractor.seekTo(aTrimUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

            outputFile.parentFile?.mkdirs()
            outputFile.delete()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val outV = muxer.addTrack(vFormat)
            val outA = muxer.addTrack(aFormat)
            val rotation = if (vFormat.containsKey(MediaFormat.KEY_ROTATION)) vFormat.getInteger(MediaFormat.KEY_ROTATION) else 0
            if (rotation != 0) muxer.setOrientationHint(rotation)
            muxer.start()
            copyTrack(muxer, videoExtractor, outV, vTrimUs, baseUs)
            copyTrack(muxer, audioExtractor, outA, aTrimUs, baseUs)
            muxer.stop()
            require(outputFile.exists() && outputFile.length() > 30_000L) { "Muxed selected window is incomplete." }
            return Result(outputFile, videoStartOffsetMs)
        } catch (t: Throwable) {
            outputFile.delete()
            throw t
        } finally {
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun findTrack(extractor: MediaExtractor, prefix: String): Int? {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(prefix)) return i
        }
        return null
    }

    private fun firstSampleAtOrAfter(extractor: MediaExtractor, trimUs: Long): Long? {
        while (true) {
            val time = extractor.sampleTime
            if (time < 0L) return null
            if (time >= trimUs) return time
            if (!extractor.advance()) return null
        }
    }

    private fun copyTrack(muxer: MediaMuxer, extractor: MediaExtractor, outputTrack: Int, trimUs: Long, baseUs: Long) {
        val buffer = ByteBuffer.allocate(2 * 1024 * 1024)
        val info = android.media.MediaCodec.BufferInfo()
        while (true) {
            val sampleTime = extractor.sampleTime
            if (sampleTime < 0L) break
            if (sampleTime >= trimUs) {
                buffer.clear()
                val size = extractor.readSampleData(buffer, 0)
                if (size <= 0) break
                info.set(0, size, (sampleTime - baseUs).coerceAtLeast(0L), extractor.sampleFlags)
                muxer.writeSampleData(outputTrack, buffer, info)
            }
            if (!extractor.advance()) break
        }
    }

}
