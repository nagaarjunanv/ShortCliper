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
            // Base is the long-source balance; Tiny is the fast fallback. Small is
            // used only when it is the only installed recognizer for long sources.
            when {
                hasBase -> WhisperProfile.BASE
                hasTiny -> WhisperProfile.TINY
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
