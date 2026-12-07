package com.digiclips.pro.ai

import com.digiclips.pro.editor.MotionKeyframe
import com.digiclips.pro.editor.MotionKeyframeType
import com.digiclips.pro.video.WordCue

/**
 * Conservative deterministic motion cues. This is NOT emotion recognition: it uses
 * transcript emphasis punctuation plus speech-aligned audio energy as weak proxies.
 * A real visual scene-cut/emotion model can later add higher-confidence keyframes.
 */
object MotionKeyframePlanner {
    fun build(
        cues: List<WordCue>,
        rmsBins: FloatArray,
        binDurationSec: Int,
        clipStartMs: Long,
        clipEndMs: Long,
        maxKeyframes: Int = 6
    ): List<MotionKeyframe> {
        if (clipEndMs <= clipStartMs || maxKeyframes <= 0) return emptyList()
        val inClip = cues.filter { it.startUs / 1000L in clipStartMs until clipEndMs }
        if (inClip.isEmpty()) return emptyList()
        val positive = rmsBins.filter { it > 0f }.sorted()
        val median = positive.getOrNull(positive.size / 2) ?: 0f
        val deviations = positive.map { kotlin.math.abs(it - median) }.sorted()
        val mad = deviations.getOrNull(deviations.size / 2) ?: 0f
        val threshold = median + maxOf(mad * 2.5f, median * 0.75f, 0.015f)
        val out = mutableListOf<MotionKeyframe>()
        var lastAt = -5_000L
        for (cue in inClip) {
            val token = cue.word.trim()
            val emphatic = token.endsWith("!") || token.endsWith("?") || token.endsWith("…")
            if (!emphatic) continue
            val sourceMs = cue.startUs / 1000L
            val relativeMs = (sourceMs - clipStartMs).coerceAtLeast(0L)
            if (relativeMs - lastAt < 2_500L) continue
            val bin = if (binDurationSec > 0) (sourceMs / (binDurationSec * 1000L)).toInt() else -1
            val energySpike = bin in rmsBins.indices && rmsBins[bin] >= threshold
            out += MotionKeyframe(
                timeMs = relativeMs,
                durationMs = if (energySpike && token.endsWith("!")) 420L else 720L,
                type = if (energySpike && token.endsWith("!")) MotionKeyframeType.SHAKE else MotionKeyframeType.PUNCH_IN,
                strength = if (energySpike && token.endsWith("!")) 0.012f else 0.10f
            )
            lastAt = relativeMs
            if (out.size >= maxKeyframes) break
        }
        return out
    }
}
