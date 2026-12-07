package com.digiclips.pro.ai

import com.digiclips.pro.video.WordCue
import java.util.Locale

data class TranscriptChunk(
    val chunkIndex: Int,
    val startSec: Long,
    val endSec: Long,
    val formattedText: String
)

object TranscriptChunker {
    /**
     * Converts the FULL video transcript into overlapping timestamped chunks
     * so Qwen 3 inspects the entire video without truncating after 10 buckets.
     */
    fun buildChunks(
        cues: List<WordCue>,
        maxCharsPerChunk: Int = 1400,
        overlapBuckets: Int = 1
    ): List<TranscriptChunk> {
        if (cues.isEmpty()) return emptyList()
        val buckets = cues.groupBy { (it.startUs / 15_000_000L) * 15L }
            .entries
            .sortedBy { it.key }
            .map { (sec, words) ->
                val timestampedWords = words.joinToString(" ") { cue ->
                    val seconds = cue.startUs / 1_000_000.0
                    "[${String.format(Locale.US, "%.2f", seconds)}s] ${cue.word}"
                }
                Triple(sec, sec + 15L, "[${sec}s-${sec + 15}s] $timestampedWords")
            }

        val chunks = mutableListOf<TranscriptChunk>()
        var idx = 0
        while (idx < buckets.size) {
            val sb = StringBuilder()
            val startSec = buckets[idx].first
            var endSec = buckets[idx].second
            var cursor = idx
            while (cursor < buckets.size) {
                val line = buckets[cursor].third
                if (sb.isNotEmpty() && sb.length + line.length + 1 > maxCharsPerChunk) break
                if (sb.isNotEmpty()) sb.append("\n")
                sb.append(line)
                endSec = buckets[cursor].second
                cursor++
            }
            chunks += TranscriptChunk(chunks.size, startSec, endSec, sb.toString())
            if (cursor >= buckets.size) break
            idx = (cursor - overlapBuckets).coerceAtLeast(idx + 1)
        }
        return chunks
    }
}
