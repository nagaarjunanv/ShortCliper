package com.digiclips.pro.ai

import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.video.WordCue

/** Timestamped subtitle segment returned by yt-dlp's YouTube caption track. */
data class TimedCaptionEvent(val startMs: Long, val endMs: Long, val text: String)

data class CaptionCueResult(val cues: List<WordCue>, val speechIntervals: List<VadSpeechInterval>)

object YouTubeCaptionCueAdapter {
    /**
     * Converts subtitle segments into estimated word cues. These are segment-derived
     * timings, not claimed word-level timestamps. Whisper/Sherpa token timings take
     * precedence whenever available.
     */
    fun toWordCues(events: List<TimedCaptionEvent>): CaptionCueResult {
        val cues = mutableListOf<WordCue>()
        val intervals = mutableListOf<VadSpeechInterval>()
        events.sortedBy { it.startMs }.forEach { event ->
            val text = event.text.replace(Regex("\\s+"), " ").trim()
            if (text.isBlank() || event.startMs < 0L) return@forEach
            val words = text.split(' ').filter { it.isNotBlank() }
            if (words.isEmpty()) return@forEach
            val start = event.startMs
            val end = event.endMs.takeIf { it > start } ?: (start + (words.size * 300L).coerceAtLeast(900L))
            val durationUs = (end - start).coerceAtLeast(words.size * 80L) * 1000L
            val totalWeight = words.sumOf { it.length.coerceAtLeast(1) }.toDouble()
            var cursorUs = start * 1000L
            words.forEachIndexed { index, word ->
                val remainingUs = start * 1000L + durationUs - cursorUs
                val share = if (index == words.lastIndex) remainingUs else
                    (durationUs * (word.length.coerceAtLeast(1) / totalWeight)).toLong()
                val wordStart = cursorUs
                val wordEnd = (wordStart + share).coerceAtMost(start * 1000L + durationUs)
                    .coerceAtLeast(wordStart + 60_000L)
                cues += WordCue(word, wordStart, wordEnd, isEstimatedTiming = true)
                cursorUs = wordEnd
            }
            intervals += VadSpeechInterval(start, end)
        }
        return CaptionCueResult(cues, intervals)
    }
}
