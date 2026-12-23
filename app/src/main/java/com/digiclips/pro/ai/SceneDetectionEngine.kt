package com.digiclips.pro.ai

enum class SceneDetectionEngine(val label: String) {
    PYSCENEDETECT("PySceneDetect"),
    TRANSNETV2("TransNetV2")
}

data class SceneDetectionResult(
    val engineUsed: SceneDetectionEngine,
    val boundariesMs: List<Long>,
    val message: String = "",
    val motionSignals: List<HighlightSignal> = emptyList()
)
