package com.digiclips.pro

import com.digiclips.pro.ai.HighlightSignal
import com.digiclips.pro.audio.AudioEnergySummary
import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.service.AudioAnalysisCache
import com.digiclips.pro.service.CachedAudioAnalysis
import com.digiclips.pro.video.WordCue
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

class AudioAnalysisCacheTest {
    @Test fun legacyCacheWithoutYamnetFieldRemainsReadable() {
        val dir = createTempDirectory(prefix = "audio-cache-legacy-test").toFile()
        try {
            val cacheDir = File(dir, "cache").apply { mkdirs() }
            val key = "legacy-key"
            File(cacheDir, "$key.json").writeText(
                """{"key":"legacy-key","binSec":1,"decodedSec":2,"rms":[0.2,0.4],"cues":[],"vad":[],"exact":false,"whisperCount":0,"vadMs":0,"whisperMs":0}"""
            )
            val loaded = AudioAnalysisCache(cacheDir).load(key)
            assertNotNull(loaded)
            assertTrue(loaded!!.yamnetSignals.isEmpty())
            assertEquals(2, loaded.energy.totalDecodedSec)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun audioAnalysisRoundTripsAndFingerprintChangesWithSourceVersion() {
        val dir = createTempDirectory(prefix = "audio-cache-test").toFile()
        val source = File(dir, "source.mp4").apply { writeBytes(ByteArray(128)) }
        try {
            val key = AudioAnalysisCache.fingerprint("file://${source.absolutePath}", source, 60_000L, "ta", "model-a")
            val cache = AudioAnalysisCache(File(dir, "cache"))
            val expected = CachedAudioAnalysis(
                AudioEnergySummary(1, floatArrayOf(0.1f, 0.8f, 0.2f), 3),
                listOf(WordCue("வணக்கம்", 100_000L, 450_000L, false)),
                listOf(VadSpeechInterval(80L, 500L)), true, 2, 11L, 22L,
                listOf(HighlightSignal(1_000L, 2_000L, "laughter", 0.9f, 0.8f))
            )
            cache.save(key, expected)
            val actual = cache.load(key)
            assertNotNull(actual)
            assertEquals(3, actual!!.energy.totalDecodedSec)
            assertArrayEquals(expected.energy.binRmsValues, actual.energy.binRmsValues, 0.0001f)
            assertEquals("வணக்கம்", actual.cues.single().word)
            assertEquals(100_000L, actual.cues.single().startUs)
            assertEquals(80L, actual.vadIntervals.single().startMs)
            assertTrue(actual.exactTimestamps)
            assertEquals(1, actual.yamnetSignals.size)
            assertEquals("laughter", actual.yamnetSignals.single().kind)
            assertEquals(1_000L, actual.yamnetSignals.single().startMs)

            source.appendBytes(byteArrayOf(1, 2, 3))
            val changedKey = AudioAnalysisCache.fingerprint("file://${source.absolutePath}", source, 60_000L, "ta", "model-a")
            assertNotEquals(key, changedKey)
            assertNull(cache.load(changedKey))
            val contentKey = AudioAnalysisCache.fingerprint("content://provider/doc/1", null, 60_000L, "ta", "model-a", "128:1000")
            val revisedContentKey = AudioAnalysisCache.fingerprint("content://provider/doc/1", null, 60_000L, "ta", "model-a", "128:2000")
            assertNotEquals(contentKey, revisedContentKey)
        } finally {
            dir.deleteRecursively()
        }
    }
}
