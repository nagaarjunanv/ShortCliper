package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.editor.ClipStoryboard

data class RawClipProposal(
    val startMs: Long,
    val endMs: Long,
    val hookHeadline: String,
    val llmScore: Int?,
    val summary: String,
    val whyViral: String,
    val hookStartMs: Long? = null,
    val storyboard: ClipStoryboard = ClipStoryboard()
)

object ClipBoundarySelector {
    /**
     * The requested duration is a hard output contract. Candidate discovery supplies a
     * full target-length window; the LLM is allowed to rank it and mark a hook, but it
     * cannot silently shorten or move the trim outside that window.
     *
     * For older/short proposals, centre the exact target window around the proposal.
     * A nearby VAD start may shift the window, but the duration remains unchanged.
     */
    fun refineAndSelectDistinct(
        proposals: List<RawClipProposal>,
        vadIntervals: List<VadSpeechInterval>,
        videoDurationMs: Long,
        targetDurationMs: Long,
        minDurationMs: Long = 4_000L,
        maxClips: Int
    ): List<RawClipProposal> {
        if (videoDurationMs < 1_000L || targetDurationMs < 1_000L || maxClips <= 0) return emptyList()
        val exactLength = targetDurationMs.coerceAtMost(videoDurationMs)
        val refined = proposals.mapNotNull { p ->
            if (p.endMs <= p.startMs) return@mapNotNull null
            val center = (p.startMs.coerceAtLeast(0L) + p.endMs.coerceAtMost(videoDurationMs)) / 2L
            var st = (center - exactLength / 2L).coerceIn(0L, (videoDurationMs - exactLength).coerceAtLeast(0L))

            // Snap only the start edge, preserving the exact requested duration.
            val nearStart = vadIntervals.minByOrNull { kotlin.math.abs(it.startMs - st) }
            if (nearStart != null && kotlin.math.abs(nearStart.startMs - st) <= 1_200L) {
                st = nearStart.startMs.coerceIn(0L, (videoDurationMs - exactLength).coerceAtLeast(0L))
            }
            val en = st + exactLength
            if (en - st < minDurationMs.coerceAtMost(exactLength)) return@mapNotNull null
            p.copy(
                startMs = st,
                endMs = en,
                hookStartMs = p.hookStartMs?.takeIf { it in st..en }
            )
        }.sortedByDescending { it.llmScore ?: 0 }

        val selected = mutableListOf<RawClipProposal>()
        for (cand in refined) {
            if (selected.size >= maxClips) break
            val overlapsExisting = selected.any {
                overlapRatio(it.startMs, it.endMs, cand.startMs, cand.endMs) > 0.30
            }
            if (!overlapsExisting) selected += cand
        }
        return selected
    }

    fun overlapRatio(aStart: Long, aEnd: Long, bStart: Long, bEnd: Long): Double {
        val interStart = maxOf(aStart, bStart)
        val interEnd = minOf(aEnd, bEnd)
        if (interEnd <= interStart) return 0.0
        val inter = (interEnd - interStart).toDouble()
        val minLen = minOf(aEnd - aStart, bEnd - bStart).coerceAtLeast(1L).toDouble()
        return inter / minLen
    }
}
