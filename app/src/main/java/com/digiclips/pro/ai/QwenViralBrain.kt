package com.digiclips.pro.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

class QwenViralBrain(private val context: Context) {
    private val llmDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var engine: Engine? = null

    suspend fun init(modelPath: String) = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
        val cachePath = context.cacheDir.absolutePath
        val cpuEngine = Engine(EngineConfig(modelPath = modelPath, backend = Backend.CPU(threadCount = 4), cacheDir = cachePath))
        cpuEngine.initialize()
        engine = cpuEngine
    }


    /** One compact ranking pass over only the best cheap-signal candidates. */
    suspend fun rankCandidateWindows(
        candidateContext: String,
        languageHint: String,
        discoveryEvidence: String
    ): String = generateCompact(
        prompt = """
            /no_think
            You are DigiClips Pro's senior short-form story editor. Rank ONLY the supplied
            candidate IDs. Do not invent timestamps, dialogue, facial expressions, audience
            behaviour or events. A loud moment is not automatically a hook.

            For each candidate judge: immediate curiosity, understandable setup, strongest
            complete line/reveal, payoff, pacing, and whether the moment works without the
            rest of the source. Prefer specific funny/surprising/emotional turns over generic
            phrases. Respect $languageHint. Use replay/audio/VAD/chapter data only as evidence.

            Return at most 3 records, one per candidate, sorted best first. Do not change any
            candidate's source range. hook_start_sec MUST be an absolute source timestamp inside
            that candidate range, or null. Keep hook_line short and grounded in the transcript.
            Return JSON only:
            [{"candidate_id":"C1","score":91,"hook_start_sec":42.4,
              "hook_line":"...","summary":"...","reason":"..."}]

            SIGNALS:
            ${discoveryEvidence.take(1000)}

            CANDIDATES WITH ABSOLUTE SOURCE TIMESTAMPS:
            ${candidateContext.take(7000)}
        """.trimIndent(),
        maxOutputTokens = 220
    )

    /** A separate hook-writing pass, restricted to the final selected clips. */
    suspend fun generateHookOptions(candidateContext: String, languageHint: String): String =
        generateCompact(
            prompt = """
                /no_think
                You write high-retention short-video opening text in $languageHint.
                For each supplied candidate, generate exactly 5 distinct hook options.
                Rules: maximum 6 words and 24 characters per option; preferably ALL CAPS;
                create curiosity without lying; use at least one real word/phrase from that
                candidate's transcript; match the transcript language; no generic clickbait,
                no invented claims, no spoilers that remove the reason to watch.
                Return JSON only:
                [{"candidate_id":"C1","options":["...","...","...","...","..."]}]
                FINAL CLIP TRANSCRIPTS:
                ${candidateContext.take(5000)}
            """.trimIndent(),
            maxOutputTokens = 260
        )

    private suspend fun generateCompact(prompt: String, maxOutputTokens: Int): String =
        withContext(llmDispatcher) {
            val activeEngine = engine ?: error("No active on-device language model loaded")
            val config = ConversationConfig(
                maxOutputToken = maxOutputTokens,
                thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
            )
            val output = StringBuilder()
            activeEngine.createConversation(config).use { conv ->
                conv.sendMessageAsync(prompt).collect { chunk -> output.append(chunk.toString()) }
            }
            output.toString().replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
        }

    suspend fun closeSafely() = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
    }
}
