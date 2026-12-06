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
                threshold = 0.35f,
                minSilenceDuration = 0.25f,
                minSpeechDuration = 0.20f,
                windowSize = 512,
                maxSpeechDuration = 12.0f
            ),
            sampleRate = 16000,
            numThreads = 2,
            provider = "cpu",
            debug = false
        )
        val vad = Vad(assetManager = null, config = vadConfig)

        val whisperLang = if (language.isBlank() || language == "ta" || language == "hi") "en" else language
        val whisperConfig = OfflineWhisperModelConfig(
            encoder = whisperEncoderPath,
            decoder = whisperDecoderPath,
            language = whisperLang,
            task = "transcribe"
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
                cues += decodeSegmentToWords(recognizer, seg.samples, seg.start)
            }
        }
        vad.flush()
        while (!vad.empty()) {
            val seg = vad.front()
            vad.pop()
            cues += decodeSegmentToWords(recognizer, seg.samples, seg.start)
        }

        // Fallback: if VAD threshold filtered everything (e.g. noisy/music clip), decode 15s chunks directly
        if (cues.isEmpty()) {
            val chunkSamples = 16000 * 15
            var pos = 0
            while (pos < samples16k.size) {
                val end = minOf(samples16k.size, pos + chunkSamples)
                if (end - pos > 8000) {
                    cues += decodeSegmentToWords(recognizer, samples16k.copyOfRange(pos, end), pos.toLong())
                }
                pos = end
            }
        }

        vad.release()
        recognizer.release()
        return cues
    }

    private fun decodeSegmentToWords(
        recognizer: OfflineRecognizer,
        segSamples: FloatArray,
        startSampleIdx: Long
    ): List<WordCue> {
        if (segSamples.isEmpty()) return emptyList()
        val stream = recognizer.createStream()
        stream.acceptWaveform(segSamples, 16000)
        recognizer.decode(stream)
        val res = recognizer.getResult(stream)
        stream.release()

        val text = res.text.trim()
        if (text.isBlank()) return emptyList()

        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return emptyList()

        val segStartUs = (startSampleIdx.toLong() * 1_000_000L) / 16000L
        val segDurUs = ((segSamples.size.toLong() * 1_000_000L) / 16000L).coerceAtLeast(300_000L)
        val perWordUs = (segDurUs / words.size).coerceAtLeast(120_000L)

        return words.mapIndexed { idx, w ->
            val st = segStartUs + idx * perWordUs
            val en = (st + perWordUs).coerceAtMost(segStartUs + segDurUs + 200_000L)
            WordCue(w, st, en)
        }
    }
}
