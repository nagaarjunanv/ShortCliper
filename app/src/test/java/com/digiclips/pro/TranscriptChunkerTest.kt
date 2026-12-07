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
}
