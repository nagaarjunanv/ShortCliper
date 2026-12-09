package com.digiclips.pro

import com.digiclips.pro.ai.HighlightDiscovery
import com.digiclips.pro.ai.HighlightSignal
import com.digiclips.pro.audio.VadSpeechInterval
import org.junit.Assert.assertTrue
import org.junit.Test

class HighlightDiscoveryVisualTest {
    @Test
    fun visualMotionAndFaceReactionsBoostCandidateWindows() {
        val rms = FloatArray(120) { 0.3f }
        val vad = listOf(
            VadSpeechInterval(10_000L, 40_000L),
            VadSpeechInterval(70_000L, 100_000L)
        )
        val signals = listOf(
            HighlightSignal(75_000L, 85_000L, kind = "visual_motion", strength = 0.92f, confidence = 0.85f),
            HighlightSignal(76_000L, 86_000L, kind = "face_reaction", strength = 0.90f, confidence = 0.88f)
        )
        val windows = HighlightDiscovery.discover(
            durationMs = 120_000L,
            targetDurationMs = 30_000L,
            rmsBins = rms,
            binDurationSec = 1,
            vadIntervals = vad,
            externalSignals = signals,
            limit = 5
        )
        val top = windows.maxByOrNull { it.score }!!
        assertTrue("Expected top window near visual+face reaction (70-100s), got ${top.startMs}..${top.endMs}", top.startMs >= 55_000L)
        assertTrue(top.evidence.any { it.contains("Visual") })
        assertTrue(top.evidence.any { it.contains("Face") })
    }
}
