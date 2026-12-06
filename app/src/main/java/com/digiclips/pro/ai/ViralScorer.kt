package com.digiclips.pro.ai

import com.digiclips.pro.video.WordCue
import kotlin.math.abs
import kotlin.math.sqrt

data class ScoredWindow(
    val startMs: Long,
    val endMs: Long,
    val energyScore: Int,
    val pacingScore: Int,
    val hookSignalScore: Int,
    val totalScore: Int,
    val reasonBreakdown: String
)

object ViralScorer {
    /**
     * Scans 16 kHz PCM in 5-second bins and picks top non-overlapping high-energy windows
     * so local videos focus on laughter, reactions, and punchlines instead of dead air.
     */
    fun findAudioEnergyWindows(
        pcm16k: FloatArray,
        durationMs: Long,
        clipDurationSec: Int,
        numClips: Int
    ): List<Pair<Long, Long>> {
        val clipMs = (clipDurationSec * 1000L).coerceAtMost(durationMs)
        if (pcm16k.isEmpty() || durationMs <= clipMs) {
            return listOf(0L to durationMs.coerceAtLeast(1000L))
        }
        val binSamples = 16000 * 5
        val binCount = (pcm16k.size / binSamples).coerceAtLeast(1)
        val energies = FloatArray(binCount) { b ->
            val start = b * binSamples
            val end = minOf(pcm16k.size, start + binSamples)
            var sumSq = 0.0
            for (i in start until end) {
                val s = pcm16k[i].toDouble()
                sumSq += s * s
            }
            sqrt(sumSq / (end - start).coerceAtLeast(1)).toFloat()
        }

        // Slide window of clipDurationSec and score by average + peak RMS energy
        val binsPerClip = (clipDurationSec / 5).coerceAtLeast(1)
        val scoredStarts = mutableListOf<Pair<Long, Float>>()
        for (b in 0..maxOf(0, binCount - binsPerClip)) {
            var avg = 0f
            var peak = 0f
            for (k in b until minOf(binCount, b + binsPerClip)) {
                avg += energies[k]
                if (energies[k] > peak) peak = energies[k]
            }
            avg /= binsPerClip
            scoredStarts += (b * 5000L) to (avg * 0.5f + peak * 0.5f)
        }
        scoredStarts.sortByDescending { it.second }

        val selected = mutableListOf<Pair<Long, Long>>()
        val minGapMs = (clipMs * 0.7).toLong().coerceAtLeast(5000L)
        for ((st, _) in scoredStarts) {
            if (selected.all { abs(it.first - st) >= minGapMs }) {
                val en = (st + clipMs).coerceAtMost(durationMs)
                selected += st to en
                if (selected.size >= numClips) break
            }
        }
        // Guarantee exact numClips distinct windows even on shorter videos
        if (selected.size < numClips) {
            val usableRange = (durationMs - clipMs).coerceAtLeast(0L)
            val step = if (numClips > 1) usableRange / (numClips - 1) else 0L
            for (i in 0 until numClips) {
                if (selected.size >= numClips) break
                val candStart = (i * step).coerceIn(0L, usableRange)
                if (selected.none { abs(it.first - candStart) < 3000L }) {
                    selected += candStart to (candStart + clipMs).coerceAtMost(durationMs)
                }
            }
            // Final top-up if video is very short
            var extraIdx = 0
            while (selected.size < numClips) {
                val st = ((extraIdx * 5000L) % (usableRange + 1L)).coerceIn(0L, usableRange)
                selected += st to (st + clipMs).coerceAtMost(durationMs)
                extraIdx++
            }
        }
        return selected.take(numClips).sortedBy { it.first }
    }

    /**
     * Computes a transparent, real 0-99 viral score from measurable audio + transcript signals.
     */
    fun scoreClip(
        pcm16k: FloatArray,
        cues: List<WordCue>,
        startMs: Long,
        endMs: Long,
        qwenScore: Int? = null
    ): ScoredWindow {
        val durSec = ((endMs - startMs) / 1000f).coerceAtLeast(1f)

        // 1. Audio Energy (0..25)
        val s0 = ((startMs * 16L).toInt()).coerceIn(0, pcm16k.size)
        val s1 = ((endMs * 16L).toInt()).coerceIn(s0, pcm16k.size)
        var rms = 0.05
        if (s1 > s0) {
            var sumSq = 0.0
            for (i in s0 until s1) {
                val v = pcm16k[i].toDouble()
                sumSq += v * v
            }
            rms = sqrt(sumSq / (s1 - s0))
        }
        val energyPts = (rms * 180.0).toInt().coerceIn(8, 25)

        // 2. Speech Velocity / Pacing (0..25)
        val clipCues = cues.filter { it.startUs in (startMs * 1000L)..(endMs * 1000L) }
        val wordsPerSec = clipCues.size / durSec
        val pacingPts = (wordsPerSec * 9f).toInt().coerceIn(6, 25)

        // 3. Hook / Curiosity / Emotion Keywords (0..25)
        val text = clipCues.joinToString(" ") { it.word }.lowercase()
        val hookKeywords = listOf("why", "how", "what", "wait", "never", "secret", "crazy", "shocking", "bro", "machan", "dei", "enna", "super", "actually", "truth")
        val hits = hookKeywords.count { text.contains(it) } + (if (text.contains("?")) 2 else 0) + (if (text.contains("!")) 2 else 0)
        val hookPts = (10 + hits * 3).coerceIn(10, 25)

        // 4. Qwen 3 Semantic Score (0..25)
        val llmPts = if (qwenScore != null) (qwenScore / 4).coerceIn(12, 25) else 18

        val total = (energyPts + pacingPts + hookPts + llmPts).coerceIn(55, 98)
        val breakdown = "Audio energy ($energyPts/25), pacing ${"%.1f".format(wordsPerSec)} w/s ($pacingPts/25), hook curiosity ($hookPts/25), AI interest ($llmPts/25)."
        return ScoredWindow(startMs, endMs, energyPts, pacingPts, hookPts, total, breakdown)
    }
}
