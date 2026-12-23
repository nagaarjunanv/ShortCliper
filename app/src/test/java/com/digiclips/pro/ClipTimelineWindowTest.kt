package com.digiclips.pro

import com.digiclips.pro.editor.ClipTimelineWindow
import org.junit.Assert.assertEquals
import org.junit.Test

class ClipTimelineWindowTest {
    @Test fun mapsThirtySecondClipToZeroBasedTimeline() {
        val window = ClipTimelineWindow(125_000L, 155_000L)
        assertEquals(30_000L, window.durationMs)
        assertEquals(125_000L, window.toSourceMs(0L))
        assertEquals(140_000L, window.toSourceMs(15_000L))
        assertEquals(155_000L, window.toSourceMs(30_000L))
        assertEquals(0L, window.toLocalMs(125_000L))
        assertEquals(30_000L, window.toLocalMs(155_000L))
    }

    @Test fun clampsLocalAndSourcePositionsToClipBounds() {
        val window = ClipTimelineWindow(10_000L, 40_000L)
        assertEquals(10_000L, window.toSourceMs(-500L))
        assertEquals(40_000L, window.toSourceMs(99_000L))
        assertEquals(0L, window.toLocalMs(-1L))
        assertEquals(30_000L, window.toLocalMs(99_000L))
    }

    @Test fun emptyOrReversedWindowHasNoNegativeDuration() {
        assertEquals(0L, ClipTimelineWindow(20_000L, 10_000L).durationMs)
    }
}
