package com.digiclips.pro.editor

/**
 * Maps an editor-local clip timeline (starting at 00:00) to timestamps in the
 * original source file. Trimming changes only the selected source window.
 */
data class ClipTimelineWindow(
    val sourceStartMs: Long,
    val sourceEndMs: Long
) {
    val durationMs: Long
        get() = (sourceEndMs - sourceStartMs).coerceAtLeast(0L)

    fun toSourceMs(localMs: Long): Long =
        sourceStartMs + localMs.coerceIn(0L, durationMs)

    fun toLocalMs(sourceMs: Long): Long =
        (sourceMs - sourceStartMs).coerceIn(0L, durationMs)
}
