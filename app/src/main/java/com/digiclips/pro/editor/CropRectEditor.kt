package com.digiclips.pro.editor

/** Handles normalized crop-box manipulation without allowing inversion or out-of-frame values. */
enum class CropResizeHandle(
    val movesLeft: Boolean = false,
    val movesTop: Boolean = false,
    val movesRight: Boolean = false,
    val movesBottom: Boolean = false
) {
    TOP_LEFT(true, true), TOP(false, true), TOP_RIGHT(false, true, true),
    LEFT(true), RIGHT(false, false, true),
    BOTTOM_LEFT(true, false, false, true), BOTTOM(false, false, false, true),
    BOTTOM_RIGHT(false, false, true, true)
}

object CropRectEditor {
    const val MIN_WIDTH = 0.08f
    const val MIN_HEIGHT = 0.08f

    fun move(rect: NormalizedCropRect, dx: Float, dy: Float): NormalizedCropRect {
        val width = (rect.right - rect.left).coerceIn(MIN_WIDTH, 1f)
        val height = (rect.bottom - rect.top).coerceIn(MIN_HEIGHT, 1f)
        val left = (rect.left + dx).coerceIn(0f, 1f - width)
        val top = (rect.top + dy).coerceIn(0f, 1f - height)
        return NormalizedCropRect(left, top, left + width, top + height)
    }

    fun resize(rect: NormalizedCropRect, handle: CropResizeHandle, dx: Float, dy: Float): NormalizedCropRect {
        var left = rect.left.coerceIn(0f, 1f)
        var top = rect.top.coerceIn(0f, 1f)
        var right = rect.right.coerceIn(0f, 1f)
        var bottom = rect.bottom.coerceIn(0f, 1f)

        if (handle.movesLeft) left = (left + dx).coerceIn(0f, right - MIN_WIDTH)
        if (handle.movesRight) right = (right + dx).coerceIn(left + MIN_WIDTH, 1f)
        if (handle.movesTop) top = (top + dy).coerceIn(0f, bottom - MIN_HEIGHT)
        if (handle.movesBottom) bottom = (bottom + dy).coerceIn(top + MIN_HEIGHT, 1f)

        return NormalizedCropRect(left, top, right, bottom)
    }
}
