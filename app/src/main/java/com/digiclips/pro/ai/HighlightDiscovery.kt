package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import kotlin.math.max
import kotlin.math.min

/** A signal observed in the source; strength/confidence are normalized to 0..1. */
data class HighlightSignal(
    val startMs: Long,
    val endMs: Long,
    val kind: String,
    val strength: Float,
    val confidence: Float = 1f
)

data class HighlightCandidateWindow(
    val startMs: Long,
    val endMs: Long,
    val score: Int,
    val evidence: List<String>
)

/**
 * Cheap candidate discovery. It deliberately does not call an LLM and does not
 * equate loudness with virality. It fuses replay, audio, speech-density and chapter
 * boundary evidence, then leaves semantic/story ranking to the language model.
 */
object HighlightDiscovery {
    fun discover(
        durationMs: Long,
        targetDurationMs: Long,
        rmsBins: FloatArray,
        binDurationSec: Int,
        vadIntervals: List<VadSpeechInterval>,
        externalSignals: List<HighlightSignal> = emptyList(),
        limit: Int = 10
    ): List<HighlightCandidateWindow> {
        if (durationMs <= 0L || limit <= 0) return emptyList()
        val clipMs = targetDurationMs.coerceIn(20_000L, 60_000L).coerceAtMost(durationMs)
        val half = clipMs / 2L
        val seeds = mutableListOf<Long>()

        externalSignals.forEach { s ->
            if (s.endMs > s.startMs && s.startMs < durationMs) {
                seeds += ((s.startMs + s.endMs) / 2L).coerceIn(0L, durationMs - 1L)
            }
        }

        if (rmsBins.isNotEmpty() && binDurationSec > 0) {
            val normalized = normalize(rmsBins)
            val localPeaks = normalized.indices.filter { i ->
                val left = if (i > 0) normalized[i - 1] else -1f
                val right = if (i < normalized.lastIndex) normalized[i + 1] else -1f
                normalized[i] >= left && normalized[i] >= right
            }.sortedByDescending { normalized[it] }.take(20)
            localPeaks.forEach { seeds += (it * binDurationSec * 1000L + binDurationSec * 500L).coerceIn(0L, durationMs - 1L) }
        }

        // Speech activity is a candidate source even when the speaker is quiet.
        if (vadIntervals.isNotEmpty()) {
            val speechSeeds = vadIntervals
                .filter { it.endMs > it.startMs }
                .sortedByDescending { it.endMs - it.startMs }
                .take(40)
                .map { ((it.startMs + it.endMs) / 2L).coerceIn(0L, durationMs - 1L) }
            seeds += speechSeeds
        }
        if (seeds.isEmpty()) seeds += durationMs / 2L

        val allUniqueSeeds = seeds.distinct().sorted()
        val uniqueSeeds = if (allUniqueSeeds.size <= 120) allUniqueSeeds else
            (0 until 120).map { allUniqueSeeds[(it.toLong() * (allUniqueSeeds.size - 1) / 119L).toInt()] }.distinct()
        val candidates = uniqueSeeds.map { center ->
            val start = (center - half).coerceAtLeast(0L)
            val end = (start + clipMs).coerceAtMost(durationMs)
            val evidence = mutableListOf<String>()
            var weighted = 0f
            var weights = 0f

            val overlapping = externalSignals.filter { it.endMs > start && it.startMs < end }
            val replay = overlapping.filter { it.kind == "replay" }
            if (replay.isNotEmpty()) {
                val value = replay.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                weighted += value * 0.30f; weights += 0.30f
                evidence += "Replay-interest signal"
            }

            val energy = if (rmsBins.isNotEmpty() && binDurationSec > 0) {
                val from = (start / (binDurationSec * 1000L)).toInt().coerceIn(0, rmsBins.lastIndex)
                val to = (end / (binDurationSec * 1000L)).toInt().coerceIn(from, rmsBins.lastIndex)
                val avg = (from..to).map { rmsBins[it] }.average().toFloat()
                (avg / (rmsBins.maxOrNull()?.takeIf { it > 0f } ?: 1f)).coerceIn(0f, 1f)
            } else null
            if (energy != null) {
                weighted += energy * 0.20f; weights += 0.20f
                evidence += "Audio-energy activity"
            }

            if (vadIntervals.isNotEmpty()) {
                val speechMs = vadIntervals.sumOf { v -> max(0L, min(end, v.endMs) - max(start, v.startMs)) }
                val density = (speechMs.toFloat() / (end - start).coerceAtLeast(1L)).coerceIn(0f, 1f)
                weighted += density * 0.35f; weights += 0.35f
                evidence += "Speech-activity density"
            }

            val other = overlapping.filter { it.kind != "replay" }
            if (other.isNotEmpty()) {
                val value = other.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                weighted += value * 0.15f; weights += 0.15f
                evidence += "Chapter / source context"
            }
            val score = if (weights > 0f) ((weighted / weights) * 100f).toInt() else 0
            HighlightCandidateWindow(start, end, score, evidence.distinct())
        }.distinctBy { it.startMs / 5_000L }
            .sortedByDescending { it.score }

        val selected = mutableListOf<HighlightCandidateWindow>()
        for (candidate in candidates) {
            if (selected.none { overlap(it, candidate) > 0.65 }) selected += candidate
            if (selected.size >= limit) break
        }
        return selected.sortedBy { it.startMs }
    }

    private fun normalize(values: FloatArray): FloatArray {
        val maxValue = values.maxOrNull()?.takeIf { it > 0f } ?: return FloatArray(values.size)
        return FloatArray(values.size) { (values[it] / maxValue).coerceIn(0f, 1f) }
    }

    private fun overlap(a: HighlightCandidateWindow, b: HighlightCandidateWindow): Double {
        val intersection = (min(a.endMs, b.endMs) - max(a.startMs, b.startMs)).coerceAtLeast(0L)
        return intersection.toDouble() / min(a.endMs - a.startMs, b.endMs - b.startMs).coerceAtLeast(1L)
    }
}
