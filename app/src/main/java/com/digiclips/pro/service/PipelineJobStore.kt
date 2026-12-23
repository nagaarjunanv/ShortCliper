package com.digiclips.pro.service

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

enum class JobStatus { QUEUED, RUNNING, COMPLETED, CANCELLED, FAILED }

data class PersistedPipelineJob(
    val jobId: String,
    val sourceUriString: String,
    val youtubeUrl: String,
    val sourceLabel: String,
    val durationMs: Long,
    val numClips: Int,
    val clipDurationSec: Int,
    val isVertical916: Boolean,
    val resolutionName: String,
    val sceneDetectionEngineName: String = "PYSCENEDETECT",
    val captionsEnabled: Boolean,
    val captionLanguageName: String,
    val activeWordColorHex: Long,
    val hookEnabled: Boolean,
    val customHookText: String,
    val sourceModeName: String = "LOCAL",
    val status: JobStatus = JobStatus.QUEUED,
    val lastStage: Int = 0
)

class PipelineJobStore(private val jobFile: File) {
    fun save(job: PersistedPipelineJob) {
        jobFile.parentFile?.mkdirs()
        val obj = JSONObject().apply {
            put("schemaVersion", 3)
            put("updatedAtMs", System.currentTimeMillis())
            put("jobId", job.jobId)
            put("sourceUriString", job.sourceUriString)
            put("youtubeUrl", job.youtubeUrl)
            put("sourceLabel", job.sourceLabel)
            put("durationMs", job.durationMs)
            put("numClips", job.numClips)
            put("clipDurationSec", job.clipDurationSec)
            put("isVertical916", job.isVertical916)
            put("resolutionName", job.resolutionName)
            put("sceneDetectionEngineName", job.sceneDetectionEngineName)
            put("captionsEnabled", job.captionsEnabled)
            put("captionLanguageName", job.captionLanguageName)
            put("activeWordColorHex", job.activeWordColorHex)
            put("hookEnabled", job.hookEnabled)
            put("customHookText", job.customHookText)
            put("sourceModeName", job.sourceModeName)
            put("status", job.status.name)
            put("lastStage", job.lastStage)
        }
        val temp = File(jobFile.parentFile, jobFile.name + ".part")
        try {
            temp.outputStream().use { stream ->
                stream.write(obj.toString().toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            try {
                Files.move(temp.toPath(), jobFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), jobFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }

    fun load(): PersistedPipelineJob? {
        if (!jobFile.exists()) return null
        return runCatching {
            val o = JSONObject(jobFile.readText())
            PersistedPipelineJob(
                jobId = o.getString("jobId"),
                sourceUriString = o.optString("sourceUriString", ""),
                youtubeUrl = o.optString("youtubeUrl", ""),
                sourceLabel = o.optString("sourceLabel", "Video"),
                durationMs = o.optLong("durationMs", 30_000L),
                numClips = o.optInt("numClips", 2),
                clipDurationSec = o.optInt("clipDurationSec", 30),
                isVertical916 = o.optBoolean("isVertical916", true),
                resolutionName = o.optString("resolutionName", "FHD_1080"),
                sceneDetectionEngineName = o.optString("sceneDetectionEngineName", "PYSCENEDETECT"),
                captionsEnabled = o.optBoolean("captionsEnabled", true),
                captionLanguageName = o.optString("captionLanguageName", "TANGLISH"),
                activeWordColorHex = o.optLong("activeWordColorHex", 0xFFFACC15L),
                hookEnabled = o.optBoolean("hookEnabled", true),
                customHookText = o.optString("customHookText", ""),
                sourceModeName = o.optString("sourceModeName", if (o.optString("youtubeUrl", "").isNotBlank()) "YOUTUBE_VOD" else "LOCAL"),
                status = runCatching { JobStatus.valueOf(o.optString("status", "QUEUED")) }.getOrDefault(JobStatus.QUEUED),
                lastStage = o.optInt("lastStage", 0)
            )
        }.getOrNull()
    }

    fun updateStatus(status: JobStatus, stage: Int) {
        val current = load() ?: return
        save(current.copy(status = status, lastStage = stage))
    }

    fun hasInterruptedJob(): Boolean {
        val j = load() ?: return false
        return j.status == JobStatus.RUNNING || j.status == JobStatus.QUEUED
    }

    fun clear() {
        if (jobFile.exists()) jobFile.delete()
    }
}
