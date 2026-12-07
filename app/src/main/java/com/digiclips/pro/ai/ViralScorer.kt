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
     * Uses compact 5-second RMS energy bins (no full PCM array needed!) to find top high-energy windows.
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
        val availableScores = mutableListOf<Int>()
        val parts = mutableListOf<String>()

        // 1. Audio Energy (0..100, null if no audio bins)
        val energyPct: Int? = if (binRmsValues.isNotEmpty() && binDurationSec > 0) {
            val b0 = (startMs / (binDurationSec * 1000L)).toInt().coerceIn(0, binRmsValues.lastIndex)
            val b1 = (endMs / (binDurationSec * 1000L)).toInt().coerceIn(b0, binRmsValues.lastIndex)
            var sum = 0f
            for (b in b0..b1) sum += binRmsValues[b]
            val avgRms = sum / (b1 - b0 + 1)
            (avgRms * 400f).toInt().coerceIn(0, 100)
        } else null
        if (energyPct != null) {
            availableScores += energyPct
            parts += "Audio energy: $energyPct/100"
        } else {
            parts += "Audio energy: N/A"
        }

        // 2. Speech Pacing & Hook Curiosity (0..100, null if no cues in window)
        val clipCues = CueClipper.clipCuesToWindow(cues, startMs, endMs)
        val pacingPct: Int?
        val hookPct: Int?
        if (clipCues.isNotEmpty()) {
            val wps = clipCues.size / durSec
            pacingPct = (wps * 33f).toInt().coerceIn(0, 100)
            availableScores += pacingPct
            parts += "Pacing (${"%.1f".format(wps)} w/s): $pacingPct/100"

            val text = clipCues.joinToString(" ") { it.word }.lowercase()
            val hookKeywords = listOf("why", "how", "what", "wait", "never", "secret", "crazy", "shocking", "bro", "machan", "dei", "enna", "super", "actually", "truth")
            val hits = hookKeywords.count { text.contains(it) } + (if (text.contains("?")) 2 else 0) + (if (text.contains("!")) 2 else 0)
            hookPct = (hits * 18).coerceIn(0, 100)
            availableScores += hookPct
            parts += "Hook signals: $hookPct/100"
        } else {
            pacingPct = null
            hookPct = null
            parts += "Pacing: N/A (no transcript)"
            parts += "Hook signals: N/A"
        }

        // 3. AI Semantic Interest (0..100, null if Qwen didn't score)
        val aiPct: Int? = qwenScore?.coerceIn(0, 100)
        if (aiPct != null) {
            availableScores += aiPct
            parts += "AI interest: $aiPct/100"
        } else {
            parts += "AI interest: N/A"
        }

        val total = if (availableScores.isEmpty()) 0 else (availableScores.sum() / availableScores.size).coerceIn(0, 100)
        return ScoredWindow(startMs, endMs, energyPct, pacingPct, hookPct, aiPct, total, parts.joinToString(" • "))
    }
}
