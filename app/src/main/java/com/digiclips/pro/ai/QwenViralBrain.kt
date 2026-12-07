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
        languageHint: String = "Tanglish/English",
        discoveryEvidence: String = "",
        externalCaptionContext: String = ""
    ): String = withContext(llmDispatcher) {
        val activeEngine = engine ?: error("No active on-device language model loaded")
        val prompt = """
            /no_think
            ROLE: DigiClips Pro viral highlight discovery and story-ranking editor.
            Analyse this timestamped $languageHint transcript and return up to $numClips genuinely strong,
            distinct clips. Your task is to find a scroll-stopping hook AND preserve enough setup and payoff
            for the clip to make sense. A signal peak is evidence for a candidate, never proof of quality.

            DECISION ORDER:
            1. STORY/PAYOFF (highest priority): identify the setup, conflict/question, reveal/punchline,
               and whether the viewer can understand the moment without the full source.
            2. HOOK: find the strongest complete spoken line or reveal that creates immediate curiosity.
               It may occur later in the source. Store its timestamp separately in the reasoning, but begin
               the selected clip early enough to preserve any essential setup.
            3. DIALOGUE: prefer a surprising reply, witty comeback, complete joke, useful reveal, strong
               opinion, question-answer payoff, or meaningful emotional change. Do not reward keywords alone.
            4. CONTEXT: use supplied replay, audio, speech-activity and chapter signals only as supporting
               evidence. Loudness, dense speech, and replay peaks do not automatically mean a good clip.
            5. VISUALS: no visual model evidence is supplied unless explicitly included below. Never invent
               facial expressions, gestures, reactions, scene events, or visual details from transcript text.
            6. END: finish after the complete thought, punchline, answer, reveal, or reaction. Avoid trailing
               silence. Never cut mid-word or before the payoff.

            DURATION POLICY:
            Aim for ${targetClipSec}s. Prefer a coherent complete moment within approximately 20–60 seconds
            when source length permits. Do not pad with unrelated footage. If the requested duration cannot
            be achieved without damaging the story, return the best honest duration and explain why.

            TIMESTAMP RULES:
            - All timestamps are absolute seconds from the original source, not chunk-relative.
            - Do not reset timestamps to zero.
            - Respect sentence and natural pause boundaries visible in the transcript.
            - Prefer complete phrases and punchlines over arbitrary cuts.
            - Return separate candidates for unrelated moments; never join them into a confusing jump-cut.
            - Do not invent timestamps, dialogue, replay values, or evidence.

            RANKING (0–100):
            story/payoff 25, hook strength 20, dialogue impact 15, context/coherence 15,
            signal support 10, pacing 10, originality/specificity 5.
            Penalize missing setup, confusing references, repeated information, weak/incomplete punchlines,
            and hooks whose promised payoff is absent. If evidence is unavailable, do not pretend it exists.

            OUTPUT: Return ONLY valid JSON array, no markdown:
            [{"start_sec":12.0,"end_sec":27.0,"hook_headline":"SHORT TRUE HOOK",
              "hook_start_sec":18.2,"viral_score":91,"summary":"One-line story summary",
              "why_viral":"Specific hook, setup and payoff reason",
              "confidence":0.82,"weaknesses":[]}]
            Scores must reflect evidence, not a desire to fill the requested count. Return [] if no strong
            moment exists. JSON must contain numeric timestamps and score, and must be parseable.

            DISCOVERY SIGNALS (supporting evidence only):
            ${discoveryEvidence.take(2200).ifBlank { "No external discovery signals supplied." }}

            YOUTUBE CAPTION CONTEXT (use only to clarify words/timing; prefer current timestamped transcript):
            ${externalCaptionContext.take(2200).ifBlank { "No external caption track available." }}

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
