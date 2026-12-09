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
 * Multi-signal candidate discovery fusing replay, audio-burst spikes (laughter/cheering/mass BGM),
 * speech density, visual motion/scene cuts, face/smile reactions, emphatic/emotional dialogue, and chapters.
 * Enforces non-overlapping candidate windows whenever duration permits so clips never share scenes.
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
        val clipMs = targetDurationMs.coerceAtLeast(1_000L).coerceAtMost(durationMs)
        val half = clipMs / 2L
        val seeds = mutableListOf<Long>()

        externalSignals.forEach { s ->
            if (s.endMs > s.startMs && s.startMs < durationMs) {
                seeds += ((s.startMs + s.endMs) / 2L).coerceIn(0L, durationMs - 1L)
            }
        }

        // Detect sudden audio bursts (laughter, cheering, mass BGM drop) + local audio peaks
        val audioBursts = mutableListOf<HighlightSignal>()
        if (rmsBins.isNotEmpty() && binDurationSec > 0) {
            val meanRms = rmsBins.average().toFloat().coerceAtLeast(1e-4f)
            val normalized = normalize(rmsBins)
            val localPeaks = normalized.indices.filter { i ->
                val left = if (i > 0) normalized[i - 1] else -1f
                val right = if (i < normalized.lastIndex) normalized[i + 1] else -1f
                normalized[i] >= left && normalized[i] >= right
            }.sortedByDescending { normalized[it] }.take(24)
            localPeaks.forEach { i ->
                val centerMs = (i * binDurationSec * 1000L + binDurationSec * 500L).coerceIn(0L, durationMs - 1L)
                seeds += centerMs
                if (rmsBins[i] >= meanRms * 1.60f) {
                    audioBursts += HighlightSignal(
                        startMs = (centerMs - 2_500L).coerceAtLeast(0L),
                        endMs = (centerMs + 2_500L).coerceAtMost(durationMs),
                        kind = "audio_burst",
                        strength = (rmsBins[i] / (meanRms * 2.5f)).coerceIn(0.4f, 1f),
                        confidence = 0.78f
                    )
                }
            }
        }

        if (vadIntervals.isNotEmpty()) {
            val speechSeeds = vadIntervals
                .filter { it.endMs > it.startMs }
                .sortedByDescending { it.endMs - it.startMs }
                .take(40)
                .map { ((it.startMs + it.endMs) / 2L).coerceIn(0L, durationMs - 1L) }
            seeds += speechSeeds
        }
        if (seeds.isEmpty()) seeds += durationMs / 2L

        val allSignals = externalSignals + audioBursts
        val hasReplay = allSignals.any { it.kind == "replay" }
        val hasFoundationMoment = allSignals.any { it.kind == "foundation_moment" }
        val hasVisualMotion = allSignals.any { it.kind == "visual_motion" }
        val hasFaceReaction = allSignals.any { it.kind == "face_reaction" }
        val hasAudioBurst = allSignals.any { it.kind == "audio_burst" }

        val allUniqueSeeds = seeds.distinct().sorted()
        val uniqueSeeds = if (allUniqueSeeds.size <= 120) allUniqueSeeds else
            (0 until 120).map { allUniqueSeeds[(it.toLong() * (allUniqueSeeds.size - 1) / 119L).toInt()] }.distinct()
        val candidates = uniqueSeeds.map { center ->
            val start = (center - half).coerceAtLeast(0L)
            val end = (start + clipMs).coerceAtMost(durationMs)
            val evidence = mutableListOf<String>()
            var weighted = 0f
            var weights = 0f

            val overlapping = allSignals.filter { it.endMs > start && it.startMs < end }
            if (hasReplay) {
                weights += 0.25f
                val replay = overlapping.filter { it.kind == "replay" }
                if (replay.isNotEmpty()) {
                    val value = replay.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                    weighted += value * 0.25f
                    evidence += "Replay-interest signal"
                }
            }
            if (hasFoundationMoment) {
                weights += 0.18f
                val recovered = overlapping.filter { it.kind == "foundation_moment" }
                if (recovered.isNotEmpty()) {
                    val value = recovered.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                    weighted += value * 0.18f
                    evidence += "Recovered-engine transcript/audience moment score"
                }
            }

            val windowRms = if (rmsBins.isNotEmpty() && binDurationSec > 0) {
                val from = (start / (binDurationSec * 1000L)).toInt().coerceIn(0, rmsBins.lastIndex)
                val to = (end / (binDurationSec * 1000L)).toInt().coerceIn(from, rmsBins.lastIndex)
                (from..to).map { rmsBins[it] }
            } else emptyList()
            if (windowRms.isNotEmpty()) {
                val maxRms = rmsBins.maxOrNull()?.takeIf { it > 0f } ?: 1f
                val avgEnergy = (windowRms.average().toFloat() / maxRms).coerceIn(0f, 1f)
                val peakEnergy = ((windowRms.maxOrNull() ?: 0f) / maxRms).coerceIn(0f, 1f)
                weighted += avgEnergy * 0.08f; weights += 0.08f
                weighted += peakEnergy * 0.08f; weights += 0.08f
                evidence += "Audio-energy baseline"
                evidence += "Local audio peak"
            }

            if (hasAudioBurst) {
                weights += 0.10f
                val bursts = overlapping.filter { it.kind == "audio_burst" }
                if (bursts.isNotEmpty()) {
                    val value = bursts.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                    weighted += value * 0.10f
                    evidence += "Sudden audio burst (laughter/hype)"
                }
            }

            if (vadIntervals.isNotEmpty()) {
                val speechMs = vadIntervals.sumOf { v -> max(0L, min(end, v.endMs) - max(start, v.startMs)) }
                val density = (speechMs.toFloat() / (end - start).coerceAtLeast(1L)).coerceIn(0f, 1f)
                weighted += density * 0.20f; weights += 0.20f
                evidence += "Speech-activity density"
            }

            if (hasVisualMotion) {
                weights += 0.14f
                val visualMotion = overlapping.filter { it.kind == "visual_motion" }
                if (visualMotion.isNotEmpty()) {
                    val value = visualMotion.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                    weighted += value * 0.14f
                    evidence += "Visual scene/motion activity"
                }
            }

            if (hasFaceReaction) {
                weights += 0.14f
                val faceReaction = overlapping.filter { it.kind == "face_reaction" }
                if (faceReaction.isNotEmpty()) {
                    val value = faceReaction.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                    weighted += value * 0.14f
                    evidence += "Face/expression presence"
                }
            }

            val dialogue = overlapping.filter { it.kind == "dialogue" }
            if (dialogue.isNotEmpty()) {
                val value = dialogue.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                weighted += value * 0.12f; weights += 0.12f
                evidence += "Emotional/emphatic dialogue cue"
            }
            val chapters = overlapping.filter { it.kind == "chapter" }
            if (chapters.isNotEmpty()) {
                val value = chapters.maxOf { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) }
                weighted += value * 0.05f; weights += 0.05f
                evidence += "Creator chapter context"
            }
            val score = if (weights > 0f) ((weighted / weights) * 100f).toInt() else 0
            HighlightCandidateWindow(start, end, score, evidence.distinct())
        }.distinctBy { it.startMs / 5_000L }
            .sortedByDescending { it.score }

        val selected = mutableListOf<HighlightCandidateWindow>()
        for (candidate in candidates) {
            if (selected.none { overlap(it, candidate) > 0.0 }) selected += candidate
            if (selected.size >= limit) break
        }
        if (selected.size < limit) {
            for (candidate in candidates) {
                if (selected.none { overlap(it, candidate) > 0.25 } && selected.none { it.startMs == candidate.startMs }) {
                    selected += candidate
                }
                if (selected.size >= limit) break
            }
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
