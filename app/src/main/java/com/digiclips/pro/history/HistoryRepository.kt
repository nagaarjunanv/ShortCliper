package com.digiclips.pro.history

import android.content.Context
import com.digiclips.pro.editor.*
import com.digiclips.pro.ui.RenderedClipItem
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
    val clips: List<RenderedClipItem>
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
                    StageStatusLog(
                        stageName = so.getString("stageName"),
                        passed = so.getBoolean("passed"),
                        detail = so.getString("detail")
                    )
                }
                val clipsArr = obj.getJSONArray("clips")
                val clips = (0 until clipsArr.length()).map { cIdx ->
                    val co = clipsArr.getJSONObject(cIdx)
                    val st = ClipEditorState(
                        sourceUriString = co.getString("sourceUriString"),
                        clipTitle = co.optString("clipTitle", "Clip #${cIdx + 1}"),
                        totalDurationMs = co.optLong("totalDurationMs", 30_000L),
                        startMs = co.optLong("startMs", 0L),
                        endMs = co.optLong("endMs", 30_000L),
                        hookText = co.optString("hookText", "WAIT FOR IT!"),
                        isVertical916 = co.optBoolean("isVertical916", true)
                    )
                    RenderedClipItem(
                        candidate = GeneratedClipCandidate(
                            index = cIdx + 1,
                            editorState = st,
                            viralScore = co.optInt("viralScore", 80),
                            summary = co.optString("summary", ""),
                            whyViral = co.optString("whyViral", ""),
                            hashtags = co.optString("hashtags", "#Shorts #Viral")
                        ),
                        renderedFilePath = co.optString("renderedFilePath", "").ifBlank { null }
                    )
                }
                PipelineRunRecord(
                    id = obj.getString("id"),
                    timestampLabel = obj.getString("timestampLabel"),
                    sourceLabel = obj.getString("sourceLabel"),
                    stages = stages,
                    clips = clips
                )
            }
        }.getOrElse { emptyList() }
    }

    fun saveRun(sourceLabel: String, stages: List<StageStatusLog>, clips: List<RenderedClipItem>) {
        val current = loadAll().toMutableList()
        val label = SimpleDateFormat("MMM dd, HH:mm", Locale.getDefault()).format(Date())
        val newRec = PipelineRunRecord(
            id = System.currentTimeMillis().toString(),
            timestampLabel = label,
            sourceLabel = sourceLabel,
            stages = stages,
            clips = clips
        )
        current.add(0, newRec)
        val trimmed = current.take(25)

        val rootArr = JSONArray()
        trimmed.forEach { rec ->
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
                            put("startMs", es.startMs)
                            put("endMs", es.endMs)
                            put("hookText", es.hookText)
                            put("isVertical916", es.isVertical916)
                            put("viralScore", item.candidate.viralScore)
                            put("summary", item.candidate.summary)
                            put("whyViral", item.candidate.whyViral)
                            put("hashtags", item.candidate.hashtags)
                            put("renderedFilePath", item.renderedFilePath ?: "")
                        })
                    }
                })
            }
            rootArr.put(obj)
        }
        historyFile.writeText(rootArr.toString())
    }
}
