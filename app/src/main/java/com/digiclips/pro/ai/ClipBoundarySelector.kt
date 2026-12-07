package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval

data class RawClipProposal(
    val startMs: Long,
    val endMs: Long,
    val hookHeadline: String,
    val llmScore: Int?,
    val summary: String,
    val whyViral: String,
    val hookStartMs: Long? = null
)

object ClipBoundarySelector {
    /**
     * Refines AI-selected windows to complete speech boundaries. It deliberately
     * never stretches a short proposal to an arbitrary target duration: proposals
     * that are too short are discarded rather than padded with unrelated footage.
     */
    fun refineAndSelectDistinct(
        proposals: List<RawClipProposal>,
        vadIntervals: List<VadSpeechInterval>,
        videoDurationMs: Long,
        targetDurationMs: Long,
        minDurationMs: Long = 4_000L,
        maxDurationMs: Long = (targetDurationMs * 1.4).toLong().coerceAtLeast(minDurationMs + 5_000L),
        maxClips: Int
    ): List<RawClipProposal> {
        val refined = proposals.mapNotNull { p ->
            var st = p.startMs.coerceIn(0L, (videoDurationMs - 1L).coerceAtLeast(0L))
            var en = p.endMs.coerceIn(st + 1L, videoDurationMs.coerceAtLeast(st + 1L))

            if (vadIntervals.isNotEmpty()) {
                val nearStart = vadIntervals.minByOrNull { kotlin.math.abs(it.startMs - st) }
                if (nearStart != null && kotlin.math.abs(nearStart.startMs - st) <= 2_500L) {
                    st = nearStart.startMs
                }
                val nearEnd = vadIntervals.minByOrNull { kotlin.math.abs(it.endMs - en) }
                if (nearEnd != null && kotlin.math.abs(nearEnd.endMs - en) <= 2_500L && nearEnd.endMs > st) {
                    en = nearEnd.endMs
                }
            }

            // If the model proposes a long window, finish at a nearby complete
            // speech interval instead of cutting at an arbitrary max-duration point.
            if (en - st > maxDurationMs) {
                val limit = st + maxDurationMs
                val completeEnd = vadIntervals
                    .map { it.endMs }
                    .filter { it > st + minDurationMs && it <= limit + 1_500L }
                    .maxOrNull()
                en = completeEnd ?: limit
            }

            // Do not invent footage to meet a target length. Keep only real moments
            // that still have enough duration to communicate a complete thought.
            val effectiveMin = minDurationMs.coerceAtMost(videoDurationMs)
            if (en - st < effectiveMin) return@mapNotNull null
            if (en <= st) return@mapNotNull null
            p.copy(startMs = st, endMs = en, hookStartMs = p.hookStartMs?.takeIf { it in st..en })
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
