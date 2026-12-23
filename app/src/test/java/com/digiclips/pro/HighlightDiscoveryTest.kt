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

    @Test fun laughterAndActionAreRankedAsDistinctSemanticEvents() {
        val signals = listOf(
            HighlightSignal(20_000, 25_000, "laughter", 0.98f, 0.96f),
            HighlightSignal(100_000, 110_000, "action_event", 0.92f, 0.90f)
        )
        val result = HighlightDiscovery.discover(180_000, 20_000, FloatArray(180) { 0.01f }, 1, emptyList(), signals, 6)
        assertTrue(result.any { it.evidence.contains("Laughter event detected") })
        assertTrue(result.any { it.evidence.contains("Recognized action event") })
    }

    @Test fun sceneCutsAnchorCandidatesButNeverBecomePositiveInterestEvidence() {
        val result = HighlightDiscovery.discover(120_000, 20_000, FloatArray(120) { 0.05f }, 1, emptyList(),
            listOf(HighlightSignal(60_000, 60_500, "scene_cut", 1f, 1f)), 10)
        val cutWindow = result.first { it.startMs <= 60_250L && it.endMs >= 60_250L }
        assertFalse(cutWindow.evidence.any { it.contains("scene", ignoreCase = true) })
    }

    @Test fun genericAudioBurstIsNeverDescribedAsLaughter() {
        val result = HighlightDiscovery.discover(60_000, 20_000,
            FloatArray(60) { if (it == 20) 0.8f else 0.05f }, 1, emptyList(), emptyList(), 5)
        assertTrue(result.none { it.evidence.any { e -> e.contains("laughter", ignoreCase = true) } })
    }

    @Test fun highPriorityLaughterSurvivesLongVideoSeedLimit() {
        val lowPriorityFaces = (0 until 240).map { i ->
            val start = i * 3_000L
            HighlightSignal(start, start + 500L, "face_presence", 1f, 1f)
        }
        val signals = lowPriorityFaces + HighlightSignal(800_000L, 801_000L, "laughter", 0.96f, 0.96f)
        val result = HighlightDiscovery.discover(
            1_000_000L, 20_000L, FloatArray(1_000) { 0.05f }, 1, emptyList(), signals, 10
        )
        assertTrue(result.any { it.evidence.contains("Laughter event detected") })
    }

    @Test fun emptySignalsStillReturnSafeFallbackWindow() {
        val result = HighlightDiscovery.discover(40_000, 30_000, floatArrayOf(), 5, emptyList())
        assertEquals(1, result.size)
        assertTrue(result.single().endMs <= 40_000)
    }
}
