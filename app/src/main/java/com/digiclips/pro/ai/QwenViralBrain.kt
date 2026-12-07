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
            You are a senior short-form video story editor. Analyze this timestamped $languageHint transcript
            and select up to $numClips distinct, non-overlapping highlight clips.

            EDITING PRIORITIES (strict):
            1. HOOK-FIRST: find the strongest attention-grabbing spoken line, surprising reveal, joke,
               conflict, question, or emotional reaction. Start the clip on the beginning of that complete
               hook phrase, not on unrelated intro, filler, or silence.
            2. MEANINGFUL CONTEXT: include only the minimum preceding setup needed to understand the hook.
               Do not cut away the setup if the payoff depends on it.
            3. MEANINGFUL END: end after the complete thought, punchline, answer, reveal, or reaction has
               landed. Never end mid-word, mid-sentence, or before the payoff. Avoid trailing silence.
            4. STORY COHERENCE beats a fixed duration. Aim near ${targetClipSec}s, but choose a shorter or
               longer complete moment when that is what the story needs (roughly 5-30 seconds).
            5. Select genuine peaks, not merely loud words. Prefer surprise, humor, strong opinion,
               emotional change, useful reveal, conflict, or a clear question-and-answer payoff.
            6. Do not invent dialogue or events. Do not make arbitrary cuts to hit a duration target.
            7. Use the timestamps printed in the transcript as ABSOLUTE seconds from the original video.
               Do not reset timestamps to the beginning of this chunk.
            8. Prefer one coherent continuous interval per candidate. If two moments are unrelated,
               return them as separate candidates rather than joining them with a confusing jump.

            Return ONLY valid JSON, no markdown and no commentary:
            [{"start_sec": 12, "end_sec": 27, "hook_headline": "SHORT TRUE HOOK", "viral_score": 91,
              "summary": "One-line description", "why_viral": "Specific hook and payoff reason"}]

            If no genuinely compelling moment exists, return []. Scores must reflect the actual transcript,
            not a desire to fill the requested count.

            TIMESTAMPED TRANSCRIPT:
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
