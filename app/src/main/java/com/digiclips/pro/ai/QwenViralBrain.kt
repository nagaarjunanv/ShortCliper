package com.digiclips.pro.ai

import android.content.Context
import com.google.mediapipe.tasks.genai.llminference.LlmInference

class QwenViralBrain(private val context: Context) {
    private var llm: LlmInference? = null

    fun init(modelPath: String) {
        llm?.close()
        val options = LlmInference.LlmInferenceOptions.builder()
            .setModelPath(modelPath)
            .setMaxTokens(512)
            .build()
        llm = LlmInference.createFromOptions(context, options)
    }

    fun scoreCandidateTranscript(transcriptWindow: String, languageHint: String = "Tanglish/English"): String {
        val engine = llm ?: error("No active local AI model loaded")
        val prompt = """
            You are a viral short-form video editor.
            Analyze this $languageHint transcript window and return ONLY valid JSON:
            {"hook_headline": "SHORT 4-WORD EMOJI HOOK", "virality_score": 1-100, "trim_start_offset_sec": 0, "trim_end_offset_sec": 30}
            
            Transcript:
            $transcriptWindow
        """.trimIndent()
        return engine.generateResponse(prompt)
    }

    fun close() {
        llm?.close()
        llm = null
    }
}
