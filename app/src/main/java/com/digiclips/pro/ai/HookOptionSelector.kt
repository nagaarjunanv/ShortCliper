package com.digiclips.pro.ai

import com.digiclips.pro.editor.HookVariety
/** Rejects generic/clickbait hooks and selects a punchy option grounded in the clip text. */
object HookOptionSelector {
    private val genericBlocked = listOf(
        "wait for the end",
        "watch till the end",
        "you won't believe",
        "must watch",
        "shocking video",
        "wait for it",
        "don't miss this"
    )

    fun select(options: List<String>, transcript: String, maxChars: Int = 36): String? {
        val sourceWords = tokens(transcript).toSet()
        val cleaned = options.asSequence()
            .map { it.replace(Regex("\\s+"), " ").trim().trim('"', '\'') }
            .filter { it.isNotBlank() && it.length <= maxChars }
            .filter { it.split(Regex("\\s+")).size in 2..6 }
            .filter { cand -> genericBlocked.none { cand.lowercase().contains(it) } }
            .toList()
        if (cleaned.isEmpty()) return null

        val grounded = cleaned
            .map { it to tokens(it).count { token -> token in sourceWords } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { kotlin.math.abs(it.first.length - 22) })
            .firstOrNull()?.first
        if (grounded != null) return grounded

        // For Tanglish/Tamil/Hinglish where Whisper spelling may differ slightly from LLM Romanization,
        // keep a concise non-generic LLM hook rather than falling back to a trailing sentence fragment.
        return cleaned.minByOrNull { kotlin.math.abs(it.length - 22) }
    }

    fun fallbackFromTranscript(transcript: String, maxWords: Int = 5, maxChars: Int = 24): String {
        val words = transcript.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return ""
        val firstHalfEnd = (words.size / 2).coerceAtLeast(minOf(words.lastIndex, maxWords - 1))
        val openingPunct = (0..firstHalfEnd).firstOrNull {
            val w = words[it]
            w.endsWith("!") || w.endsWith("?")
        }
        val start = if (openingPunct != null) (openingPunct - maxWords + 1).coerceAtLeast(0) else 0
        var end = if (openingPunct != null) openingPunct else minOf(words.lastIndex, maxWords - 1)
        var candidate = words.subList(start, end + 1).joinToString(" ")
        while (candidate.length > maxChars && end > start) {
            end--
            candidate = words.subList(start, end + 1).joinToString(" ")
        }
        return candidate.take(maxChars).trim()
    }

    private fun tokens(value: String): List<String> = value.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        .split(Regex("\\s+"))
        .filter { it.length > 1 }

    fun detectBestVariety(transcript: String, evidence: String = "", aiSummary: String = ""): HookVariety {
        val text = "${transcript.lowercase()} ${evidence.lowercase()} ${aiSummary.lowercase()}"
        return when {
            listOf("haha", "lol", "laugh", "comedy", "funny", "joke", "roast", "smile").any { text.contains(it) } ->
                HookVariety.COMEDY_REACTION
            listOf("mass", "goosebumps", "vera", "semma", "thala", "hype", "audio burst", "action", "bgm").any { text.contains(it) } ->
                HookVariety.MASS_HYPE
            listOf("emotional", "cry", "tears", "love", "amma", "appa", "heart", "touching", "story").any { text.contains(it) } ->
                HookVariety.EMOTIONAL_STORY
            text.contains("?") || listOf("would you", "which", "debate", "agree", "enna").any { text.contains(it) } ->
                HookVariety.QUESTION_HOOK
            listOf("secret", "truth", "fact", "never", "always", "hack", "mistake", "rule").any { text.contains(it) } ->
                HookVariety.BOLD_CLAIM
            else -> HookVariety.CURIOSITY_GAP
        }
    }

}
