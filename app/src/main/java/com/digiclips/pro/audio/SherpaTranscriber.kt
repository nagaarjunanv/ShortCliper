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

data class VadSpeechInterval(val startMs: Long, val endMs: Long)

data class TranscriptionOutput(
    val cues: List<WordCue>,
    val vadIntervals: List<VadSpeechInterval>,
    val usedExactTokenTimestamps: Boolean,
    val whisperDecodeCount: Int = 0,
    val vadProcessingMs: Long = 0L,
    val whisperDecodeMs: Long = 0L
)

/**
 * Pure Kotlin timing & deduplication helpers (unit-tested without JNI).
 */
object SherpaTimingHelper {
    fun buildWordCuesFromResult(
        text: String,
        tokens: Array<String>,
        timestamps: FloatArray,
        segStartSample: Long,
        segSampleCount: Int
    ): Pair<List<WordCue>, Boolean> {
        val segStartUs = (segStartSample * 1_000_000L) / 16000L
        val segDurUs = ((segSampleCount.toLong() * 1_000_000L) / 16000L).coerceAtLeast(250_000L)

        // 1. Prefer REAL token timestamps emitted by Sherpa-ONNX 2.0.3 when present and non-zero
        val hasRealTimestamps = tokens.isNotEmpty() &&
            timestamps.size == tokens.size &&
            timestamps.any { it > 0.001f }

        if (hasRealTimestamps) {
            val words = mutableListOf<WordCue>()
            val current = StringBuilder()
            var wordStartUs = segStartUs
            for (i in tokens.indices) {
                val tok = tokens[i]
                if (tok.startsWith("<|") && tok.endsWith("|>")) continue
                val tsUs = segStartUs + (timestamps[i] * 1_000_000f).toLong()
                val startsNew = tok.startsWith(" ") || current.isEmpty()
                if (startsNew && current.isNotEmpty()) {
                    val w = current.toString().trim()
                    if (w.isNotBlank()) {
                        // Do not let a word remain visible throughout a following pause.
                        // Token timestamps identify the next word start; cap the prior
                        // word to a plausible spoken duration before that boundary.
                        val naturalEnd = tsUs.coerceAtLeast(wordStartUs + 80_000L)
                        val maxWordUs = (w.length.coerceAtLeast(1) * 95_000L).coerceIn(180_000L, 750_000L)
                        words += WordCue(
                            w,
                            wordStartUs,
                            minOf(naturalEnd, wordStartUs + maxWordUs).coerceAtLeast(wordStartUs + 80_000L),
                            isEstimatedTiming = false
                        )
                    }
                    current.clear()
                    wordStartUs = tsUs
                } else if (current.isEmpty()) {
                    wordStartUs = tsUs
                }
                current.append(tok)
            }
            if (current.isNotBlank()) {
                val finalWord = current.toString().trim()
                // Whisper's last token timestamp is a start time. Extending it to the
                // full VAD segment makes captions linger over trailing silence.
                val maxWordUs = (finalWord.length.coerceAtLeast(1) * 95_000L).coerceIn(180_000L, 750_000L)
                val segmentEndUs = segStartUs + segDurUs
                val endUs = minOf(segmentEndUs, wordStartUs + maxWordUs)
                    .coerceAtLeast(wordStartUs + 80_000L)
                words += WordCue(finalWord, wordStartUs, endUs, isEstimatedTiming = false)
            }
            return deduplicateRepeatedWords(words) to true
        }

        // 2. Fallback: Character-length weighted timing across the VAD segment, explicitly flagged isEstimatedTiming = true
        val cleaned = text.replace(Regex("\\[.*?\\]|\\(.*?\\)"), " ").trim()
        if (cleaned.isBlank()) return emptyList<WordCue>() to false

        val rawWords = cleaned.split(Regex("\\s+")).filter { it.isNotBlank() }
        val deduped = mutableListOf<String>()
        for (w in rawWords) {
            val norm = w.lowercase().trim(',', '.', '!', '?')
            val prevNorm = deduped.lastOrNull()?.lowercase()?.trim(',', '.', '!', '?')
            if (norm.isNotBlank() && norm != prevNorm) deduped += w
        }
        if (deduped.isEmpty()) return emptyList<WordCue>() to false

        val totalChars = deduped.sumOf { it.length.coerceAtLeast(1) }.toDouble()
        var cursorUs = segStartUs
        val estimated = deduped.map { w ->
            val shareUs = ((w.length.coerceAtLeast(1) / totalChars) * segDurUs).toLong().coerceAtLeast(80_000L)
            val st = cursorUs
            val en = (st + shareUs).coerceAtMost(segStartUs + segDurUs)
            cursorUs = en
            WordCue(w, st, en.coerceAtLeast(st + 60_000L), isEstimatedTiming = true)
        }
        return deduplicateRepeatedWords(estimated) to false
    }

    fun deduplicateRepeatedWords(input: List<WordCue>): List<WordCue> {
        if (input.isEmpty()) return input
        val out = mutableListOf<WordCue>()
        for (cue in input) {
            val prev = out.lastOrNull()
            val curNorm = cue.word.lowercase().trim(',', '.', '!', '?')
            val prevNorm = prev?.word?.lowercase()?.trim(',', '.', '!', '?')
            if (prev != null && curNorm == prevNorm && (cue.startUs - prev.endUs) < 1_000_000L) {
                continue
            }
            out += cue
        }
        return out
    }
}

class SherpaTranscriber(
    private val vadModelPath: String,
    private val whisperEncoderPath: String,
    private val whisperDecoderPath: String,
    private val whisperTokensPath: String
) {
    fun isReady(): Boolean = listOf(vadModelPath, whisperEncoderPath, whisperDecoderPath, whisperTokensPath)
        .all { File(it).exists() }

    /**
     * Streaming session so long videos can feed 60s chunks without holding full PCM in memory.
     */
    fun createStreamingSession(language: String = "en"): StreamingSession {
        val vad = Vad(
            assetManager = null,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = vadModelPath,
                    threshold = 0.35f,
                    minSilenceDuration = 0.45f,
                    minSpeechDuration = 0.20f,
                    windowSize = 512,
                    maxSpeechDuration = 25.0f
                ),
                sampleRate = 16000,
                numThreads = 2,
                provider = "cpu",
                debug = false
            )
        )
        val recognizer = OfflineRecognizer(
            assetManager = null,
            config = OfflineRecognizerConfig(
                decodingMethod = "greedy_search",
                modelConfig = OfflineModelConfig(
                    whisper = OfflineWhisperModelConfig(
                        encoder = whisperEncoderPath,
                        decoder = whisperDecoderPath,
                        language = if (language.isBlank()) "en" else language,
                        task = "transcribe",
                        enableTokenTimestamps = true,
                        enableSegmentTimestamps = true
                    ),
                    tokens = whisperTokensPath,
                    numThreads = 4,
                    provider = "cpu",
                    debug = false
                )
            )
        )
        return StreamingSession(vad, recognizer)
    }

    fun transcribeToWordCues(samples16k: FloatArray, language: String = "en"): List<WordCue> {
        if (!isReady() || samples16k.isEmpty()) return emptyList()
        val session = createStreamingSession(language)
        return try {
            session.acceptChunk(0L, samples16k)
            session.finish().cues
        } finally {
            session.close()
        }
    }

    class StreamingSession(
        private val vad: Vad,
        private val recognizer: OfflineRecognizer
    ) : AutoCloseable {
        private val cues = mutableListOf<WordCue>()
        private val vadIntervals = mutableListOf<VadSpeechInterval>()
        private var anyExactTimestamps = false
        private var baseSampleOffset = 0L
        private var whisperDecodeCount = 0
        private var vadProcessingNanos = 0L
        private var whisperDecodeNanos = 0L

        fun acceptChunk(chunkStartSample: Long, samples16k: FloatArray) {
            if (samples16k.isEmpty()) return
            if (vadIntervals.isEmpty() && cues.isEmpty()) baseSampleOffset = chunkStartSample
            val windowSize = 512
            val frame = FloatArray(windowSize)
            var offset = 0
            while (offset + windowSize <= samples16k.size) {
                System.arraycopy(samples16k, offset, frame, 0, windowSize)
                val vadStart = System.nanoTime()
                vad.acceptWaveform(frame)
                vadProcessingNanos += System.nanoTime() - vadStart
                offset += windowSize
                drainVad()
            }
        }

        fun finish(): TranscriptionOutput {
            vad.flush()
            drainVad()
            return TranscriptionOutput(
                cues = SherpaTimingHelper.deduplicateRepeatedWords(cues),
                vadIntervals = vadIntervals.toList(),
                usedExactTokenTimestamps = anyExactTimestamps,
                whisperDecodeCount = whisperDecodeCount,
                vadProcessingMs = vadProcessingNanos / 1_000_000L,
                whisperDecodeMs = whisperDecodeNanos / 1_000_000L
            )
        }

        private fun drainVad() {
            while (!vad.empty()) {
                val seg = vad.front()
                vad.pop()
                val absStartSample = baseSampleOffset + seg.start
                val startMs = (absStartSample * 1000L) / 16000L
                val endMs = ((absStartSample + seg.samples.size) * 1000L) / 16000L
                vadIntervals += VadSpeechInterval(startMs, endMs)

                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(seg.samples, 16000)
                    val decodeStart = System.nanoTime()
                    recognizer.decode(stream)
                    whisperDecodeNanos += System.nanoTime() - decodeStart
                    whisperDecodeCount++
                    val res = recognizer.getResult(stream)
                    val (wordCues, exact) = SherpaTimingHelper.buildWordCuesFromResult(
                        res.text, res.tokens, res.timestamps, absStartSample, seg.samples.size
                    )
                    if (exact) anyExactTimestamps = true
                    cues += wordCues
                } finally {
                    stream.release()
                }
            }
        }

        override fun close() {
            runCatching { vad.release() }
            runCatching { recognizer.release() }
        }
    }
}
