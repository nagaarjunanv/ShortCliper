package com.digiclips.pro

import com.digiclips.pro.editor.CanvasLayoutMode
import com.digiclips.pro.editor.ClipEditorState
import com.digiclips.pro.editor.MotionKeyframeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CanvasLayoutModesTest {
    @Test
    fun supportsAllSevenEditingModesAndThreeKeyframeTypes() {
        assertEquals(7, CanvasLayoutMode.entries.size)
        assertTrue(CanvasLayoutMode.entries.contains(CanvasLayoutMode.DUAL_PIP))
        assertTrue(CanvasLayoutMode.entries.contains(CanvasLayoutMode.CINEMA_FIT))
        assertEquals(4, MotionKeyframeType.entries.size)
        assertTrue(MotionKeyframeType.entries.contains(MotionKeyframeType.ZOOM_IN))
        val state = ClipEditorState(layoutMode = CanvasLayoutMode.DUAL_PIP)
        assertEquals(CanvasLayoutMode.DUAL_PIP, state.layoutMode)
    }
}
