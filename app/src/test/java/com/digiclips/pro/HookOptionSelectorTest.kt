package com.digiclips.pro

import com.digiclips.pro.ai.HookOptionSelector
import com.digiclips.pro.editor.HookVariety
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

    @Test fun detectsBestHookVarietyFromVideoSignals() {
        assertEquals(HookVariety.COMEDY_REACTION, HookOptionSelector.detectBestVariety("haha bro comedy roast", "Face/expression"))
        assertEquals(HookVariety.MASS_HYPE, HookOptionSelector.detectBestVariety("vera level mass goosebumps", "Audio burst"))
        assertEquals(HookVariety.EMOTIONAL_STORY, HookOptionSelector.detectBestVariety("emotional amma love story", ""))
        assertEquals(HookVariety.QUESTION_HOOK, HookOptionSelector.detectBestVariety("would you do this?", ""))
        assertEquals(HookVariety.BOLD_CLAIM, HookOptionSelector.detectBestVariety("the secret truth nobody tells", ""))
    }
}
