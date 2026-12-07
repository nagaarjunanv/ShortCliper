package com.digiclips.pro

import com.digiclips.pro.ai.HookOptionSelector
import org.junit.Assert.*
import org.junit.Test

class HookOptionSelectorTest {
    @Test fun rejectsGenericHooksAndSelectsGroundedShortOption() {
        val selected = HookOptionSelector.select(
            listOf("WAIT FOR IT", "DEI WHAT A TWIST", "UNBELIEVABLE SECRET"),
            "Dei what a twist this is!"
        )
        assertEquals("DEI WHAT A TWIST", selected)
    }

    @Test fun fallbackUsesACompletePunctuatedPhraseAndFitsBand() {
        val fallback = HookOptionSelector.fallbackFromTranscript("intha matter romba periya twist ah irukku!")
        assertTrue(fallback.isNotBlank())
        assertTrue(fallback.length <= 24)
    }
}
