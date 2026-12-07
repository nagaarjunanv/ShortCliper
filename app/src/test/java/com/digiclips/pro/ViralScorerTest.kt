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
}
