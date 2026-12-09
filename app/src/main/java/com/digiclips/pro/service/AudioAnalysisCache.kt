package com.digiclips.pro.service

import com.digiclips.pro.audio.AudioEnergySummary
import com.digiclips.pro.audio.VadSpeechInterval
import com.digiclips.pro.video.WordCue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Durable cache for expensive full-source audio decode, VAD and word timing. */
data class CachedAudioAnalysis(
    val energy: AudioEnergySummary,
    val cues: List<WordCue>,
    val vadIntervals: List<VadSpeechInterval>,
    val exactTimestamps: Boolean,
    val whisperDecodeCount: Int,
    val vadProcessingMs: Long,
    val whisperDecodeMs: Long
)

class AudioAnalysisCache(private val directory: File) {
    init { directory.mkdirs() }

    fun load(key: String): CachedAudioAnalysis? {
        val file = fileFor(key)
        if (!file.isFile || file.length() < 16L) return null
        return runCatching {
            val root = JSONObject(file.readText())
            require(root.optString("key") == key)
            val binsJson = root.optJSONArray("rms") ?: JSONArray()
            val bins = FloatArray(binsJson.length()) { i -> binsJson.optDouble(i, 0.0).toFloat().coerceIn(0f, 1f) }
            val cuesJson = root.optJSONArray("cues") ?: JSONArray()
            val cues = (0 until cuesJson.length()).mapNotNull { i ->
                val item = cuesJson.optJSONObject(i) ?: return@mapNotNull null
                val word = item.optString("w", "")
                val start = item.optLong("s", -1L)
                val end = item.optLong("e", -1L)
                if (word.isBlank() || start < 0L || end <= start) null
                else WordCue(word, start, end, item.optBoolean("estimated", false))
            }
            val vadJson = root.optJSONArray("vad") ?: JSONArray()
            val vad = (0 until vadJson.length()).mapNotNull { i ->
                val item = vadJson.optJSONObject(i) ?: return@mapNotNull null
                val start = item.optLong("s", -1L)
                val end = item.optLong("e", -1L)
                if (start < 0L || end <= start) null else VadSpeechInterval(start, end)
            }
            CachedAudioAnalysis(
                energy = AudioEnergySummary(root.optInt("binSec", 1).coerceAtLeast(1), bins, root.optInt("decodedSec", 0).coerceAtLeast(0)),
                cues = cues,
                vadIntervals = vad,
                exactTimestamps = root.optBoolean("exact", false),
                whisperDecodeCount = root.optInt("whisperCount", 0).coerceAtLeast(0),
                vadProcessingMs = root.optLong("vadMs", 0L).coerceAtLeast(0L),
                whisperDecodeMs = root.optLong("whisperMs", 0L).coerceAtLeast(0L)
            ).takeIf { it.energy.totalDecodedSec > 0 }
        }.getOrNull()
    }

    fun save(key: String, value: CachedAudioAnalysis) {
        val root = JSONObject().apply {
            put("key", key)
            put("binSec", value.energy.binDurationSec)
            put("decodedSec", value.energy.totalDecodedSec)
            put("rms", JSONArray().apply { value.energy.binRmsValues.forEach { put(it.toDouble()) } })
            put("cues", JSONArray().apply {
                value.cues.forEach { cue -> put(JSONObject().apply {
                    put("w", cue.word); put("s", cue.startUs); put("e", cue.endUs); put("estimated", cue.isEstimatedTiming)
                }) }
            })
            put("vad", JSONArray().apply {
                value.vadIntervals.forEach { interval -> put(JSONObject().apply {
                    put("s", interval.startMs); put("e", interval.endMs)
                }) }
            })
            put("exact", value.exactTimestamps)
            put("whisperCount", value.whisperDecodeCount)
            put("vadMs", value.vadProcessingMs)
            put("whisperMs", value.whisperDecodeMs)
        }
        val target = fileFor(key)
        val temp = File(directory, target.name + ".part")
        runCatching {
            FileOutputStream(temp).use { stream ->
                stream.write(root.toString().toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            try {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure { temp.delete() }
    }

    fun prune(maxEntries: Int = 12) {
        directory.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(maxEntries.coerceAtLeast(1))
            ?.forEach { it.delete() }
    }

    private fun fileFor(key: String): File = File(directory, "$key.json")

    companion object {
        fun fingerprint(
            sourceUri: String,
            sourceFile: File?,
            durationMs: Long,
            language: String,
            modelProfile: String,
            sourceRevision: String = ""
        ): String {
            val fileIdentity = if (sourceFile?.isFile == true) "${sourceFile.length()}:${sourceFile.lastModified()}"
                else sourceRevision.ifBlank { "uri" }
            val raw = listOf(sourceUri, fileIdentity, durationMs.toString(), language, modelProfile, "audio-cache-v3").joinToString("|")
            return MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }
    }
}
