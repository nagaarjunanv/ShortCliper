package com.digiclips.pro.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.min

object AudioDecoder {
    /**
     * Decodes [startMs, endMs] of a video/audio Uri into 16 kHz mono FloatArray PCM for Silero VAD & Whisper.
     */
    fun decodeTo16kMonoFloat(
        context: Context,
        uri: Uri,
        startMs: Long = 0L,
        endMs: Long = Long.MAX_VALUE
    ): FloatArray {
        val extractor = MediaExtractor()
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
            extractor.release()
            return FloatArray(0)
        }

        extractor.selectTrack(audioTrack)
        if (startMs > 0L) {
            extractor.seekTo(startMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        }

        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        val rawSamples = ArrayList<Float>(16000 * 30)
        val bufferInfo = MediaCodec.BufferInfo()
        var sawInputEOS = false
        var sawOutputEOS = false

        while (!sawOutputEOS) {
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
                    outBuf.order(ByteOrder.LITTLE_ENDIAN)
                    val shortCount = bufferInfo.size / 2
                    val step = channels.coerceAtLeast(1)
                    var i = 0
                    while (i + step - 1 < shortCount) {
                        var sum = 0f
                        for (c in 0 until step) {
                            sum += outBuf.short / 32768.0f
                        }
                        rawSamples.add(sum / step)
                        i += step
                    }
                }
                codec.releaseOutputBuffer(outIdx, false)
                if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                    sawOutputEOS = true
                }
            }
        }

        codec.stop()
        codec.release()
        extractor.release()

        if (srcSampleRate == 16000 || rawSamples.isEmpty()) {
            return rawSamples.toFloatArray()
        }

        // Fast linear resample to 16 kHz
        val ratio = srcSampleRate.toDouble() / 16000.0
        val outLen = (rawSamples.size / ratio).toInt().coerceAtLeast(1)
        return FloatArray(outLen) { idx ->
            val srcPos = idx * ratio
            val i0 = min(srcPos.toInt(), rawSamples.size - 1)
            rawSamples[i0]
        }
    }
}
