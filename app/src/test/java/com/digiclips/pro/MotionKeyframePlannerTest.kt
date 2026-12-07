package com.digiclips.pro

import com.digiclips.pro.ai.MotionKeyframePlanner
import com.digiclips.pro.editor.MotionKeyframeType
import com.digiclips.pro.video.WordCue
import org.junit.Assert.*
import org.junit.Test

class MotionKeyframePlannerTest {
    @Test fun addsPunchInForEmphaticSpeechAndShakeOnlyForSpeechAlignedEnergySpike() {
        val cues = listOf(
            WordCue("normal", 1_000_000L, 1_200_000L),
            WordCue("twist!", 4_000_000L, 4_300_000L),
            WordCue("wow!", 9_000_000L, 9_300_000L)
        )
        val rms = floatArrayOf(0.05f, 0.05f, 0.05f, 0.05f, 0.8f, 0.05f, 0.05f, 0.05f, 0.05f, 0.05f)
        val result = MotionKeyframePlanner.build(cues, rms, 1, 0L, 12_000L)
        assertEquals(2, result.size)
        assertEquals(MotionKeyframeType.SHAKE, result.first().type)
        assertEquals(MotionKeyframeType.PUNCH_IN, result.last().type)
        assertEquals(4_000L, result.first().timeMs)
    }

    @Test fun noPunctuationMeansNoInventedMotionEvents() {
        val result = MotionKeyframePlanner.build(
            listOf(WordCue("hello", 1_000_000L, 1_300_000L)), floatArrayOf(1f), 1, 0L, 5_000L
        )
        assertTrue(result.isEmpty())
    }
}
