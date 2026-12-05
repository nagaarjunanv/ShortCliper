package com.digiclips.pro.models

import android.app.ActivityManager
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

enum class ModelTier { LOW_RAM, BALANCED, HIGH_ACCURACY }

data class LocalAiModel(
    val id: String,
    val name: String,
    val subtitle: String,
    val sizeLabel: String,
    val minRamGb: Int,
    val tier: ModelTier,
    val fileName: String,
    val downloadUrl: String,
    val isRecommended: Boolean = false
)

object ModelCatalog {
    val models = listOf(
        LocalAiModel(
            id = "smollm_135m",
            name = "SmolLM 135M Lite",
            subtitle = "Ultra-light Apache 2.0 model for 2GB-4GB RAM phones. Fast hooks & captions.",
            sizeLabel = "~159 MB",
            minRamGb = 2,
            tier = ModelTier.LOW_RAM,
            fileName = "smollm-135m-instruct.task",
            downloadUrl = "https://huggingface.co/litert-community/SmolLM-135M-Instruct/resolve/main/smollm-135m-instruct.task"
        ),
        LocalAiModel(
            id = "qwen25_05b",
            name = "Qwen 2.5 0.5B Fast",
            subtitle = "Balanced 4K-context model for 4GB-6GB RAM phones. Good speed & multilingual hooks.",
            sizeLabel = "~520 MB",
            minRamGb = 4,
            tier = ModelTier.BALANCED,
            fileName = "qwen2.5-0.5b-instruct.task",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct/resolve/main/qwen2.5-0.5b-instruct.task"
        ),
        LocalAiModel(
            id = "qwen25_15b",
            name = "Qwen 2.5 1.5B Pro (AI Viral Brain)",
            subtitle = "4K-context model. Best accuracy & speed for viral moments, Tanglish/Hinglish & English.",
            sizeLabel = "~1.49 GB",
            minRamGb = 6,
            tier = ModelTier.HIGH_ACCURACY,
            fileName = "qwen2.5-1.5b-instruct.task",
            downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/qwen2.5-1.5b-instruct.task",
            isRecommended = true
        ),
        LocalAiModel(
            id = "deepseek_r1_qwen_15b",
            name = "DeepSeek-R1-Distill-Qwen 1.5B",
            subtitle = "Reasoning model for deeper viral highlight discovery & punchline detection.",
            sizeLabel = "~1.55 GB",
            minRamGb = 6,
            tier = ModelTier.HIGH_ACCURACY,
            fileName = "deepseek-r1-distill-qwen-1.5b.task",
            downloadUrl = "https://huggingface.co/litert-community/DeepSeek-R1-Distill-Qwen-1.5B/resolve/main/deepseek-r1-distill-qwen-1.5b.task"
        )
    )
}

class ModelStorageManager(private val context: Context) {
    private val prefs = context.getSharedPreferences("digiclips_models", Context.MODE_PRIVATE)
    private val modelsDir = File(context.filesDir, "local_models").apply { mkdirs() }

    fun getDeviceRamGb(): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.totalMem / (1024L * 1024L * 1024L)).toInt().coerceAtLeast(2)
    }

    fun getModelFile(model: LocalAiModel): File = File(modelsDir, model.fileName)
    fun isDownloaded(model: LocalAiModel): Boolean = getModelFile(model).let { it.exists() && it.length() > 10_000_000L }
    fun getActiveModelId(): String? = prefs.getString("active_model_id", null)
    fun setActiveModel(modelId: String) = prefs.edit().putString("active_model_id", modelId).apply()

    fun deleteModel(model: LocalAiModel): Boolean {
        if (getActiveModelId() == model.id) {
            prefs.edit().remove("active_model_id").apply()
        }
        return getModelFile(model).delete()
    }

    fun downloadModel(model: LocalAiModel): Flow<Int> = flow {
        val target = getModelFile(model)
        val tmp = File(modelsDir, "${model.fileName}.part")
        val conn = (URL(model.downloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 30_000
            instanceFollowRedirects = true
        }
        val total = conn.contentLengthLong
        conn.inputStream.use { input ->
            tmp.outputStream().use { output ->
                val buf = ByteArray(64 * 1024)
                var downloaded = 0L
                var lastPct = -1
                while (true) {
                    val read = input.read(buf)
                    if (read == -1) break
                    output.write(buf, 0, read)
                    downloaded += read
                    if (total > 0) {
                        val pct = ((downloaded * 100) / total).toInt()
                        if (pct != lastPct) {
                            lastPct = pct
                            emit(pct)
                        }
                    }
                }
            }
        }
        tmp.renameTo(target)
        setActiveModel(model.id)
        emit(100)
    }.flowOn(Dispatchers.IO)
}
