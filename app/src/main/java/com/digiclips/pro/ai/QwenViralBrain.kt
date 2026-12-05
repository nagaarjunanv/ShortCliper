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

    suspend fun scoreCandidateTranscript(
        transcriptWindow: String,
        languageHint: String = "Tanglish/English"
    ): String = withContext(Dispatchers.IO) {
        val activeEngine = engine ?: error("No active Qwen 3 model loaded")
        val prompt = """
            You are a viral short-form video editor.
            Analyze this $languageHint transcript window and return ONLY valid JSON:
            {"hook_headline": "SHORT 4-WORD EMOJI HOOK", "virality_score": 1-100, "trim_start_offset_sec": 0, "trim_end_offset_sec": 30}
            
            Transcript:
            $transcriptWindow
        """.trimIndent()
        val sb = StringBuilder()
        activeEngine.createConversation().use { conv ->
            conv.sendMessageAsync(prompt).collect { chunk ->
                sb.append(chunk.toString())
            }
        }
        sb.toString()
    }

    fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
