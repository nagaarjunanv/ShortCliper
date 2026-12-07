package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import kotlin.math.abs

data class RawClipProposal(
    val startMs: Long,
    val endMs: Long,
    val hookHeadline: String,
    val llmScore: Int?,
    val summary: String,
    val whyViral: String
)

object ClipBoundarySelector {
    /**
     * Honours both startMs & endMs, snaps edges to nearest Silero VAD speech boundaries
     * within +/-2.5s to prevent mid-sentence cuts, enforces [minDurMs, maxDurMs],
     * and removes overlapping duplicates (>30% overlap).
     */
    fun refineAndSelectDistinct(
        proposals: List<RawClipProposal>,
        vadIntervals: List<VadSpeechInterval>,
        videoDurationMs: Long,
        targetDurationMs: Long,
        minDurationMs: Long = 10_000L,
        maxDurationMs: Long = (targetDurationMs * 1.4).toLong().coerceAtLeast(minDurationMs + 5000L),
        maxClips: Int
    ): List<RawClipProposal> {
        val refined = proposals.map { p ->
            var st = p.startMs.coerceIn(0L, (videoDurationMs - 1000L).coerceAtLeast(0L))
            var en = p.endMs.coerceIn(st + 1000L, videoDurationMs.coerceAtLeast(st + 1000L))

            // Snap start to nearest VAD speech start within +/- 2500ms
            if (vadIntervals.isNotEmpty()) {
                val nearStart = vadIntervals.minByOrNull { abs(it.startMs - st) }
                if (nearStart != null && abs(nearStart.startMs - st) <= 2500L) {
                    st = nearStart.startMs
                }
                val nearEnd = vadIntervals.minByOrNull { abs(it.endMs - en) }
                if (nearEnd != null && abs(nearEnd.endMs - en) <= 2500L && nearEnd.endMs > st + minDurationMs / 2) {
                    en = nearEnd.endMs
                }
            }

            // Enforce duration bounds while honouring the requested range
            val dur = en - st
            val effectiveMin = minDurationMs.coerceAtMost(videoDurationMs)
            if (dur < effectiveMin) {
                en = (st + effectiveMin).coerceAtMost(videoDurationMs)
                if (en - st < effectiveMin) {
                    st = (en - effectiveMin).coerceAtLeast(0L)
                }
            } else if (dur > maxDurationMs) {
                en = (st + maxDurationMs).coerceAtMost(videoDurationMs)
            }

            p.copy(startMs = st, endMs = en)
        }.sortedByDescending { it.llmScore ?: 0 }

        val selected = mutableListOf<RawClipProposal>()
        for (cand in refined) {
            if (selected.size >= maxClips) break
            val overlapsExisting = selected.any { overlapRatio(it.startMs, it.endMs, cand.startMs, cand.endMs) > 0.30 }
            if (!overlapsExisting) {
                selected += cand
            }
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
