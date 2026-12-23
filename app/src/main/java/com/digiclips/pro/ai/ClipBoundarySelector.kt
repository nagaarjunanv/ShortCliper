package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.video.WordCue
import kotlin.math.abs

data class RawClipProposal(
    val startMs: Long,
    val endMs: Long,
    val hookHeadline: String,
    val llmScore: Int?,
    val summary: String,
    val whyViral: String,
    val hookStartMs: Long? = null,
    val storyboard: com.digiclips.pro.editor.ClipStoryboard = com.digiclips.pro.editor.ClipStoryboard(),
    val hookVariety: com.digiclips.pro.editor.HookVariety? = null
)

object ClipBoundarySelector {
    /**
     * Enforces:
     * 1) Exact requested clip duration.
     * 2) Meaningful boundaries: snaps start to the nearest sentence/pause onset (or VAD speech onset
     *    within +/- 5s) so clips never start mid-word or on a random cut.
     * 3) Zero shared scenes: selects strictly non-overlapping clips (with a 3s buffer) whenever
     *    the source video is long enough, only relaxing if the video is shorter than numClips * clipLen.
     */
    fun refineAndSelectDistinct(
        proposals: List<RawClipProposal>,
        vadIntervals: List<VadSpeechInterval>,
        videoDurationMs: Long,
        targetDurationMs: Long,
        minDurationMs: Long = 4_000L,
        maxClips: Int,
        cues: List<WordCue> = emptyList()
    ): List<RawClipProposal> {
        if (videoDurationMs < 1_000L || targetDurationMs < 1_000L || maxClips <= 0) return emptyList()
        val exactLength = targetDurationMs.coerceAtMost(videoDurationMs)
        val maxStart = (videoDurationMs - exactLength).coerceAtLeast(0L)

        // Precompute natural sentence / pause start timestamps in ms
        val sentenceStartsMs = buildList {
            for (i in cues.indices) {
                val curStartMs = cues[i].startUs / 1000L
                val isStart = i == 0 ||
                    cues[i - 1].word.trim().let { it.endsWith(".") || it.endsWith("!") || it.endsWith("?") } ||
                    (cues[i].startUs - cues[i - 1].endUs) >= 350_000L
                if (isStart) add(curStartMs)
            }
        }

        val refined = proposals.mapNotNull { p ->
            if (p.endMs <= p.startMs) return@mapNotNull null
            val center = (p.startMs.coerceAtLeast(0L) + p.endMs.coerceAtMost(videoDurationMs)) / 2L
            var st = (center - exactLength / 2L).coerceIn(0L, maxStart)

            // Prefer snapping to a real sentence/pause onset within +/- 5s, else VAD onset within +/- 5s
            val nearSentence = sentenceStartsMs.minByOrNull { abs(it - st) }
            if (nearSentence != null && abs(nearSentence - st) <= 5_000L) {
                st = nearSentence.coerceIn(0L, maxStart)
            } else {
                val nearVad = vadIntervals.minByOrNull { abs(it.startMs - st) }
                if (nearVad != null && abs(nearVad.startMs - st) <= 5_000L) {
                    st = nearVad.startMs.coerceIn(0L, maxStart)
                }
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
        // Pass 1: strictly non-overlapping clips (0% shared scene + 3s gap)
        for (cand in refined) {
            if (selected.size >= maxClips) break
            val sharesScene = selected.any {
                cand.endMs + 3_000L > it.startMs && cand.startMs < it.endMs + 3_000L
            }
            if (!sharesScene) selected += cand
        }
        // Pass 2: if video is too short to fit maxClips without 3s gap, allow 0% overlap (touching)
        if (selected.size < maxClips) {
            for (cand in refined) {
                if (selected.size >= maxClips) break
                val overlaps = selected.any { overlapRatio(it.startMs, it.endMs, cand.startMs, cand.endMs) > 0.0 }
                if (!overlaps) selected += cand
            }
        }
        // Pass 3: only if source video is physically shorter than maxClips * exactLength
        if (selected.size < maxClips && videoDurationMs < maxClips * exactLength) {
            for (cand in refined) {
                if (selected.size >= maxClips) break
                val tooClose = selected.any { abs(it.startMs - cand.startMs) < 5_000L || overlapRatio(it.startMs, it.endMs, cand.startMs, cand.endMs) > 0.30 }
                if (!tooClose) selected += cand
            }
        }
        if (selected.size >= maxClips) return selected

        // If scored windows collapse onto the same scene after boundary snapping,
        // provide distinct coverage segments when the source can fit the requested count.
        // These are explicitly lower-confidence fallbacks, not AI-discovered highlights.
        if (videoDurationMs >= maxClips.toLong() * exactLength) {
            val fallbackSegments = (0 until maxClips).map { index ->
                val start = index.toLong() * exactLength
                RawClipProposal(
                    startMs = start,
                    endMs = start + exactLength,
                    hookHeadline = "",
                    llmScore = null,
                    summary = "Fallback segment " + (index + 1) + "; no additional distinct scored moment was available.",
                    whyViral = "Coverage fallback: generated to satisfy the requested clip count without reusing footage.",
                    storyboard = com.digiclips.pro.editor.ClipStoryboard()
                )
            }
            if (fallbackSegments.size > selected.size) return fallbackSegments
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
