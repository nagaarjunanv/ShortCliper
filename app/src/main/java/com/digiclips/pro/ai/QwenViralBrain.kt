package com.digiclips.pro.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class QwenViralBrain(private val context: Context) {
    private val llmDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var engine: Engine? = null

    suspend fun init(modelPath: String) = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
        val cachePath = context.cacheDir.absolutePath
        val cpuEngine = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU(), cacheDir = cachePath))
        cpuEngine.initialize()
        engine = cpuEngine
    }

    suspend fun selectViralSegments(
        timestampedTranscript: String,
        numClips: Int,
        targetClipSec: Int,
        languageHint: String = "Tanglish/English"
    ): String = withContext(llmDispatcher) {
        val activeEngine = engine ?: error("No active Qwen 3 model loaded")
        val prompt = """
            /no_think
            Pick $numClips DISTINCT non-overlapping moments (~${targetClipSec}s each) from this $languageHint transcript.
            Output ONLY a JSON array:
            [{"start_sec": 0, "end_sec": $targetClipSec, "hook_headline": "SHORT EMOJI HOOK", "viral_score": 88, "summary": "1-line summary", "why_viral": "Why it hooks viewers"}]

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

    suspend fun closeSafely() = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
    }
}
