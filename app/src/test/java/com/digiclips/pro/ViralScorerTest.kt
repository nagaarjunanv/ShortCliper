package com.digiclips.pro

import com.digiclips.pro.ai.ViralScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViralScorerTest {
    @Test
    fun handlesUnavailableSignalsHonestlyWithoutArtificialFloors() {
        val silentBins = FloatArray(10) { 0f }
        val scored = ViralScorer.scoreClipFromBins(
            binRmsValues = silentBins,
            binDurationSec = 5,
            cues = emptyList(),
            startMs = 0L,
            endMs = 30_000L,
            qwenScore = null
        )
        assertEquals(0, scored.energyScore)
        assertNull(scored.pacingScore)
        assertNull(scored.hookSignalScore)
        assertNull(scored.aiInterestScore)
        assertEquals(0, scored.totalScore)
        assertTrue(scored.reasonBreakdown.contains("N/A"))
    }
    @Test
    fun semanticReasoningOutweighsRawLoudness() {
        val cues = listOf(
            com.digiclips.pro.video.WordCue("That", 0, 300_000),
            com.digiclips.pro.video.WordCue("was", 300_000, 600_000),
            com.digiclips.pro.video.WordCue("unexpected", 600_000, 1_000_000)
        )
        val scored = ViralScorer.scoreClipFromBins(
            binRmsValues = FloatArray(6) { 0.20f },
            binDurationSec = 5,
            cues = cues,
            startMs = 0L,
            endMs = 30_000L,
            qwenScore = 90
        )
        assertTrue(scored.totalScore >= 60)
        assertTrue(scored.reasonBreakdown.contains("weight 60%"))
    }

}
