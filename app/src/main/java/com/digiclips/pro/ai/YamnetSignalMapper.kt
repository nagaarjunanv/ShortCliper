package com.digiclips.pro.ai

/**
 * Maps the Google YAMNet AudioSet output indices into conservative clip-selection events.
 * Scores are not calibrated probabilities; thresholds are deliberately conservative starting
 * points and should be tuned against labelled DigiClips footage.
 */
object YamnetSignalMapper {
    private data class EventGroup(val kind: String, val indices: IntArray, val threshold: Float)

    private val groups = listOf(
        EventGroup("laughter", intArrayOf(13, 14, 15, 16, 17, 18), 0.16f),
        EventGroup("applause", intArrayOf(58, 62), 0.16f),
        EventGroup("cheering", intArrayOf(61), 0.16f),
        EventGroup("vocal_reaction", intArrayOf(6, 8, 9, 11, 39), 0.18f)
    )

    fun map(scores: FloatArray, windowStartSample: Long): List<HighlightSignal> {
        if (scores.size < 521 || windowStartSample < 0L) return emptyList()
        val startMs = (windowStartSample * 1_000L / 16_000L).coerceAtLeast(0L)
        val endMs = startMs + 975L
        return groups.mapNotNull { group ->
            val peak = group.indices.maxOfOrNull { scores[it].takeIf { v -> v.isFinite() }?.coerceIn(0f, 1f) ?: 0f } ?: 0f
            if (peak < group.threshold) null
            else HighlightSignal(startMs, endMs, group.kind, peak, 0.66f)
        }
    }
}
