package com.digiclips.pro.ai

import com.digiclips.pro.editor.ClipStoryboard
import org.json.JSONArray
import org.json.JSONObject

data class ParsedAiCandidate(
    val candidateId: String,
    val score: Int?,
    val hookStartSec: Double?,
    val hookLine: String,
    val hookContent: String,
    val mainContent: String,
    val payoff: String,
    val summary: String,
    val reason: String
)

/**
 * Resilient parser for on-device LLMs (Qwen 2.5, Qwen 3, Gemma 4 E2B).
 * Handles <think> blocks, markdown fences, single-object replies, and truncated JSON arrays.
 */
object AiResponseParser {
    fun stripWrappers(raw: String): String = raw
        .replace(Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("```json\\s*", RegexOption.IGNORE_CASE), "")
        .replace("```", "")
        .trim()

    fun parseRankingAndStoryboard(rawReply: String): List<ParsedAiCandidate> {
        val cleaned = stripWrappers(rawReply)
        if (cleaned.isBlank()) return emptyList()

        val objects = extractJsonObjects(cleaned)
        return objects.mapNotNull { obj ->
            val id = obj.optString("candidate_id", "").trim()
            if (id.isBlank()) return@mapNotNull null
            val rawScore = if (obj.has("score") && !obj.isNull("score")) obj.optDouble("score", Double.NaN) else Double.NaN
            val hookSec = if (obj.has("hook_start_sec") && !obj.isNull("hook_start_sec")) obj.optDouble("hook_start_sec", Double.NaN) else Double.NaN
            ParsedAiCandidate(
                candidateId = id,
                score = if (rawScore.isFinite()) rawScore.toInt().coerceIn(0, 100) else null,
                hookStartSec = if (hookSec.isFinite() && hookSec >= 0.0) hookSec else null,
                hookLine = obj.optString("hook_line", "").trim(),
                hookContent = obj.optString("hook_content", "").trim(),
                mainContent = obj.optString("main_content", "").trim(),
                payoff = obj.optString("payoff", "").trim(),
                summary = obj.optString("summary", "").trim(),
                reason = obj.optString("reason", "").trim()
            )
        }
    }

    fun parseHookOptions(rawReply: String): Map<String, List<String>> {
        val cleaned = stripWrappers(rawReply)
        if (cleaned.isBlank()) return emptyMap()
        val result = mutableMapOf<String, List<String>>()
        for (obj in extractJsonObjects(cleaned)) {
            val id = obj.optString("candidate_id", "").trim()
            val arr = obj.optJSONArray("options") ?: continue
            if (id.isBlank()) continue
            val opts = (0 until arr.length()).mapNotNull { i ->
                arr.optString(i, "").trim().takeIf { it.isNotBlank() }
            }
            if (opts.isNotEmpty()) result[id] = opts
        }
        return result
    }

    fun buildDeterministicStoryboard(transcript: String, evidence: String = ""): ClipStoryboard {
        val words = transcript.split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) {
            return ClipStoryboard(
                hookLine = "WATCH THIS MOMENT",
                hookContent = "Opening visual motion & scene shift (0-3s).",
                mainContent = evidence.ifBlank { "High-activity visual/audio segment." },
                ctaOrPayoff = "Peak reaction moment."
            )
        }
        val hookWords = words.take(minOf(10, words.size)).joinToString(" ")
        val bodyStart = minOf(10, words.size)
        val bodyEnd = (words.size * 3 / 4).coerceAtLeast(bodyStart)
        val mainWords = if (bodyEnd > bodyStart) words.subList(bodyStart, bodyEnd).joinToString(" ") else words.joinToString(" ")
        val payoffWords = if (words.size > bodyEnd) words.subList(bodyEnd, words.size).joinToString(" ") else ""
        return ClipStoryboard(
            hookLine = HookOptionSelector.fallbackFromTranscript(transcript),
            hookContent = hookWords,
            mainContent = mainWords.ifBlank { hookWords },
            ctaOrPayoff = payoffWords
        )
    }

    private fun extractJsonObjects(text: String): List<JSONObject> {
        val arrStart = text.indexOf('[')
        val arrEnd = text.lastIndexOf(']')
        if (arrStart >= 0 && arrEnd > arrStart) {
            runCatching {
                val arr = JSONArray(text.substring(arrStart, arrEnd + 1))
                return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
            }
        }
        // Fallback: scan balanced {...} blocks (handles single object or truncated array)
        val out = mutableListOf<JSONObject>()
        var depth = 0
        var inString = false
        var escape = false
        var objStart = -1
        for (i in text.indices) {
            val c = text[i]
            if (inString) {
                if (escape) {
                    escape = false
                } else if (c == '\\') {
                    escape = true
                } else if (c == '"') {
                    inString = false
                }
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> {
                    if (depth == 0) objStart = i
                    depth++
                }
                '}' -> {
                    if (depth > 0) {
                        depth--
                        if (depth == 0 && objStart >= 0) {
                            val slice = text.substring(objStart, i + 1)
                            runCatching { JSONObject(slice) }.getOrNull()?.let { out += it }
                            objStart = -1
                        }
                    }
                }
            }
        }
        return out
    }
}
