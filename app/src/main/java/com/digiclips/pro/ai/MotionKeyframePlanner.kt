package com.digiclips.pro.ai

import com.digiclips.pro.editor.MotionKeyframe
import com.digiclips.pro.editor.MotionKeyframeType
import com.digiclips.pro.video.WordCue
import kotlin.math.abs

/**
 * Converts measured visual/audio events and speech emphasis into restrained edit accents.
 * Event accents work even when a clip has no transcript (e.g. gameplay/action footage).
 */
object MotionKeyframePlanner {
    private data class Candidate(val keyframe: MotionKeyframe, val priority: Float)

    fun build(
        cues: List<WordCue>,
        rmsBins: FloatArray,
        binDurationSec: Int,
        clipStartMs: Long,
        clipEndMs: Long,
        maxKeyframes: Int = 6,
        signals: List<HighlightSignal> = emptyList()
    ): List<MotionKeyframe> {
        if (clipEndMs <= clipStartMs || maxKeyframes <= 0) return emptyList()
        val candidates = mutableListOf<Candidate>()
        val inClip = cues.filter { it.startUs / 1000L in clipStartMs until clipEndMs }
        val positive = rmsBins.filter { it > 0f }.sorted()
        val median = positive.getOrNull(positive.size / 2) ?: 0f
        val deviations = positive.map { kotlin.math.abs(it - median) }.sorted()
        val mad = deviations.getOrNull(deviations.size / 2) ?: 0f
        val threshold = median + maxOf(mad * 2.5f, median * 0.75f, 0.015f)

        for (cue in inClip) {
            val token = cue.word.trim()
            val emphatic = token.endsWith("!") || token.endsWith("?") || token.endsWith("…")
            if (!emphatic) continue
            val sourceMs = cue.startUs / 1000L
            val relativeMs = (sourceMs - clipStartMs).coerceAtLeast(0L)
            val bin = if (binDurationSec > 0) (sourceMs / (binDurationSec * 1000L)).toInt() else -1
            val energySpike = bin in rmsBins.indices && rmsBins[bin] >= threshold
            val keyframe = MotionKeyframe(
                timeMs = relativeMs,
                durationMs = if (energySpike && token.endsWith("!")) 420L else 720L,
                type = if (energySpike && token.endsWith("!")) MotionKeyframeType.SHAKE else MotionKeyframeType.PUNCH_IN,
                strength = if (energySpike && token.endsWith("!")) 0.012f else 0.10f
            )
            candidates += Candidate(keyframe, if (energySpike) 0.68f else 0.48f)
        }

        signals.asSequence()
            .filter { it.endMs > clipStartMs && it.startMs < clipEndMs }
            .forEach { signal ->
                val strength = (signal.strength * signal.confidence).coerceIn(0f, 1f)
                val type = when (signal.kind) {
                    "laughter", "vocal_reaction", "applause", "cheering", "action_event", "face_reaction" ->
                        MotionKeyframeType.PUNCH_IN
                    "visual_motion" -> MotionKeyframeType.ZOOM_IN
                    else -> null
                } ?: return@forEach
                if (strength < 0.28f) return@forEach
                val centerMs = ((signal.startMs + signal.endMs) / 2L).coerceIn(clipStartMs, clipEndMs)
                val relativeMs = (centerMs - clipStartMs).coerceAtLeast(0L)
                val amount = when (type) {
                    MotionKeyframeType.PUNCH_IN -> (0.045f + strength * 0.055f).coerceIn(0.04f, 0.12f)
                    else -> (0.035f + strength * 0.05f).coerceIn(0.03f, 0.09f)
                }
                candidates += Candidate(
                    MotionKeyframe(relativeMs, 560L, type, amount),
                    (0.58f + strength * 0.40f).coerceIn(0f, 1f)
                )
            }

        val selected = mutableListOf<Candidate>()
        for (candidate in candidates.sortedByDescending { it.priority }) {
            if (selected.none { abs(it.keyframe.timeMs - candidate.keyframe.timeMs) < 2_500L }) {
                selected += candidate
            }
            if (selected.size >= maxKeyframes) break
        }
        return selected.map { it.keyframe }.sortedBy { it.timeMs }
    }
}
