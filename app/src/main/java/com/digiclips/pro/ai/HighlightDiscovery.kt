package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import kotlin.math.max
import kotlin.math.min

data class HighlightSignal(val startMs: Long, val endMs: Long, val kind: String, val strength: Float, val confidence: Float = 1f)
data class HighlightCandidateWindow(val startMs: Long, val endMs: Long, val score: Int, val evidence: List<String>)

/** Scene cuts are structural anchors, not proof of interest. Generic RMS peaks are not laughter. */
object HighlightDiscovery {
    private data class Feature(val kinds: Set<String>, val weight: Float, val evidence: String)
    private val features = listOf(
        Feature(setOf("replay"), 0.22f, "Replay-interest signal"),
        Feature(setOf("foundation_moment"), 0.20f, "Recovered-engine transcript/audience moment"),
        Feature(setOf("laughter", "laugh", "yamnet_laughter"), 0.24f, "Laughter event detected"),
        Feature(setOf("applause", "cheering"), 0.14f, "Applause/cheering event detected"),
        Feature(setOf("action_event", "recognized_action"), 0.20f, "Recognized action event"),
        Feature(setOf("vocal_reaction", "scream", "gasp"), 0.14f, "Strong vocal reaction"),
        Feature(setOf("audio_burst"), 0.04f, "Unclassified audio-energy peak"),
        Feature(setOf("visual_motion"), 0.12f, "Visual local motion"),
        Feature(setOf("face_reaction"), 0.10f, "Face reaction cue"),
        Feature(setOf("expression_change", "smile_change"), 0.07f, "Facial-expression change cue"),
        Feature(setOf("smile_cue"), 0.035f, "Smile cue (not laughter classification)"),
        Feature(setOf("face_presence"), 0.02f, "Visible subject/face context"),
        Feature(setOf("dialogue"), 0.12f, "Emotional/emphatic dialogue cue"),
        Feature(setOf("chapter"), 0.04f, "Creator chapter context")
    )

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
        val seedPriority = mutableMapOf<Long, Float>()
        fun addSeed(valueMs: Long, priority: Float) {
            val at = valueMs.coerceIn(0L, durationMs - 1L)
            seeds += at
            seedPriority[at] = max(seedPriority[at] ?: 0f, priority.coerceIn(0f, 1f))
        }
        externalSignals.forEach { signal ->
            if (signal.endMs > signal.startMs && signal.startMs < durationMs) {
                val rawPriority = (signal.strength * signal.confidence).coerceIn(0f, 1f)
                val priority = when (signal.kind) {
                    "scene_cut", "camera_motion" -> 0.18f
                    "face_presence" -> rawPriority * 0.10f
                    "smile_cue" -> rawPriority * 0.30f
                    "smile_change", "expression_change" -> rawPriority * 0.45f
                    "visual_motion" -> rawPriority * 0.75f
                    "face_reaction" -> rawPriority * 0.70f
                    else -> rawPriority
                }
                addSeed((signal.startMs + signal.endMs) / 2L, priority)
                if (signal.kind == "scene_cut") {
                    addSeed(signal.startMs - clipMs / 4L, 0.16f)
                    addSeed(signal.endMs + clipMs / 4L, 0.16f)
                }
            }
        }

        val audioBursts = mutableListOf<HighlightSignal>()
        if (rmsBins.isNotEmpty() && binDurationSec > 0) {
            val meanRms = rmsBins.average().toFloat().coerceAtLeast(1e-4f)
            val normalized = normalize(rmsBins)
            val peaks = normalized.indices.filter { i ->
                val left = if (i > 0) normalized[i - 1] else -1f
                val right = if (i < normalized.lastIndex) normalized[i + 1] else -1f
                normalized[i] > left && normalized[i] > right
            }.sortedByDescending { normalized[it] }.take(24)
            peaks.forEach { i ->
                val center = (i * binDurationSec * 1000L + binDurationSec * 500L).coerceIn(0L, durationMs - 1L)
                addSeed(center, (normalized[i] * 0.45f).coerceIn(0f, 0.45f))
                if (rmsBins[i] >= meanRms * 1.60f) audioBursts += HighlightSignal(
                    (center - 1_500L).coerceAtLeast(0L), (center + 1_500L).coerceAtMost(durationMs),
                    "audio_burst", (rmsBins[i] / (meanRms * 2.5f)).coerceIn(0.25f, 1f), 0.45f
                )
            }
        }

        vadIntervals.asSequence().filter { it.endMs > it.startMs }
            .sortedByDescending { it.endMs - it.startMs }.take(40)
            .forEach { interval ->
                val durationWeight = ((interval.endMs - interval.startMs).toFloat() / 20_000f).coerceIn(0.12f, 0.35f)
                addSeed((interval.startMs + interval.endMs) / 2L, durationWeight)
            }
        if (seeds.isEmpty()) addSeed(durationMs / 2L, 0.10f)

        val allSignals = externalSignals + audioBursts
        val availableFeatures = features.filter { f -> allSignals.any { it.kind.lowercase() in f.kinds } }
        val unique = seeds.distinct().sorted()
        // Preserve the strongest semantic/audio seeds first. Even temporal spacing used to
        // discard short laughter/action peaks in long recordings with thousands of signals.
        val capped = if (unique.size <= 180) unique else
            unique.sortedByDescending { seedPriority[it] ?: 0f }.take(180).sorted()

        val candidates = capped.map { center ->
            val start = (center - half).coerceAtLeast(0L)
            val end = (start + clipMs).coerceAtMost(durationMs)
            val overlapping = allSignals.filter { it.endMs > start && it.startMs < end }
            val evidence = mutableListOf<String>()
            var weighted = 0f
            var weights = 0f
            availableFeatures.forEach { feature ->
                val matches = overlapping.filter { it.kind.lowercase() in feature.kinds }
                val value = matches.maxOfOrNull { it.strength.coerceIn(0f, 1f) * it.confidence.coerceIn(0f, 1f) } ?: 0f
                weighted += value * feature.weight
                weights += feature.weight
                if (matches.isNotEmpty()) evidence += feature.evidence
            }
            if (rmsBins.isNotEmpty() && binDurationSec > 0) {
                val from = (start / (binDurationSec * 1000L)).toInt().coerceIn(0, rmsBins.lastIndex)
                val to = (end / (binDurationSec * 1000L)).toInt().coerceIn(from, rmsBins.lastIndex)
                val window = (from..to).map { rmsBins[it] }
                if (window.isNotEmpty()) {
                    val maxRms = rmsBins.maxOrNull()?.takeIf { it > 0f } ?: 1f
                    val avg = (window.average().toFloat() / maxRms).coerceIn(0f, 1f)
                    val peak = ((window.maxOrNull() ?: 0f) / maxRms).coerceIn(0f, 1f)
                    weighted += avg * 0.04f + peak * 0.04f
                    weights += 0.08f
                    evidence += "Audio-energy context"
                }
            }
            if (vadIntervals.isNotEmpty()) {
                val speechMs = vadIntervals.sumOf { v -> max(0L, min(end, v.endMs) - max(start, v.startMs)) }
                val density = (speechMs.toFloat() / (end - start).coerceAtLeast(1L)).coerceIn(0f, 1f)
                weighted += density * 0.12f
                weights += 0.12f
                if (density >= 0.12f) evidence += "Speech context"
            }
            // Scene boundaries help locate candidates but never add positive interest score.
            val score = if (weights > 0f) ((weighted / weights) * 100f).toInt().coerceIn(0, 100) else 0
            HighlightCandidateWindow(start, end, score, evidence.distinct())
        }.distinctBy { it.startMs / 5_000L }.sortedByDescending { it.score }

        val selected = mutableListOf<HighlightCandidateWindow>()
        for (candidate in candidates) {
            if (selected.none { overlap(it, candidate) > 0.0 }) selected += candidate
            if (selected.size >= limit) break
        }
        if (selected.size < limit) for (candidate in candidates) {
            if (selected.none { overlap(it, candidate) > 0.25 } && selected.none { it.startMs == candidate.startMs }) selected += candidate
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
