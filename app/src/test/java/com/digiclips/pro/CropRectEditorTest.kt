package com.digiclips.pro

import com.digiclips.pro.editor.CropRectEditor
import com.digiclips.pro.editor.CropResizeHandle
import com.digiclips.pro.editor.NormalizedCropRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CropRectEditorTest {
    @Test
    fun movingCropPreservesSizeAndClampsInsideFrame() {
        val start = NormalizedCropRect(0.2f, 0.2f, 0.6f, 0.7f)
        val moved = CropRectEditor.move(start, 0.8f, -0.8f)
        assertEquals(0f, moved.top, 0.0001f)
        assertEquals(1f, moved.right, 0.0001f)
        assertEquals(0.4f, moved.right - moved.left, 0.0001f)
        assertEquals(0.5f, moved.bottom - moved.top, 0.0001f)
    }

    @Test
    fun allEightHandlesResizeWithoutInvertingOrLeavingFrame() {
        val start = NormalizedCropRect(0.2f, 0.2f, 0.8f, 0.8f)
        CropResizeHandle.entries.forEach { handle ->
            val resized = CropRectEditor.resize(start, handle, 0.35f, 0.35f)
            assertTrue(resized.left >= 0f && resized.top >= 0f)
            assertTrue(resized.right <= 1f && resized.bottom <= 1f)
            assertTrue(resized.right - resized.left >= CropRectEditor.MIN_WIDTH - 0.0001f)
            assertTrue(resized.bottom - resized.top >= CropRectEditor.MIN_HEIGHT - 0.0001f)
        }
    }
}
