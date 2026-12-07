package com.digiclips.pro.ai

/** Rejects generic/unsupported hooks and selects a short option grounded in the clip text. */
object HookOptionSelector {
    fun select(options: List<String>, transcript: String, maxChars: Int = 24): String? {
        val sourceWords = tokens(transcript).toSet()
        return options.asSequence()
            .map { it.replace(Regex("\\s+"), " ").trim().trim('"', '\'') }
            .filter { it.isNotBlank() && it.length <= maxChars }
            .filter { it.split(Regex("\\s+")).size <= 6 }
            .map { it to tokens(it).count { token -> token in sourceWords } }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { kotlin.math.abs(it.first.length - 18) })
            .firstOrNull()?.first
    }

    fun fallbackFromTranscript(transcript: String, maxWords: Int = 5, maxChars: Int = 24): String {
        val words = transcript.split(Regex("\\s+")).filter { it.isNotBlank() }
        val punctuationIndex = words.indexOfLast { it.endsWith("!") || it.endsWith("?") || it.endsWith("…") }
        val end = if (punctuationIndex >= 0) punctuationIndex else words.lastIndex
        if (end < 0) return ""
        var start = (end - maxWords + 1).coerceAtLeast(0)
        var candidate = words.subList(start, end + 1).joinToString(" ")
        while (candidate.length > maxChars && start < end) {
            start++
            candidate = words.subList(start, end + 1).joinToString(" ")
        }
        return candidate.take(maxChars).trim()
    }

    private fun tokens(value: String): List<String> = value.lowercase()
        .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
        .split(Regex("\\s+"))
        .filter { it.length > 1 }
}
