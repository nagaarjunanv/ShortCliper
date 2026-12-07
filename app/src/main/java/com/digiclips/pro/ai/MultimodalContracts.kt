package com.digiclips.pro.ai

/**
 * Stable adapter contracts for optional multimodal models. These are interfaces only:
 * no Phi-3.5-Vision, MobileSAM or emotion2vec inference is claimed until a compatible
 * Android runtime/model package is installed and device-tested.
 */
enum class AiCapabilityState { NOT_INSTALLED, READY, DISABLED_FOR_DEVICE, FAILED_VALIDATION }

data class VisualFrameObservation(
    val timestampMs: Long,
    val description: String,
    val subjectBox: NormalizedBox? = null,
    val expressionOrActionTags: List<String> = emptyList(),
    val confidence: Float
)

data class NormalizedBox(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    fun isValid(): Boolean = left in 0f..1f && top in 0f..1f &&
        right in 0f..1f && bottom in 0f..1f && right > left && bottom > top
}

data class SubjectMaskFrame(
    val timestampMs: Long,
    /** Mask dimensions and encoded bytes are owned by the concrete segmentation adapter. */
    val width: Int,
    val height: Int,
    val maskBytes: ByteArray,
    val confidence: Float
)

data class VocalToneObservation(
    val startMs: Long,
    val endMs: Long,
    /** Model label such as excited, neutral, sad, angry; never a diagnosis or fact. */
    val label: String,
    val confidence: Float
)

interface VisualReasoningProvider {
    val capabilityState: AiCapabilityState
    suspend fun analyseFrames(sampledFramePaths: List<Pair<Long, String>>): List<VisualFrameObservation>
}

interface SubjectSegmentationProvider {
    val capabilityState: AiCapabilityState
    suspend fun segmentSubject(framePath: String, promptBox: NormalizedBox? = null): SubjectMaskFrame?
}

interface VocalToneProvider {
    val capabilityState: AiCapabilityState
    suspend fun analyseSpeech(audioPath: String, speechWindows: List<Pair<Long, Long>>): List<VocalToneObservation>
}

object ModelConfidencePolicy {
    const val MIN_VISUAL_CONFIDENCE = 0.65f
    const val MIN_MASK_CONFIDENCE = 0.80f
    const val MIN_VOCAL_TONE_CONFIDENCE = 0.70f

    fun canUseMask(mask: SubjectMaskFrame?): Boolean =
        mask != null && mask.width > 0 && mask.height > 0 && mask.maskBytes.isNotEmpty() &&
            mask.confidence >= MIN_MASK_CONFIDENCE

    fun canStyleCaption(observation: VocalToneObservation): Boolean =
        observation.endMs > observation.startMs &&
            observation.confidence >= MIN_VOCAL_TONE_CONFIDENCE && observation.label.isNotBlank()
}
