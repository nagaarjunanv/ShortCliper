package com.digiclips.pro

import com.digiclips.pro.ai.AsrModelSelector
import com.digiclips.pro.ai.WhisperProfile
import org.junit.Assert.assertEquals
import org.junit.Test

class AsrModelSelectorTest {
    @Test fun longVideosPreferTinyForMobileSpeedAndFallBackSafely() {
        assertEquals(WhisperProfile.TINY, AsrModelSelector.choose(true, true, true, 240_000L))
        assertEquals(WhisperProfile.BASE, AsrModelSelector.choose(false, true, true, 240_000L))
        assertEquals(WhisperProfile.SMALL, AsrModelSelector.choose(false, false, true, 240_000L))
    }

    @Test fun shortVideosPreferSmallForAccuracy() {
        assertEquals(WhisperProfile.SMALL, AsrModelSelector.choose(true, true, true, 60_000L))
        assertEquals(WhisperProfile.BASE, AsrModelSelector.choose(false, true, false, 60_000L))
        assertEquals(WhisperProfile.TINY, AsrModelSelector.choose(true, false, false, 60_000L))
    }
}
