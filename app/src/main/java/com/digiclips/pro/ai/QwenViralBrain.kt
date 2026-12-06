package com.digiclips.pro.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

class QwenViralBrain(private val context: Context) {
    private var engine: Engine? = null

    suspend fun init(modelPath: String) = withContext(Dispatchers.IO) {
        engine?.close()
        val cachePath = context.cacheDir.absolutePath
        // Use CPU backend by default to avoid native OpenCL driver SIGABRT crashes on mobile GPUs
        val cpuEngine = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU(), cacheDir = cachePath))
        cpuEngine.initialize()
        engine = cpuEngine
    }

    suspend fun selectViralSegments(
        timestampedTranscript: String,
        numClips: Int,
        targetClipSec: Int,
        languageHint: String = "Tanglish/English"
    ): String = withTimeout(25_000L) {
        withContext(Dispatchers.IO) {
            val activeEngine = engine ?: error("No active Qwen 3 model loaded")
            val prompt = """
                /no_think
                Pick $numClips DISTINCT non-overlapping moments (each ~${targetClipSec}s) from this $languageHint transcript.
                Return ONLY a JSON array:
                [{"start_sec": 0, "end_sec": $targetClipSec, "hook_headline": "SHORT EMOJI HOOK", "viral_score": 88, "summary": "1-sentence summary", "why_viral": "Why it hooks viewers"}]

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
    }

    fun close() {
        runCatching { engine?.close() }
        engine = null
    }
}
