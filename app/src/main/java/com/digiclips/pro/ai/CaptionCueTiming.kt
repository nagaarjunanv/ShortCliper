package com.digiclips.pro.ai

import com.digiclips.pro.video.WordCue

/** Shared caption visibility rules for preview and rendered output. */
object CaptionCueTiming {
    /** Returns -1 outside spoken word intervals. End times are exclusive. */
    fun activeIndex(cues: List<WordCue>, timeUs: Long, playbackSpeed: Float = 1f): Int {
        if (cues.isEmpty()) return -1
        val speed = playbackSpeed.coerceAtLeast(0.1f)
        return cues.indexOfFirst { cue ->
            timeUs >= (cue.startUs / speed).toLong() &&
                timeUs < (cue.endUs / speed).toLong()
        }
    }

    /**
     * Returns the first word to display in a grouped caption. A pause over the
     * threshold breaks the phrase, even when it occurs inside a three-word group.
     */
    fun visibleStartIndex(
        cues: List<WordCue>,
        activeIndex: Int,
        oneByOne: Boolean,
        maxWords: Int = 3,
        pauseBreakUs: Long = 320_000L
    ): Int {
        if (activeIndex !in cues.indices) return -1
        if (oneByOne) return activeIndex
        var start = (activeIndex / maxWords.coerceAtLeast(1)) * maxWords.coerceAtLeast(1)
        while (start < activeIndex && cues[start + 1].startUs - cues[start].endUs > pauseBreakUs) {
            start++
        }
        return start
    }
}
