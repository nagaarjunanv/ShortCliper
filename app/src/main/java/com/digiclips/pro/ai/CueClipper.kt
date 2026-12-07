package com.digiclips.pro.ai

import com.digiclips.pro.video.WordCue

object CueClipper {
    /**
     * Selects all cues whose [startUs, endUs] intersects [clipStartMs, clipEndMs]
     * and converts them to exact clip-relative [0 .. clipDurationUs] timestamps.
     */
    fun clipCuesToWindow(cues: List<WordCue>, clipStartMs: Long, clipEndMs: Long): List<WordCue> {
        val clipStartUs = clipStartMs * 1000L
        val clipEndUs = clipEndMs * 1000L
        val clipDurUs = (clipEndUs - clipStartUs).coerceAtLeast(0L)
        if (clipDurUs == 0L || cues.isEmpty()) return emptyList()

        return cues.mapNotNull { cue ->
            if (cue.endUs > clipStartUs && cue.startUs < clipEndUs) {
                val relStart = (cue.startUs - clipStartUs).coerceIn(0L, clipDurUs)
                val relEnd = (cue.endUs - clipStartUs).coerceIn(0L, clipDurUs)
                if (relEnd > relStart) {
                    cue.copy(startUs = relStart, endUs = relEnd)
                } else null
            } else null
        }
    }
}
