package com.digiclips.pro.ai

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

class QwenViralBrain(private val context: Context) {
    private val llmDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private var engine: Engine? = null
    private var visionEnabled: Boolean = false

    suspend fun init(modelPath: String, supportsVision: Boolean = false) = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
        visionEnabled = false
        val cachePath = context.cacheDir.absolutePath
        if (supportsVision) {
            val visionRes = runCatching {
                val multimodalEngine = Engine(
                    EngineConfig(
                        modelPath = modelPath,
                        backend = Backend.CPU(threadCount = 4),
                        visionBackend = Backend.CPU(),
                        cacheDir = cachePath
                    )
                )
                multimodalEngine.initialize()
                multimodalEngine
            }
            if (visionRes.isSuccess) {
                engine = visionRes.getOrNull()
                visionEnabled = true
                return@withContext
            }
        }
        val cpuEngine = Engine(
            EngineConfig(
                modelPath = modelPath,
                backend = Backend.CPU(threadCount = 4),
                cacheDir = cachePath
            )
        )
        cpuEngine.initialize()
        engine = cpuEngine
    }

    /** Multi-candidate ranking + storyboard pass compatible with Qwen 2.5, Qwen 3, and Gemma 4 E2B. */
    suspend fun rankCandidateWindows(
        candidateContext: String,
        languageHint: String,
        discoveryEvidence: String,
        candidateKeyframes: Map<String, String> = emptyMap()
    ): String {
        val prompt = """
            /no_think
            You are DigiClips Pro's senior short-form story editor. Prioritize Emotional, Laughing/Comedy, Mass/Hype, and Shock/Reveal scenes with a complete story arc (setup -> peak -> payoff). Rank ONLY the supplied
            candidate IDs. Do not invent timestamps, dialogue, or events. A loud moment is
            not automatically a hook.

            For each candidate, build a short-form storyboard in $languageHint:
            1) hook_line: punchy 2-6 word on-screen title (<=36 chars) grounded in the clip
            2) hook_content: what grabs attention in the first 0-3s (opening line/visual)
            3) main_content: the core story, setup, conflict, or explanation in the body
            4) payoff: the punchline, reveal, twist, or loop ending
            5) score: realistic 0-100 viral score based on curiosity, clarity, pacing, visual framing, and payoff
            6) hook_start_sec: absolute source timestamp inside that candidate range, or null

            Return ONLY a valid JSON array (no markdown fences, no commentary), sorted best first:
            [{"candidate_id":"C1","score":88,"hook_start_sec":42.4,"hook_line":"...",
              "hook_content":"...","main_content":"...","payoff":"...",
              "summary":"...","reason":"..."}]

            SIGNALS:
            ${discoveryEvidence.take(1200)}

            CANDIDATES WITH ABSOLUTE SOURCE TIMESTAMPS:
            ${candidateContext.take(6000)}
        """.trimIndent()
        val imagePaths = if (visionEnabled) {
            candidateKeyframes.values.filter { File(it).exists() }.take(3)
        } else emptyList()
        return generateCompact(prompt = prompt, maxOutputTokens = 640, imagePaths = imagePaths)
    }

    /** Compact single-candidate storyboard fallback when a smaller model truncates or skips the batch array. */
    suspend fun analyzeSingleCandidateStoryboard(
        candidateId: String,
        candidateContext: String,
        languageHint: String,
        imagePath: String? = null
    ): String {
        val prompt = """
            /no_think
            Analyze $candidateId for a viral short clip in $languageHint.
            Return ONLY one JSON object (no markdown):
            {"candidate_id":"$candidateId","score":84,"hook_start_sec":null,
             "hook_line":"2-5 word punchy hook",
             "hook_content":"0-3s opening hook line/moment",
             "main_content":"core story/body",
             "payoff":"ending twist or punchline",
             "summary":"1-sentence summary",
             "reason":"why viewers will watch till the end"}

            TRANSCRIPT:
            ${candidateContext.take(2400)}
        """.trimIndent()
        val images = if (visionEnabled && !imagePath.isNullOrBlank() && File(imagePath).exists()) {
            listOf(imagePath)
        } else emptyList()
        return generateCompact(prompt = prompt, maxOutputTokens = 320, imagePaths = images)
    }

    /** A separate hook-writing pass, restricted to the final selected clips. */
    suspend fun generateHookOptions(candidateContext: String, languageHint: String): String =
        generateCompact(
            prompt = """
                /no_think
                You write high-retention short-video opening hooks in $languageHint.
                For each supplied candidate, generate 5 distinct hook options.
                Rules: 2-6 words (<=36 chars) per option; preferably ALL CAPS; create
                curiosity from the real topic/twist; match the transcript language;
                never use generic clickbait like "WAIT FOR THE END" or "YOU WON'T BELIEVE".
                Return JSON only:
                [{"candidate_id":"C1","options":["...","...","...","...","..."]}]
                FINAL CLIP TRANSCRIPTS:
                ${candidateContext.take(4500)}
            """.trimIndent(),
            maxOutputTokens = 360
        )

    private suspend fun generateCompact(
        prompt: String,
        maxOutputTokens: Int,
        imagePaths: List<String> = emptyList()
    ): String = withContext(llmDispatcher) {
        val activeEngine = engine ?: error("No active on-device language model loaded")
        val config = ConversationConfig(
            maxOutputToken = maxOutputTokens,
            thinkingConfig = ThinkingConfig(enableThinking = false, thinkingTokenBudget = 0)
        )
        val output = StringBuilder()
        activeEngine.createConversation(config).use { conv ->
            val multimodalAttempt = if (imagePaths.isNotEmpty()) {
                runCatching {
                    val parts = buildList {
                        imagePaths.forEach { add(Content.ImageFile(it)) }
                        add(Content.Text(prompt))
                    }
                    conv.sendMessageAsync(Contents.of(*parts.toTypedArray())).collect { chunk ->
                        output.append(chunk.toString())
                    }
                }
            } else null

            if (multimodalAttempt == null || multimodalAttempt.isFailure) {
                output.clear()
                conv.sendMessageAsync(prompt).collect { chunk -> output.append(chunk.toString()) }
            }
        }
        output.toString().replace(Regex("<think>[\\s\\S]*?</think>"), "").trim()
    }

    suspend fun closeSafely() = withContext(llmDispatcher) {
        runCatching { engine?.close() }
        engine = null
        visionEnabled = false
    }
}
