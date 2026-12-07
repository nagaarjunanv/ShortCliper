package com.digiclips.pro.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

data class AudioEnergySummary(
    val binDurationSec: Int,
    val binRmsValues: FloatArray,
    val totalDecodedSec: Int
)

object AudioDecoder {
    /**
     * Streams ANY duration video/audio into bounded 16 kHz mono FloatArray chunks (default 60s = ~3.8 MB)
     * without retaining full-video PCM in memory, and guarantees MediaCodec/MediaExtractor cleanup.
     */
    fun stream16kMonoChunks(
        context: Context,
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE,
        chunkDurationSec: Int = 60,
        shouldCancel: () -> Boolean = { false },
        onChunk: (chunkStartSample: Long, pcm16kChunk: FloatArray) -> Unit
    ): AudioEnergySummary {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        val binRms = ArrayList<Float>(128)
        val binDurationSec = 5
        val binSampleTarget = 16000 * binDurationSec
        var binSumSq = 0.0
        var binSampleCount = 0
        var totalSamplesEmitted = 0L

        try {
            extractor.setDataSource(context, uri, null)
            var audioTrack = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrack = i
                    format = f
                    break
                }
            }
            if (audioTrack == -1 || format == null) {
                return AudioEnergySummary(binDurationSec, FloatArray(0), 0)
            }

            extractor.selectTrack(audioTrack)
            if (startMs > 0L) {
                extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
            }

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val resampleStep = srcSampleRate.toDouble() / 16000.0
            var resamplePos = 0.0
            var frameIdx = 0L

            codec = MediaCodec.createDecoderByType(mime).apply {
                configure(format, null, null, 0)
                start()
            }

            val chunkSampleLimit = (16000 * chunkDurationSec).coerceAtLeast(16000)
            val chunkBuffer = FloatArray(chunkSampleLimit)
            var chunkFill = 0
            var currentChunkStartSample = (startMs * 16L).coerceAtLeast(0L)

            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEOS = false
            var sawOutputEOS = false

            while (!sawOutputEOS && !shouldCancel()) {
                if (!sawInputEOS) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(inBuf, 0)
                        val sampleTimeUs = extractor.sampleTime
                        if (sampleSize < 0 || (endMs != Long.MAX_VALUE && sampleTimeUs > endMs * 1000L)) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            sawInputEOS = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, sampleTimeUs, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 10_000)
                if (outIdx >= 0) {
                    val outBuf = codec.getOutputBuffer(outIdx)!!
                    if (bufferInfo.size > 0) {
                        outBuf.position(bufferInfo.offset)
                        outBuf.limit(bufferInfo.offset + bufferInfo.size)
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val totalShorts = bufferInfo.size / 2
                        var i = 0
                        while (i + channels - 1 < totalShorts) {
                            var sum = 0
                            for (c in 0 until channels) {
                                sum += outBuf.short.toInt()
                            }
                            val monoFloat = (sum / channels) / 32768.0f
                            if (frameIdx.toDouble() >= resamplePos) {
                                chunkBuffer[chunkFill++] = monoFloat
                                binSumSq += monoFloat.toDouble() * monoFloat.toDouble()
                                binSampleCount++
                                totalSamplesEmitted++

                                if (binSampleCount >= binSampleTarget) {
                                    binRms.add(sqrt(binSumSq / binSampleCount).toFloat())
                                    binSumSq = 0.0
                                    binSampleCount = 0
                                }

                                if (chunkFill >= chunkSampleLimit) {
                                    onChunk(currentChunkStartSample, chunkBuffer.copyOf(chunkFill))
                                    currentChunkStartSample += chunkFill
                                    chunkFill = 0
                                }
                                resamplePos += resampleStep
                            }
                            frameIdx++
                            i += channels
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        sawOutputEOS = true
                    }
                }
            }

            if (chunkFill > 0 && !shouldCancel()) {
                onChunk(currentChunkStartSample, chunkBuffer.copyOf(chunkFill))
            }
            if (binSampleCount > 0) {
                binRms.add(sqrt(binSumSq / binSampleCount).toFloat())
            }
            return AudioEnergySummary(binDurationSec, binRms.toFloatArray(), (totalSamplesEmitted / 16000L).toInt())
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    /**
     * Convenience helper for short clip re-transcription inside Clip Studio Editor.
     */
    fun decodeTo16kMonoFloat(
        context: Context,
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE
    ): FloatArray {
        val bytes = ByteArrayOutputStream()
        val sb = ByteArray(2)
        stream16kMonoChunks(context, uri, startMs, endMs, chunkDurationSec = 60) { _, chunk ->
            for (f in chunk) {
                val s = (f * 32767f).toInt().coerceIn(-32768, 32767)
                sb[0] = (s and 0xFF).toByte()
                sb[1] = ((s ushr 8) and 0xFF).toByte()
                bytes.write(sb, 0, 2)
            }
        }
        val raw = bytes.toByteArray()
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(raw.size / 2) { bb.short / 32768.0f }
    }
}
