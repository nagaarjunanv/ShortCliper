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

    /** Repairs old, corrupt or partially initialized rectangles before applying gestures. */
    fun normalize(rect: NormalizedCropRect): NormalizedCropRect {
        val rawLeft = rect.left.takeIf { it.isFinite() } ?: 0f
        val rawTop = rect.top.takeIf { it.isFinite() } ?: 0f
        val rawRight = rect.right.takeIf { it.isFinite() } ?: 1f
        val rawBottom = rect.bottom.takeIf { it.isFinite() } ?: 1f
        val left = rawLeft.coerceIn(0f, 1f - MIN_WIDTH)
        val top = rawTop.coerceIn(0f, 1f - MIN_HEIGHT)
        val right = rawRight.coerceIn(left + MIN_WIDTH, 1f)
        val bottom = rawBottom.coerceIn(top + MIN_HEIGHT, 1f)
        return NormalizedCropRect(left, top, right, bottom)
    }

    fun move(rect: NormalizedCropRect, dx: Float, dy: Float): NormalizedCropRect {
        val base = normalize(rect)
        val safeDx = dx.takeIf { it.isFinite() } ?: 0f
        val safeDy = dy.takeIf { it.isFinite() } ?: 0f
        val width = base.right - base.left
        val height = base.bottom - base.top
        val left = (base.left + safeDx).coerceIn(0f, 1f - width)
        val top = (base.top + safeDy).coerceIn(0f, 1f - height)
        return NormalizedCropRect(left, top, left + width, top + height)
    }

    fun resize(rect: NormalizedCropRect, handle: CropResizeHandle, dx: Float, dy: Float): NormalizedCropRect {
        val base = normalize(rect)
        var left = base.left
        var top = base.top
        var right = base.right
        var bottom = base.bottom
        val safeDx = dx.takeIf { it.isFinite() } ?: 0f
        val safeDy = dy.takeIf { it.isFinite() } ?: 0f

        if (handle.movesLeft) left = (left + safeDx).coerceIn(0f, right - MIN_WIDTH)
        if (handle.movesRight) right = (right + safeDx).coerceIn(left + MIN_WIDTH, 1f)
        if (handle.movesTop) top = (top + safeDy).coerceIn(0f, bottom - MIN_HEIGHT)
        if (handle.movesBottom) bottom = (bottom + safeDy).coerceIn(top + MIN_HEIGHT, 1f)

        return NormalizedCropRect(left, top, right, bottom)
    }
}
