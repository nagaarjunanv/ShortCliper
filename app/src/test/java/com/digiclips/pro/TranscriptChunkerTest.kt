package com.digiclips.pro

import com.digiclips.pro.ai.TranscriptChunker
import com.digiclips.pro.video.WordCue
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptChunkerTest {
    @Test
    fun coversEntireLongTranscriptWithoutTruncation() {
        val cues = (0 until 600).map { i ->
            WordCue("word$i", i * 1_000_000L, (i + 1) * 1_000_000L)
        }
        val chunks = TranscriptChunker.buildChunks(cues, maxCharsPerChunk = 800, overlapBuckets = 1)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.last().endSec >= 590L)
    }
    @Test
    fun includesAbsolutePerWordTimestampsForHookBoundarySelection() {
        val cues = listOf(
            WordCue("wait", 250_000L, 500_000L),
            WordCue("what", 1_125_000L, 1_400_000L)
        )
        val chunk = TranscriptChunker.buildChunks(cues).single()
        assertTrue(chunk.formattedText.contains("[0.25s] wait"))
        assertTrue(chunk.formattedText.contains("[1.13s] what"))
    }

}
