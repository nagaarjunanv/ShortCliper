package com.digiclips.pro.ai

import com.digiclips.pro.video.WordCue
import kotlin.math.abs

data class ScoredWindow(
    val startMs: Long,
    val endMs: Long,
    val energyScore: Int?,
    val pacingScore: Int?,
    val hookSignalScore: Int?,
    val aiInterestScore: Int?,
    val totalScore: Int,
    val reasonBreakdown: String
)

object ViralScorer {
    /**
     * Uses compact 1-second RMS energy bins (no full PCM array needed!) to find top high-energy windows.
     */
    fun findAudioEnergyWindowsFromBins(
        binRmsValues: FloatArray,
        binDurationSec: Int,
        durationMs: Long,
        clipDurationSec: Int,
        numClips: Int
    ): List<Pair<Long, Long>> {
        val clipMs = (clipDurationSec * 1000L).coerceAtMost(durationMs)
        if (binRmsValues.isEmpty() || durationMs <= clipMs) {
            return listOf(0L to durationMs.coerceAtLeast(1000L))
        }
        val binsPerClip = (clipDurationSec / binDurationSec.coerceAtLeast(1)).coerceAtLeast(1)
        val scoredStarts = mutableListOf<Pair<Long, Float>>()
        for (b in 0..maxOf(0, binRmsValues.size - binsPerClip)) {
            var avg = 0f
            var peak = 0f
            for (k in b until minOf(binRmsValues.size, b + binsPerClip)) {
                avg += binRmsValues[k]
                if (binRmsValues[k] > peak) peak = binRmsValues[k]
            }
            avg /= binsPerClip
            scoredStarts += (b * binDurationSec * 1000L) to (avg * 0.5f + peak * 0.5f)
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
        }
        return selected.take(numClips).sortedBy { it.first }
    }

    /**
     * Computes a transparent 0-100 score using ONLY available signals (no artificial floors or 55-98 clamps).
     * Unavailable signals are reported as N/A and excluded from averaging.
     */
    fun scoreClipFromBins(
        binRmsValues: FloatArray,
        binDurationSec: Int,
        cues: List<WordCue>,
        startMs: Long,
        endMs: Long,
        qwenScore: Int? = null
    ): ScoredWindow {
        val durSec = ((endMs - startMs) / 1000f).coerceAtLeast(0.1f)
        val weightedScores = mutableListOf<Pair<Int, Float>>()
        val parts = mutableListOf<String>()

        // 1. Audio Energy (0..100, calibrated so normal speech doesn't saturate at 99)
        val energyPct: Int? = if (binRmsValues.isNotEmpty() && binDurationSec > 0) {
            val b0 = (startMs / (binDurationSec * 1000L)).toInt().coerceIn(0, binRmsValues.lastIndex)
            val b1 = (endMs / (binDurationSec * 1000L)).toInt().coerceIn(b0, binRmsValues.lastIndex)
            var sum = 0f
            for (b in b0..b1) sum += binRmsValues[b]
            val avgRms = sum / (b1 - b0 + 1)
            (avgRms * 300f).toInt().coerceIn(0, 100)
        } else null
        if (energyPct != null) {
            weightedScores += energyPct to 0.10f
            parts += "Audio energy: $energyPct/100 (weight 10%)"
        } else {
            parts += "Audio energy: N/A"
        }

        // 2. Speech Pacing & Hook Curiosity (0..100, null if no cues in window)
        val clipCues = CueClipper.clipCuesToWindow(cues, startMs, endMs)
        val pacingPct: Int?
        val hookPct: Int?
        if (clipCues.isNotEmpty()) {
            val wps = clipCues.size / durSec
            pacingPct = (wps * 30f).toInt().coerceIn(0, 100)
            weightedScores += pacingPct to 0.15f
            parts += "Pacing (${"%.1f".format(wps)} w/s): $pacingPct/100 (weight 15%)"

            val text = clipCues.joinToString(" ") { it.word }.lowercase()
            val hookKeywords = listOf("why", "how", "what", "wait", "never", "secret", "crazy", "shocking", "bro", "machan", "dei", "enna", "super", "actually", "truth")
            val hits = hookKeywords.count { text.contains(it) } + (if (text.contains("?")) 2 else 0) + (if (text.contains("!")) 2 else 0)
            hookPct = (hits * 16).coerceIn(0, 100)
            weightedScores += hookPct to 0.15f
            parts += "Lexical hook cues: $hookPct/100 (weight 15%; heuristic only)"
        } else {
            pacingPct = null
            hookPct = null
            parts += "Pacing: N/A (no transcript)"
            parts += "Lexical hook cues: N/A"
        }

        // 3. Semantic story/hook reasoning is the primary signal. Audio energy is
        // intentionally low-weight so loudness cannot dominate a quiet punchline.
        val aiPct: Int? = qwenScore?.coerceIn(0, 100)
        if (aiPct != null) {
            weightedScores += aiPct to 0.60f
            parts += "AI story/hook reasoning: $aiPct/100 (weight 60%)"
        } else {
            parts += "AI story/hook reasoning: N/A"
        }

        val totalWeight = weightedScores.sumOf { it.second.toDouble() }
        val total = if (totalWeight <= 0.0) 0 else
            (weightedScores.sumOf { it.first * it.second.toDouble() } / totalWeight).toInt().coerceIn(0, 100)
        return ScoredWindow(startMs, endMs, energyPct, pacingPct, hookPct, aiPct, total, parts.joinToString(" • "))
    }
}
