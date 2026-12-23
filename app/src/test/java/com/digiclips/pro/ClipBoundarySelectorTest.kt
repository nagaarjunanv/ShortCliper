package com.digiclips.pro

import com.digiclips.pro.ai.ClipBoundarySelector
import com.digiclips.pro.ai.RawClipProposal
import com.digiclips.pro.audio.VadSpeechInterval
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipBoundarySelectorTest {
    @Test
    fun preservesExactRequestedDurationSnapsStartAndRemovesOverlaps() {
        val vad = listOf(
            VadSpeechInterval(10_000L, 14_000L),
            VadSpeechInterval(14_500L, 38_000L),
            VadSpeechInterval(60_000L, 88_000L)
        )
        val proposals = listOf(
            RawClipProposal(11_200L, 37_100L, "Hook 1", 92, "Sum 1", "Why 1", 22_000L),
            RawClipProposal(12_000L, 36_000L, "Dup 1", 85, "Dup", "Overlap"),
            RawClipProposal(61_000L, 87_200L, "Hook 2", 88, "Sum 2", "Why 2")
        )
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = proposals,
            vadIntervals = vad,
            videoDurationMs = 120_000L,
            targetDurationMs = 30_000L,
            maxClips = 2
        )
        assertEquals(2, selected.size)
        assertEquals(10_000L, selected[0].startMs)
        assertEquals(40_000L, selected[0].endMs)
        assertEquals(22_000L, selected[0].hookStartMs)
        assertEquals(60_000L, selected[1].startMs)
        assertEquals(90_000L, selected[1].endMs)
        assertEquals(30_000L, selected[0].endMs - selected[0].startMs)
        assertEquals(30_000L, selected[1].endMs - selected[1].startMs)
        assertTrue(ClipBoundarySelector.overlapRatio(selected[0].startMs, selected[0].endMs, selected[1].startMs, selected[1].endMs) == 0.0)
    }
    @Test
    fun fillsRequestedCountWithDistinctFallbackSegmentsWhenSnappingCollapsesCandidates() {
        val proposals = listOf(
            RawClipProposal(10_000L, 40_000L, "Only scored hook", 95, "Summary", "Why"),
            RawClipProposal(12_000L, 42_000L, "Duplicate scene", 90, "Duplicate", "Same scene")
        )
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = proposals,
            vadIntervals = emptyList(),
            videoDurationMs = 60_000L,
            targetDurationMs = 30_000L,
            maxClips = 2
        )
        assertEquals(2, selected.size)
        assertEquals(0L, selected[0].startMs)
        assertEquals(30_000L, selected[0].endMs)
        assertEquals(30_000L, selected[1].startMs)
        assertEquals(60_000L, selected[1].endMs)
        assertTrue(selected.all { it.whyViral.contains("Coverage fallback") })
        assertEquals(0.0, ClipBoundarySelector.overlapRatio(
            selected[0].startMs, selected[0].endMs, selected[1].startMs, selected[1].endMs
        ), 0.0)
    }

    @Test
    fun expandsShortModelProposalToRequestedCandidateWindowInsteadOfReturning14Seconds() {
        val proposal = RawClipProposal(10_000L, 12_000L, "Short hook", 99, "Summary", "Why")
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = listOf(proposal),
            vadIntervals = emptyList(),
            videoDurationMs = 60_000L,
            targetDurationMs = 15_000L,
            maxClips = 1
        )
        assertEquals(1, selected.size)
        assertEquals(15_000L, selected.single().endMs - selected.single().startMs)
    }

    @Test
    fun dropsHookMarkerWhenItFallsOutsideRefinedClip() {
        val proposal = RawClipProposal(10_000L, 30_000L, "Hook", 90, "Summary", "Why", 45_000L)
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = listOf(proposal),
            vadIntervals = emptyList(),
            videoDurationMs = 60_000L,
            targetDurationMs = 20_000L,
            maxClips = 1
        )
        assertEquals(1, selected.size)
        assertEquals(null, selected.single().hookStartMs)
    }

    @Test
    fun clampsToFullSourceWhenSourceIsShorterThanRequestedDuration() {
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = listOf(RawClipProposal(2_000L, 12_000L, "Hook", 90, "Summary", "Why")),
            vadIntervals = emptyList(),
            videoDurationMs = 14_000L,
            targetDurationMs = 30_000L,
            maxClips = 1
        )
        assertEquals(1, selected.size)
        assertEquals(14_000L, selected.single().endMs - selected.single().startMs)
    }


    @Test
    fun snapsToSentenceBoundaryAndPreventsSharedScenes() {
        val cues = listOf(
            com.digiclips.pro.video.WordCue("First", 5_000_000L, 5_400_000L),
            com.digiclips.pro.video.WordCue("sentence.", 5_400_000L, 6_000_000L),
            com.digiclips.pro.video.WordCue("Second", 10_200_000L, 10_600_000L),
            com.digiclips.pro.video.WordCue("hook!", 10_600_000L, 11_000_000L)
        )
        val proposals = listOf(
            RawClipProposal(12_000L, 42_000L, "Hook A", 92, "Sum A", "Why A"),
            RawClipProposal(25_000L, 55_000L, "Overlapping B", 88, "Sum B", "Why B"),
            RawClipProposal(60_000L, 90_000L, "Distinct C", 84, "Sum C", "Why C")
        )
        val selected = ClipBoundarySelector.refineAndSelectDistinct(
            proposals = proposals,
            vadIntervals = emptyList(),
            videoDurationMs = 120_000L,
            targetDurationMs = 30_000L,
            maxClips = 2,
            cues = cues
        )
        assertEquals(2, selected.size)
        assertEquals(10_200L, selected[0].startMs)
        assertTrue(ClipBoundarySelector.overlapRatio(selected[0].startMs, selected[0].endMs, selected[1].startMs, selected[1].endMs) == 0.0)
    }

}
