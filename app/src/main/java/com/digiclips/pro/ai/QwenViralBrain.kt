package com.digiclips.pro.ai

import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class QwenViralBrain {
    private var engine: Engine? = null

    suspend fun init(modelPath: String) = withContext(Dispatchers.IO) {
        engine?.close()
        val newEngine = Engine(EngineConfig(modelPath = modelPath))
        newEngine.initialize()
        engine = newEngine
    }

    suspend fun selectViralSegments(
        timestampedTranscript: String,
        numClips: Int,
        targetClipSec: Int,
        languageHint: String = "Tanglish/English"
    ): String = withContext(Dispatchers.IO) {
        val activeEngine = engine ?: error("No active Qwen 3 model loaded")
        val prompt = """
            You are a viral short-form video editor.
            Read this timestamped $languageHint transcript and pick the $numClips most engaging, funny, or high-retention moments (each around ${targetClipSec}s long).
            Return ONLY a valid JSON array of objects, with no extra text:
            [{"start_sec": 12, "end_sec": 42, "hook_headline": "SHORT 4-WORD EMOJI HOOK", "viral_score": 88, "summary": "1-sentence summary", "why_viral": "Why viewers watch to the end"}]

            Transcript:
            $timestampedTranscript
        """.trimIndent()
        val sb = StringBuilder()
        activeEngine.createConversation().use { conv ->
            conv.sendMessageAsync(prompt).collect { chunk ->
                sb.append(chunk.toString())
            }
        }
        sb.toString().replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
    }

    fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
