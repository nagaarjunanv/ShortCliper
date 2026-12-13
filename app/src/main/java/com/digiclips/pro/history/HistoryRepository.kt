package com.digiclips.pro.history

import android.content.Context
import com.digiclips.pro.editor.*
import com.digiclips.pro.ui.RenderedClipItem
import com.digiclips.pro.video.WordCue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class StageStatusLog(
    val stageName: String,
    val passed: Boolean,
    val detail: String
)

data class PipelineRunRecord(
    val id: String,
    val timestampLabel: String,
    val sourceLabel: String,
    val stages: List<StageStatusLog>,
    val clips: List<RenderedClipItem>,
    val cues: List<WordCue> = emptyList()
)

class HistoryRepository(private val context: Context) {
    private val historyFile = File(context.filesDir, "clip_history_v1.json")
    private val backupFile = File(context.filesDir, "clip_history_v1.json.bak")

    fun loadAll(): List<PipelineRunRecord> {
        if (!historyFile.exists() && !backupFile.exists()) return emptyList()
        val primary = readRecords(historyFile)
        if (primary != null) return primary
        // A torn write or interrupted app shutdown must not make history appear empty.
        val backup = readRecords(backupFile) ?: return emptyList()
        runCatching {
            val restoreTemp = File(historyFile.parentFile, historyFile.name + ".restore")
            Files.copy(backupFile.toPath(), restoreTemp.toPath(), StandardCopyOption.REPLACE_EXISTING)
            moveReplace(restoreTemp, historyFile)
        }
        return backup
    }

    private fun readRecords(file: File): List<PipelineRunRecord>? {
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                val stagesArr = obj.getJSONArray("stages")
                val stages = (0 until stagesArr.length()).map { sIdx ->
                    val so = stagesArr.getJSONObject(sIdx)
                    StageStatusLog(so.getString("stageName"), so.getBoolean("passed"), so.getString("detail"))
                }
                val clipsArr = obj.getJSONArray("clips")
                val clips = (0 until clipsArr.length()).map { cIdx ->
                    val co = clipsArr.getJSONObject(cIdx)
                    val st = ClipEditorState(
                        sourceUriString = co.getString("sourceUriString"),
                        clipTitle = co.optString("clipTitle", "Clip #${cIdx + 1}"),
                        totalDurationMs = co.optLong("totalDurationMs", 30_000L),
                        windowMinMs = co.optLong("windowMinMs", co.optLong("startMs", 0L)),
                        windowMaxMs = co.optLong("windowMaxMs", co.optLong("endMs", 30_000L)),
                        startMs = co.optLong("startMs", 0L),
                        endMs = co.optLong("endMs", 30_000L),
                        hookMarkerMs = if (co.has("hookMarkerMs") && !co.isNull("hookMarkerMs")) co.optLong("hookMarkerMs") else null,
                        motionKeyframes = co.optJSONArray("motionKeyframes")?.let { frames ->
                            (0 until frames.length()).mapNotNull { k ->
                                val item = frames.optJSONObject(k) ?: return@mapNotNull null
                                val type = runCatching { MotionKeyframeType.valueOf(item.optString("type", "PUNCH_IN")) }.getOrDefault(MotionKeyframeType.PUNCH_IN)
                                MotionKeyframe(item.optLong("timeMs"), item.optLong("durationMs", 650L), type, item.optDouble("strength", 0.10).toFloat())
                            }
                        } ?: emptyList(),
                        hookText = co.optString("hookText", "WAIT FOR IT!"),
                        isVertical916 = co.optBoolean("isVertical916", true),
                        layoutMode = runCatching { CanvasLayoutMode.valueOf(co.optString("layoutMode", "BLUR_BG")) }.getOrDefault(CanvasLayoutMode.BLUR_BG),
                        blurRadius = co.optDouble("blurRadius", 16.0).toFloat().coerceIn(0f, 25f),
                        fillBgColorHex = co.optLong("fillBgColorHex", 0xFF000000L),
                        facecamCorner = runCatching { FacecamCorner.valueOf(co.optString("facecamCorner", "TOP_LEFT")) }.getOrDefault(FacecamCorner.TOP_LEFT),
                        gamingTopSplitRatio = co.optDouble("gamingTopSplitRatio", 0.44).toFloat().coerceIn(0.25f, 0.60f),
                        gamingHumanOnTop = co.optBoolean("gamingHumanOnTop", true),
                        gamingHumanRect = co.optJSONObject("gamingHumanRect")?.let { r ->
                            NormalizedCropRect(
                                r.optDouble("left", 0.02).toFloat().coerceIn(0f, 0.92f),
                                r.optDouble("top", 0.06).toFloat().coerceIn(0f, 0.92f),
                                r.optDouble("right", 0.36).toFloat().coerceIn(0.08f, 1f),
                                r.optDouble("bottom", 0.48).toFloat().coerceIn(0.08f, 1f)
                            )
                        } ?: NormalizedCropRect(0.02f, 0.06f, 0.36f, 0.48f),
                        gamingGameRect = co.optJSONObject("gamingGameRect")?.let { r ->
                            NormalizedCropRect(
                                r.optDouble("left", 0.18).toFloat().coerceIn(0f, 0.92f),
                                r.optDouble("top", 0.02).toFloat().coerceIn(0f, 0.92f),
                                r.optDouble("right", 0.88).toFloat().coerceIn(0.08f, 1f),
                                r.optDouble("bottom", 0.98).toFloat().coerceIn(0.08f, 1f)
                            )
                        } ?: NormalizedCropRect(0.18f, 0.02f, 0.88f, 0.98f),
                        faceTrackCenterX = co.optDouble("faceTrackCenterX", 0.5).toFloat().coerceIn(0.15f, 0.85f),
                        pipCorner = runCatching { FacecamCorner.valueOf(co.optString("pipCorner", "TOP_RIGHT")) }.getOrDefault(FacecamCorner.TOP_RIGHT),
                        pipScale = co.optDouble("pipScale", 0.34).toFloat().coerceIn(0.22f, 0.46f),
                        resolution = runCatching { ExportResolution.valueOf(co.optString("resolution", "HD_720")) }.getOrDefault(ExportResolution.HD_720),
                        hookBannerEnabled = co.optBoolean("hookBannerEnabled", true),
                        hookVariety = runCatching { HookVariety.valueOf(co.optString("hookVariety", "CURIOSITY_GAP")) }.getOrDefault(HookVariety.CURIOSITY_GAP),
                        hookFont = runCatching { CaptionFont.valueOf(co.optString("hookFont", "INTER_BLACK")) }.getOrDefault(CaptionFont.INTER_BLACK),
                        hookBgColorHex = co.optLong("hookBgColorHex", 0xFF141414L),
                        showHookBackground = co.optBoolean("showHookBackground", false),
                        hookTextColorHex = co.optLong("hookTextColorHex", 0xFFFACC15L),
                        hookPosX = co.optDouble("hookPosX", 0.5).toFloat().coerceIn(0.15f, 0.85f),
                        hookPosY = co.optDouble("hookPosY", 0.14).toFloat().coerceIn(0.08f, 0.85f),
                        hookScale = co.optDouble("hookScale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                        captionsEnabled = co.optBoolean("captionsEnabled", true),
                        forceUppercase = co.optBoolean("forceUppercase", true),
                        captionLanguage = runCatching { CaptionLanguage.valueOf(co.optString("captionLanguage", "TANGLISH")) }.getOrDefault(CaptionLanguage.TANGLISH),
                        captionFont = runCatching { CaptionFont.valueOf(co.optString("captionFont", "INTER_BLACK")) }.getOrDefault(CaptionFont.INTER_BLACK),
                        captionAnimation = runCatching { CaptionAnimation.valueOf(co.optString("captionAnimation", "POP_BOUNCE")) }.getOrDefault(CaptionAnimation.POP_BOUNCE),
                        activeWordColorHex = co.optLong("activeWordColorHex", 0xFFFACC15L),
                        inactiveWordColorHex = co.optLong("inactiveWordColorHex", 0xFFFFFFFFL),
                        showCaptionBackground = co.optBoolean("showCaptionBackground", false),
                        captionBgColorHex = co.optLong("captionBgColorHex", 0x99000000L),
                        captionPosY = co.optDouble("captionPosY", 0.76).toFloat().coerceIn(0.05f, 0.95f),
                        captionScale = co.optDouble("captionScale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                        badgeEnabled = co.optBoolean("badgeEnabled", false),
                        badgeText = co.optString("badgeText", "VIRAL MOMENT"),
                        badgeColorHex = co.optLong("badgeColorHex", 0xFFEF4444L),
                        badgePosX = co.optDouble("badgePosX", 0.78).toFloat().coerceIn(0.05f, 0.95f),
                        badgePosY = co.optDouble("badgePosY", 0.24).toFloat().coerceIn(0.05f, 0.95f),
                        badgeScale = co.optDouble("badgeScale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
                        filterPreset = runCatching { VideoFilterPreset.valueOf(co.optString("filterPreset", "NORMAL")) }.getOrDefault(VideoFilterPreset.NORMAL),
                        playbackSpeed = co.optDouble("playbackSpeed", 1.0).toFloat().coerceIn(0.25f, 3.0f),
                        brandLogoUriString = co.optString("brandLogoUriString", ""),
                        brandLogoShape = runCatching { BrandLogoShape.valueOf(co.optString("brandLogoShape", "SQUARE")) }.getOrDefault(BrandLogoShape.SQUARE),
                        brandLogoCorner = runCatching { FacecamCorner.valueOf(co.optString("brandLogoCorner", "TOP_LEFT")) }.getOrDefault(FacecamCorner.TOP_LEFT),
                        brandLogoScale = co.optDouble("brandLogoScale", 1.0).toFloat().coerceIn(0.4f, 2.0f),
                        brandLogoOpacity = co.optDouble("brandLogoOpacity", 0.92).toFloat().coerceIn(0.1f, 1.0f),
                        brandText = co.optString("brandText", ""),
                        brandTextColorHex = co.optLong("brandTextColorHex", 0xFFFFFFFFL),
                        brandTextPosY = co.optDouble("brandTextPosY", 0.90).toFloat().coerceIn(0.08f, 0.94f),
                        watermarkText = co.optString("watermarkText", ""),
                        watermarkMode = runCatching { WatermarkMode.valueOf(co.optString("watermarkMode", "NONE")) }.getOrDefault(WatermarkMode.NONE),
                        watermarkOpacity = co.optDouble("watermarkOpacity", 0.22).toFloat().coerceIn(0.05f, 0.7f)
                    )
                    RenderedClipItem(
                        candidate = GeneratedClipCandidate(
                            index = cIdx + 1,
                            editorState = st,
                            viralScore = co.optInt("viralScore", 80),
                            summary = co.optString("summary", ""),
                            whyViral = co.optString("whyViral", ""),
                            hashtags = co.optString("hashtags", "#Shorts #Viral"),
                            storyboard = ClipStoryboard(
                                hookLine = co.optString("hookText", ""),
                                hookContent = co.optString("sbHookContent", ""),
                                mainContent = co.optString("sbMainContent", ""),
                                ctaOrPayoff = co.optString("sbPayoff", "")
                            )
                        ),
                        renderedFilePath = co.optString("renderedFilePath", "").ifBlank { null }
                    )
                }
                val cuesArr = obj.optJSONArray("cues")
                val cues = if (cuesArr != null) {
                    (0 until cuesArr.length()).map { wIdx ->
                        val wo = cuesArr.getJSONObject(wIdx)
                        WordCue(wo.getString("w"), wo.getLong("s"), wo.getLong("e"))
                    }
                } else emptyList()

                PipelineRunRecord(
                    id = obj.getString("id"),
                    timestampLabel = obj.getString("timestampLabel"),
                    sourceLabel = obj.getString("sourceLabel"),
                    stages = stages,
                    clips = clips,
                    cues = cues
                )
            }
        }.getOrNull()
    }

    fun saveRun(sourceLabel: String, stages: List<StageStatusLog>, clips: List<RenderedClipItem>, cues: List<WordCue>) {
        val current = loadAll().toMutableList()
        val label = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date())
        current.add(0, PipelineRunRecord(System.currentTimeMillis().toString(), label, sourceLabel, stages, clips, cues))
        persist(current.take(25))
    }

    fun deleteRuns(ids: Set<String>) {
        val remaining = loadAll().filterNot { it.id in ids }
        persist(remaining)
    }

    fun deleteAll() {
        persist(emptyList())
    }

    private fun persist(records: List<PipelineRunRecord>) {
        val rootArr = JSONArray()
        records.forEach { rec ->
            val obj = JSONObject().apply {
                put("id", rec.id)
                put("timestampLabel", rec.timestampLabel)
                put("sourceLabel", rec.sourceLabel)
                put("stages", JSONArray().apply {
                    rec.stages.forEach { st ->
                        put(JSONObject().apply {
                            put("stageName", st.stageName)
                            put("passed", st.passed)
                            put("detail", st.detail)
                        })
                    }
                })
                put("clips", JSONArray().apply {
                    rec.clips.forEach { item ->
                        val es = item.candidate.editorState
                        put(JSONObject().apply {
                            put("sourceUriString", es.sourceUriString)
                            put("clipTitle", es.clipTitle)
                            put("totalDurationMs", es.totalDurationMs)
                            put("windowMinMs", es.windowMinMs)
                            put("windowMaxMs", es.windowMaxMs)
                            put("startMs", es.startMs)
                            put("endMs", es.endMs)
                            put("hookMarkerMs", es.hookMarkerMs ?: JSONObject.NULL)
                            put("motionKeyframes", JSONArray().apply {
                                es.motionKeyframes.forEach { keyframe ->
                                    put(JSONObject().apply {
                                        put("timeMs", keyframe.timeMs)
                                        put("durationMs", keyframe.durationMs)
                                        put("type", keyframe.type.name)
                                        put("strength", keyframe.strength.toDouble())
                                    })
                                }
                            })
                            put("hookText", es.hookText)
                            put("isVertical916", es.isVertical916)
                            put("layoutMode", es.layoutMode.name)
                            put("blurRadius", es.blurRadius.toDouble())
                            put("fillBgColorHex", es.fillBgColorHex)
                            put("facecamCorner", es.facecamCorner.name)
                            put("gamingTopSplitRatio", es.gamingTopSplitRatio.toDouble())
                            put("gamingHumanOnTop", es.gamingHumanOnTop)
                            put("gamingHumanRect", JSONObject().apply {
                                put("left", es.gamingHumanRect.left.toDouble()); put("top", es.gamingHumanRect.top.toDouble())
                                put("right", es.gamingHumanRect.right.toDouble()); put("bottom", es.gamingHumanRect.bottom.toDouble())
                            })
                            put("gamingGameRect", JSONObject().apply {
                                put("left", es.gamingGameRect.left.toDouble()); put("top", es.gamingGameRect.top.toDouble())
                                put("right", es.gamingGameRect.right.toDouble()); put("bottom", es.gamingGameRect.bottom.toDouble())
                            })
                            put("faceTrackCenterX", es.faceTrackCenterX.toDouble())
                            put("pipCorner", es.pipCorner.name)
                            put("pipScale", es.pipScale.toDouble())
                            put("resolution", es.resolution.name)
                            put("hookBannerEnabled", es.hookBannerEnabled)
                            put("hookVariety", es.hookVariety.name)
                            put("hookFont", es.hookFont.name)
                            put("hookBgColorHex", es.hookBgColorHex)
                            put("showHookBackground", es.showHookBackground)
                            put("hookTextColorHex", es.hookTextColorHex)
                            put("hookPosX", es.hookPosX.toDouble())
                            put("hookPosY", es.hookPosY.toDouble())
                            put("hookScale", es.hookScale.toDouble())
                            put("captionsEnabled", es.captionsEnabled)
                            put("forceUppercase", es.forceUppercase)
                            put("captionLanguage", es.captionLanguage.name)
                            put("captionFont", es.captionFont.name)
                            put("captionAnimation", es.captionAnimation.name)
                            put("activeWordColorHex", es.activeWordColorHex)
                            put("inactiveWordColorHex", es.inactiveWordColorHex)
                            put("showCaptionBackground", es.showCaptionBackground)
                            put("captionBgColorHex", es.captionBgColorHex)
                            put("captionPosY", es.captionPosY.toDouble())
                            put("captionScale", es.captionScale.toDouble())
                            put("badgeEnabled", es.badgeEnabled)
                            put("badgeText", es.badgeText)
                            put("badgeColorHex", es.badgeColorHex)
                            put("badgePosX", es.badgePosX.toDouble())
                            put("badgePosY", es.badgePosY.toDouble())
                            put("badgeScale", es.badgeScale.toDouble())
                            put("filterPreset", es.filterPreset.name)
                            put("playbackSpeed", es.playbackSpeed.toDouble())
                            put("brandLogoUriString", es.brandLogoUriString)
                            put("brandLogoShape", es.brandLogoShape.name)
                            put("brandLogoCorner", es.brandLogoCorner.name)
                            put("brandLogoScale", es.brandLogoScale.toDouble())
                            put("brandLogoOpacity", es.brandLogoOpacity.toDouble())
                            put("brandText", es.brandText)
                            put("brandTextColorHex", es.brandTextColorHex)
                            put("brandTextPosY", es.brandTextPosY.toDouble())
                            put("watermarkText", es.watermarkText)
                            put("watermarkMode", es.watermarkMode.name)
                            put("watermarkOpacity", es.watermarkOpacity.toDouble())
                            put("viralScore", item.candidate.viralScore)
                            put("summary", item.candidate.summary)
                            put("whyViral", item.candidate.whyViral)
                            put("hashtags", item.candidate.hashtags)
                            put("sbHookContent", item.candidate.storyboard.hookContent)
                            put("sbMainContent", item.candidate.storyboard.mainContent)
                            put("sbPayoff", item.candidate.storyboard.ctaOrPayoff)
                            put("renderedFilePath", item.renderedFilePath ?: "")
                        })
                    }
                })
                put("cues", JSONArray().apply {
                    rec.cues.take(1500).forEach { c ->
                        put(JSONObject().apply {
                            put("w", c.word)
                            put("s", c.startUs)
                            put("e", c.endUs)
                        })
                    }
                })
            }
            rootArr.put(obj)
        }
        val parent = historyFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("Unable to create history storage directory.")
        }
        val temp = File(parent, historyFile.name + ".part")
        val backupTemp = File(parent, backupFile.name + ".part")
        try {
            FileOutputStream(temp).use { stream ->
                stream.write(rootArr.toString().toByteArray(Charsets.UTF_8))
                stream.flush()
                stream.fd.sync()
            }
            // Preserve only a parseable previous snapshot. Never replace a good backup
            // with a corrupt/truncated primary file.
            if (readRecords(historyFile) != null) {
                Files.copy(historyFile.toPath(), backupTemp.toPath(), StandardCopyOption.REPLACE_EXISTING)
                moveReplace(backupTemp, backupFile)
            }
            moveReplace(temp, historyFile)
        } catch (error: Throwable) {
            temp.delete()
            backupTemp.delete()
            throw error
        }
    }

    private fun moveReplace(source: File, destination: File) {
        try {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
            Files.move(source.toPath(), destination.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }
}
