package com.digiclips.pro.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

object AudioDecoder {
    /**
     * Decodes [startMs, endMs] of a video/audio Uri into 16 kHz mono FloatArray PCM
     * using zero-boxing primitive streaming (uses ~32 KB/sec instead of 1 MB/sec ArrayList<Float>).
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
        val srcSampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
        val resampleStep = srcSampleRate.toDouble() / 16000.0
        var resamplePos = 0.0
        var frameIdx = 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        // Store 16 kHz mono 16-bit PCM shorts in primitive ByteArrayOutputStream (zero boxing!)
        val pcm16kBytes = ByteArrayOutputStream(16000 * 2 * 30)
        val shortBytes = ByteArray(2)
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
                        val monoShort = (sum / channels).toShort()
                        if (frameIdx.toDouble() >= resamplePos) {
                            val v = monoShort.toInt()
                            shortBytes[0] = (v and 0xFF).toByte()
                            shortBytes[1] = ((v ushr 8) and 0xFF).toByte()
                            pcm16kBytes.write(shortBytes, 0, 2)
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

        codec.stop()
        codec.release()
        extractor.release()

        val raw = pcm16kBytes.toByteArray()
        val sampleCount = raw.size / 2
        val bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        return FloatArray(sampleCount) { bb.short / 32768.0f }
    }
}
