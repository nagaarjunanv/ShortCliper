package com.digiclips.pro

import com.digiclips.pro.ai.ViralScorer
import org.junit.Assert.assertEquals
import org.junit.Test

class LongVideoChunkMemoryTest {
    @Test
    fun selectsDistinctWindowsAcrossTwoHourVideoUsingCompactBins() {
        // 2 hours = 7200s -> 1440 bins of 5s each (~5.7 KB total!)
        val twoHourBins = FloatArray(1440) { idx ->
            when (idx) {
                in 100..106 -> 0.25f
                in 600..606 -> 0.30f
                in 1200..1206 -> 0.28f
                else -> 0.02f
            }
        }
        val windows = ViralScorer.findAudioEnergyWindowsFromBins(
            binRmsValues = twoHourBins,
            binDurationSec = 5,
            durationMs = 7_200_000L,
            clipDurationSec = 30,
            numClips = 3
        )
        assertEquals(3, windows.size)
    }
}
