package com.digiclips.pro

import com.digiclips.pro.ai.HighlightDiscovery
import com.digiclips.pro.ai.HighlightSignal
import com.digiclips.pro.audio.VadSpeechInterval
import org.junit.Assert.*
import org.junit.Test

class HighlightDiscoveryTest {
    @Test fun replayPeakAndSpeechActivityProduceRankedCandidates() {
        val rms = FloatArray(120) { 0.05f }
        rms[40] = 0.9f
        val result = HighlightDiscovery.discover(
            durationMs = 600_000L,
            targetDurationMs = 30_000L,
            rmsBins = rms,
            binDurationSec = 5,
            vadIntervals = listOf(VadSpeechInterval(185_000, 235_000)),
            externalSignals = listOf(HighlightSignal(190_000, 210_000, "replay", 1f)),
            limit = 10
        )
        assertTrue(result.isNotEmpty())
        assertTrue(result.size <= 10)
        assertTrue(result.any { it.startMs <= 200_000 && it.endMs >= 200_000 })
        assertTrue(result.first().score >= 0)
    }

    @Test fun recoveredFoundationMomentContributesIndependentCandidateEvidence() {
        val result = HighlightDiscovery.discover(
            durationMs = 180_000L,
            targetDurationMs = 30_000L,
            rmsBins = FloatArray(180) { 0.01f },
            binDurationSec = 1,
            vadIntervals = emptyList(),
            externalSignals = listOf(HighlightSignal(42_000L, 58_000L, "foundation_moment", 0.94f, 0.82f)),
            limit = 5
        )
        assertTrue(result.isNotEmpty())
        assertTrue(result.any { candidate ->
            candidate.startMs <= 50_000L && candidate.endMs >= 50_000L &&
                candidate.evidence.any { it.contains("Recovered-engine") }
        })
    }

    @Test fun emptySignalsStillReturnSafeFallbackWindow() {
        val result = HighlightDiscovery.discover(40_000, 30_000, floatArrayOf(), 5, emptyList())
        assertEquals(1, result.size)
        assertTrue(result.single().endMs <= 40_000)
    }
}
