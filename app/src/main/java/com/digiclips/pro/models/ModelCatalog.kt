package com.digiclips.pro.models

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.net.HttpURLConnection
import java.net.URL

enum class ModelTier { SPEECH, LOW_RAM, BALANCED, HIGH_ACCURACY }

data class ModelFileSpec(
    val fileName: String,
    val downloadUrl: String
)

data class LocalAiModel(
    val id: String,
    val name: String,
    val subtitle: String,
    val sizeLabel: String,
    val minRamGb: Int,
    val tier: ModelTier,
    val files: List<ModelFileSpec>,
    val isRecommended: Boolean = false,
    val isMultimodal: Boolean = false,
    val isAuxiliary: Boolean = false,
    val expectedBytes: Long? = null,
    val sha256: String? = null
)

object ModelCatalog {
    val models = listOf(
        LocalAiModel(
            id = "silero_vad",
            name = "Silero VAD (Speech Detector)",
            subtitle = "Skips silence before Whisper runs. Required for fast offline captions.",
            sizeLabel = "~2 MB",
            minRamGb = 2,
            tier = ModelTier.SPEECH,
            files = listOf(
                ModelFileSpec(
                    "silero_vad.onnx",
                    "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"
                )
            ),
            isRecommended = true
        ),
        LocalAiModel(
            id = "whisper_tiny_int8",
            name = "Whisper Tiny INT8 (Offline Captions)",
            subtitle = "Multilingual speech-to-text (English, Tamil, Hindi) via Sherpa-ONNX.",
            sizeLabel = "~99 MB",
            minRamGb = 2,
            tier = ModelTier.SPEECH,
            files = listOf(
                ModelFileSpec(
                    "tiny-encoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-encoder.int8.onnx"
                ),
                ModelFileSpec(
                    "tiny-decoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-decoder.int8.onnx"
                ),
                ModelFileSpec(
                    "tiny-tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-tiny/resolve/main/tiny-tokens.txt"
                )
            ),
            isRecommended = true
        ),
        LocalAiModel(
            id = "whisper_base_int8",
            name = "Whisper Base INT8 (Higher Accuracy)",
            subtitle = "Much better accuracy for Indian accents, English, Tamil & Hindi than Tiny.",
            sizeLabel = "~161 MB",
            minRamGb = 3,
            tier = ModelTier.SPEECH,
            files = listOf(
                ModelFileSpec(
                    "base-encoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-encoder.int8.onnx"
                ),
                ModelFileSpec(
                    "base-decoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-decoder.int8.onnx"
                ),
                ModelFileSpec(
                    "base-tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-base/resolve/main/base-tokens.txt"
                )
            )
        ),
        LocalAiModel(
            id = "whisper_small_int8",
            name = "Whisper Small INT8 (Best Tamil & English)",
            subtitle = "Highest offline accuracy for Tamil, Tanglish, Hinglish & English (MIT License).",
            sizeLabel = "~375 MB",
            minRamGb = 4,
            tier = ModelTier.SPEECH,
            files = listOf(
                ModelFileSpec(
                    "small-encoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-encoder.int8.onnx"
                ),
                ModelFileSpec(
                    "small-decoder.int8.onnx",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-decoder.int8.onnx"
                ),
                ModelFileSpec(
                    "small-tokens.txt",
                    "https://huggingface.co/csukuangfj/sherpa-onnx-whisper-small/resolve/main/small-tokens.txt"
                )
            )
        ),
        LocalAiModel(
            id = "qwen3_06b",
            name = "Qwen 3 0.6B (Fast Lite)",
            subtitle = "Compact local text model for 4 GB RAM phones.",
            sizeLabel = "~328 MB",
            minRamGb = 4,
            tier = ModelTier.LOW_RAM,
            files = listOf(
                ModelFileSpec(
                    "Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm",
                    "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B_dynamic_wi4b32_afp32.litertlm"
                )
            )
        ),
        LocalAiModel(
            id = "qwen25_15b",
            name = "Qwen 2.5 1.5B Instruct (Fast Viral Brain)",
            subtitle = "Clean JSON reasoning with zero thinking-token overhead. Best speed/accuracy balance.",
            sizeLabel = "~1.6 GB",
            minRamGb = 6,
            tier = ModelTier.BALANCED,
            files = listOf(
                ModelFileSpec(
                    "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
                    "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm"
                )
            ),
            isRecommended = true
        ),
        LocalAiModel(
            id = "yamnet_audio_events",
            name = "YAMNet Audio Events",
            subtitle = "Google's 521-class mobile audio model for laughter, applause, cheering and vocal reactions. TensorFlow Lite; isolated from Sherpa-ONNX.",
            sizeLabel = "~4.1 MB",
            minRamGb = 3,
            tier = ModelTier.BALANCED,
            files = listOf(ModelFileSpec(
                "yamnet.tflite",
                "https://storage.googleapis.com/mediapipe-models/audio_classifier/yamnet/float32/latest/yamnet.tflite"
            )),
            isAuxiliary = true,
            expectedBytes = 4_126_810L,
            sha256 = "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"
        ),
        LocalAiModel(
            id = "transnetv2_scene",
            name = "TransNetV2 Scene Detection",
            subtitle = "Temporal scene-boundary model. Optional high-detail visual scan; slower than Fast scene scan.",
            sizeLabel = "~31 MB",
            minRamGb = 4,
            tier = ModelTier.HIGH_ACCURACY,
            files = listOf(ModelFileSpec(
                "transnetv2.onnx",
                "https://github.com/compilons/videosteno-models/releases/download/transnetv2-v1/transnetv2.onnx"
            )),
            isAuxiliary = true,
            expectedBytes = 31_254_511L,
            sha256 = "43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436"
        ),
        LocalAiModel(
            id = "gemma4_e2b",
            name = "Gemma 4 E2B (Multimodal Vision + Text)",
            subtitle = "Best editing & hook reasoning. Inspects sampled video frames alongside transcripts.",
            sizeLabel = "~2.58 GB",
            minRamGb = 8,
            tier = ModelTier.HIGH_ACCURACY,
            files = listOf(
                ModelFileSpec(
                    "gemma-4-E2B-it.litertlm",
                    "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
                )
            ),
            isMultimodal = true
        )
    )
}

class ModelStorageManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("digiclips_models", Context.MODE_PRIVATE)
    val modelsDir = File(context.filesDir, "local_models").apply { mkdirs() }

    fun getDeviceRamGb(): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.totalMem / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(2)
    }

    fun isDownloaded(model: LocalAiModel): Boolean = model.files.all { spec ->
        val f = File(modelsDir, spec.fileName)
        f.isFile && f.length() > 100_000L && (model.expectedBytes == null || f.length() == model.expectedBytes)
    }

    fun getActiveModelId(): String? = prefs.getString("active_model_id", null)
    fun setActiveModel(modelId: String) = prefs.edit().putString("active_model_id", modelId).apply()

    fun deleteModel(model: LocalAiModel): Boolean {
        if (getActiveModelId() == model.id) {
            prefs.edit().remove("active_model_id").apply()
        }
        return model.files.all { spec ->
            val f = File(modelsDir, spec.fileName)
            !f.exists() || f.delete()
        }
    }

    private fun openFollowingRedirects(urlStr: String): HttpURLConnection {
        var current = urlStr
        repeat(10) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 25_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "DigiClipsPro/3.0 (Android)")
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location") ?: error("Redirect without Location header (HTTP $code)")
                conn.disconnect()
                current = URL(URL(current), loc).toString()
            } else if (code in 200..299) {
                return conn
            } else {
                conn.disconnect()
                error("HTTP $code downloading $current")
            }
        }
        error("Too many redirects for $urlStr")
    }

    private fun sha256(file: File): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun downloadModel(model: LocalAiModel): Flow<Int> = flow {
        val totalFiles = model.files.size.coerceAtLeast(1)
        model.files.forEachIndexed { idx, spec ->
            val target = File(modelsDir, spec.fileName)
            val tmp = File(modelsDir, "${spec.fileName}.part")
            val conn = openFollowingRedirects(spec.downloadUrl)
            var committed = false
            try {
                val fileBytes = conn.contentLengthLong
                if (fileBytes > 0L && modelsDir.usableSpace < fileBytes + 64L * 1024L * 1024L) {
                    error("Not enough free storage to download ${spec.fileName} safely.")
                }
                tmp.delete()
                var downloaded = 0L
                conn.inputStream.use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var lastPct = -1
                        while (true) {
                            val read = input.read(buf)
                            if (read == -1) break
                            output.write(buf, 0, read)
                            downloaded += read
                            if (fileBytes > 0) {
                                val filePct = (downloaded * 100.0) / fileBytes
                                val overall = (((idx * 100.0) + filePct) / totalFiles).toInt().coerceIn(0, 99)
                                if (overall != lastPct) {
                                    lastPct = overall
                                    emit(overall)
                                }
                            }
                        }
                    }
                }
                if (downloaded <= 100_000L) error("Downloaded model file is unexpectedly small: ${spec.fileName}")
                if (model.expectedBytes != null && downloaded != model.expectedBytes) error("Unexpected model size for ${spec.fileName}: $downloaded bytes")
                if (fileBytes > 0L && downloaded != fileBytes) error("Incomplete model download for ${spec.fileName}: $downloaded / $fileBytes bytes")
                if (model.sha256 != null && sha256(tmp) != model.sha256) error("SHA-256 verification failed for ${spec.fileName}. Please retry.")
                runCatching { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
                    .getOrElse {
                        Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                    }
                committed = true
            } finally {
                conn.disconnect()
                if (!committed) tmp.delete()
            }
        }
        if (model.tier != ModelTier.SPEECH && !model.isAuxiliary) {
            setActiveModel(model.id)
        }
        emit(100)
    }.flowOn(Dispatchers.IO)
}
