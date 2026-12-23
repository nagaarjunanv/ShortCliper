package com.digiclips.pro

import com.digiclips.pro.ai.HighlightSignal
import com.digiclips.pro.ai.MotionKeyframePlanner
import com.digiclips.pro.editor.MotionKeyframeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionKeyframePlannerTest {
    @Test fun laughterCanCreateEditAccentWithoutTranscript() {
        val keyframes = MotionKeyframePlanner.build(
            cues = emptyList(),
            rmsBins = FloatArray(0),
            binDurationSec = 1,
            clipStartMs = 10_000L,
            clipEndMs = 40_000L,
            signals = listOf(HighlightSignal(19_000L, 20_000L, "laughter", 0.95f, 0.9f))
        )
        assertEquals(1, keyframes.size)
        assertEquals(MotionKeyframeType.PUNCH_IN, keyframes.single().type)
        assertEquals(9_500L, keyframes.single().timeMs)
    }

    @Test fun localVisualMotionCreatesGentleZoomAccent() {
        val keyframes = MotionKeyframePlanner.build(
            emptyList(), FloatArray(0), 1, 0L, 30_000L,
            signals = listOf(HighlightSignal(8_000L, 9_000L, "visual_motion", 0.9f, 0.8f))
        )
        assertTrue(keyframes.any { it.type == MotionKeyframeType.ZOOM_IN })
    }

    @Test fun nearbyEventsDoNotCreateCrowdedEditAccents() {
        val keyframes = MotionKeyframePlanner.build(
            emptyList(), FloatArray(0), 1, 0L, 30_000L,
            signals = listOf(
                HighlightSignal(5_000L, 5_500L, "laughter", 0.9f, 0.9f),
                HighlightSignal(6_000L, 6_500L, "applause", 0.9f, 0.9f)
            )
        )
        assertEquals(1, keyframes.size)
    }
}
