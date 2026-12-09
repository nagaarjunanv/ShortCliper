package com.digiclips.pro.history

import android.content.Context
import com.digiclips.pro.editor.*
import com.digiclips.pro.ui.RenderedClipItem
import com.digiclips.pro.video.WordCue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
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

    fun loadAll(): List<PipelineRunRecord> {
        if (!historyFile.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(historyFile.readText())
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
                        resolution = runCatching { ExportResolution.valueOf(co.optString("resolution", "HD_720")) }.getOrDefault(ExportResolution.HD_720),
                        captionsEnabled = co.optBoolean("captionsEnabled", true),
                        captionLanguage = runCatching { CaptionLanguage.valueOf(co.optString("captionLanguage", "TANGLISH")) }.getOrDefault(CaptionLanguage.TANGLISH),
                        captionFont = runCatching { CaptionFont.valueOf(co.optString("captionFont", "INTER_BLACK")) }.getOrDefault(CaptionFont.INTER_BLACK),
                        captionAnimation = runCatching { CaptionAnimation.valueOf(co.optString("captionAnimation", "POP_BOUNCE")) }.getOrDefault(CaptionAnimation.POP_BOUNCE),
                        activeWordColorHex = co.optLong("activeWordColorHex", 0xFFFACC15L),
                        captionPosY = co.optDouble("captionPosY", 0.76).toFloat().coerceIn(0.05f, 0.95f),
                        captionScale = co.optDouble("captionScale", 1.0).toFloat().coerceIn(0.5f, 2.0f),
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
        }.getOrElse { emptyList() }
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
                            put("resolution", es.resolution.name)
                            put("captionsEnabled", es.captionsEnabled)
                            put("captionLanguage", es.captionLanguage.name)
                            put("captionFont", es.captionFont.name)
                            put("captionAnimation", es.captionAnimation.name)
                            put("activeWordColorHex", es.activeWordColorHex)
                            put("captionPosY", es.captionPosY.toDouble())
                            put("captionScale", es.captionScale.toDouble())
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
        historyFile.writeText(rootArr.toString())
    }
}
