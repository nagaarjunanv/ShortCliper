package com.digiclips.pro.ai

/** Selects an installed Whisper profile using a transparent speed/accuracy policy. */
enum class WhisperProfile { TINY, BASE, SMALL }

object AsrModelSelector {
    fun choose(
        hasTiny: Boolean,
        hasBase: Boolean,
        hasSmall: Boolean,
        durationMs: Long
    ): WhisperProfile? {
        val longSource = durationMs >= 180_000L
        return if (longSource) {
            // Long local sources are CPU-bound on phones. Prefer Tiny when installed;
            // Base/Small remain fallbacks when Tiny is unavailable. Short clips retain the
            // accuracy-first Small -> Base -> Tiny preference below.
            when {
                hasTiny -> WhisperProfile.TINY
                hasBase -> WhisperProfile.BASE
                hasSmall -> WhisperProfile.SMALL
                else -> null
            }
        } else {
            when {
                hasSmall -> WhisperProfile.SMALL
                hasBase -> WhisperProfile.BASE
                hasTiny -> WhisperProfile.TINY
                else -> null
            }
        }
    }
}
