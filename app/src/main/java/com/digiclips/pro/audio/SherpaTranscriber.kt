package com.digiclips.pro.audio

import com.digiclips.pro.video.WordCue
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

class SherpaTranscriber(
    private val vadModelPath: String,
    private val whisperEncoderPath: String,
    private val whisperDecoderPath: String,
    private val whisperTokensPath: String
) {
    fun isReady(): Boolean = listOf(vadModelPath, whisperEncoderPath, whisperDecoderPath, whisperTokensPath)
        .all { File(it).exists() }

    fun transcribeToWordCues(samples16k: FloatArray, language: String = "en"): List<WordCue> {
        if (!isReady() || samples16k.isEmpty()) return emptyList()

        val vadConfig = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = vadModelPath,
                threshold = 0.5f,
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                maxSpeechDuration = 10.0f
            ),
            sampleRate = 16000,
            numThreads = 2,
            provider = "cpu",
            debug = false
        )
        val vad = Vad(assetManager = null, config = vadConfig)

        val whisperConfig = OfflineWhisperModelConfig(
            encoder = whisperEncoderPath,
            decoder = whisperDecoderPath,
            language = language,
            task = "transcribe",
            enableTokenTimestamps = true,
            enableSegmentTimestamps = true
        )
        val modelConfig = OfflineModelConfig(
            whisper = whisperConfig,
            tokens = whisperTokensPath,
            numThreads = 4,
            provider = "cpu",
            debug = false
        )
        val recognizer = OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(modelConfig = modelConfig)
        )

        val cues = mutableListOf<WordCue>()
        val windowSize = 512
        var offset = 0
        while (offset + windowSize <= samples16k.size) {
            vad.acceptWaveform(samples16k.copyOfRange(offset, offset + windowSize))
            offset += windowSize
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                val segStartUs = (seg.start * 1_000_000L) / 16000L
                val stream = recognizer.createStream()
                stream.acceptWaveform(seg.samples, 16000)
                recognizer.decode(stream)
                val res = recognizer.getResult(stream)
                stream.release()

                cues += groupTokensIntoCompleteWords(res.tokens, res.timestamps, segStartUs)
            }
        }
        vad.flush()
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            val segStartUs = (seg.start * 1_000_000L) / 16000L
            val stream = recognizer.createStream()
            stream.acceptWaveform(seg.samples, 16000)
            recognizer.decode(stream)
            val res = recognizer.getResult(stream)
            stream.release()
            cues += groupTokensIntoCompleteWords(res.tokens, res.timestamps, segStartUs)
        }

        vad.release()
        recognizer.release()
        return cues
    }

    /**
     * Merges subword BPE tokens into complete words so captions never highlight partial syllables.
     */
    private fun groupTokensIntoCompleteWords(
        tokens: Array<String>,
        timestamps: FloatArray,
        segmentOffsetUs: Long
    ): List<WordCue> {
        if (tokens.isEmpty() || timestamps.isEmpty()) return emptyList()
        val words = mutableListOf<WordCue>()
        val current = StringBuilder()
        var wordStartUs = segmentOffsetUs

        for (i in tokens.indices) {
            val tok = tokens[i]
            val tsUs = segmentOffsetUs + (timestamps.getOrElse(i) { 0f } * 1_000_000f).toLong()
            val startsNewWord = tok.startsWith(" ") || current.isEmpty()
            if (startsNewWord && current.isNotEmpty()) {
                words += WordCue(current.toString().trim(), wordStartUs, tsUs.coerceAtLeast(wordStartUs + 120_000L))
                current.clear()
                wordStartUs = tsUs
            } else if (current.isEmpty()) {
                wordStartUs = tsUs
            }
            current.append(tok)
        }
        if (current.isNotBlank()) {
            val lastUs = segmentOffsetUs + ((timestamps.lastOrNull() ?: 0f) * 1_000_000f).toLong() + 300_000L
            words += WordCue(current.toString().trim(), wordStartUs, lastUs.coerceAtLeast(wordStartUs + 150_000L))
        }
        return words
    }
}
