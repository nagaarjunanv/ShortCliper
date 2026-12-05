package com.digiclips.pro.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.digiclips.pro.editor.CanvasLayoutMode
import com.digiclips.pro.editor.ClipEditorState
import java.io.File

data class WordCue(val word: String, val startUs: Long, val endUs: Long)

@UnstableApi
class Media3Clipper(private val context: Context) {

    fun exportToMovies(
        sourceUri: Uri,
        state: ClipEditorState,
        cues: List<WordCue>,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val fileName = "DigiClip_${System.currentTimeMillis()}.mp4"
        val tempFile = File(context.cacheDir, fileName)

        val clippedItem = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(state.startMs)
                    .setEndPositionMs(state.endMs)
                    .build()
            )
            .build()

        val videoEffects = mutableListOf<Effect>()
        val audioProcessors = mutableListOf<AudioProcessor>()

        if (state.playbackSpeed != 1.0f) {
            videoEffects += SpeedChangeEffect(state.playbackSpeed)
            audioProcessors += SonicAudioProcessor().apply { setSpeed(state.playbackSpeed) }
        }

        val layoutConst = when (state.layoutMode) {
            CanvasLayoutMode.FULL_CROP, CanvasLayoutMode.FACE_TRACK -> Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
            else -> Presentation.LAYOUT_SCALE_TO_FIT
        }
        if (state.isVertical916) {
            videoEffects += Presentation.createForWidthAndHeight(
                state.resolution.width,
                state.resolution.height,
                layoutConst
            )
        } else {
            videoEffects += Presentation.createForWidthAndHeight(1920, 1080, Presentation.LAYOUT_SCALE_TO_FIT)
        }

        if (state.hookBannerEnabled || state.captionsEnabled) {
            val overlay: TextureOverlay = object : CanvasOverlay(/* useInputFrameSize= */ true) {
                private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
                private val loadedTypeface: Typeface = runCatching {
                    Typeface.createFromAsset(context.assets, state.captionFont.assetFile)
                }.getOrElse { Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

                private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = loadedTypeface
                    textAlign = Paint.Align.CENTER
                }

                override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
                    canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                    val w = canvas.width.toFloat()
                    val h = canvas.height.toFloat()

                    if (state.hookBannerEnabled && state.hookText.isNotBlank()) {
                        textPaint.textSize = w * 0.048f
                        textPaint.color = state.hookTextColorHex.toInt()
                        val textW = textPaint.measureText(state.hookText)
                        val padX = w * 0.04f
                        val padY = h * 0.014f
                        val cx = w / 2f
                        val cy = h * 0.14f
                        bgPaint.color = state.hookBgColorHex.toInt()
                        val rect = RectF(cx - textW / 2f - padX, cy - textPaint.textSize, cx + textW / 2f + padX, cy + padY)
                        canvas.drawRoundRect(rect, 20f, 20f, bgPaint)
                        canvas.drawText(state.hookText, cx, cy, textPaint)
                    }

                    if (state.captionsEnabled && cues.isNotEmpty()) {
                        val activeCue = cues.firstOrNull { presentationTimeUs in it.startUs..it.endUs }
                        if (activeCue != null) {
                            textPaint.textSize = w * 0.062f
                            textPaint.color = state.activeWordColorHex.toInt()
                            val cx = w / 2f
                            val cy = h * 0.76f
                            val tw = textPaint.measureText(activeCue.word)
                            bgPaint.color = state.captionBgColorHex.toInt()
                            val rect = RectF(cx - tw / 2f - 28f, cy - textPaint.textSize, cx + tw / 2f + 28f, cy + 20f)
                            canvas.drawRoundRect(rect, 18f, 18f, bgPaint)
                            canvas.drawText(activeCue.word, cx, cy, textPaint)
                        }
                    }
                }
            }
            videoEffects += OverlayEffect(listOf(overlay))
        }

        val editedMediaItem = EditedMediaItem.Builder(clippedItem)
            .setEffects(Effects(audioProcessors, videoEffects))
            .build()

        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    val savedLabel = saveToMoviesDigiClipsPro(tempFile, fileName)
                    tempFile.delete()
                    onComplete(savedLabel)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    tempFile.delete()
                    onError(exportException.localizedMessage ?: "Export failed")
                }
            })
            .build()

        transformer.start(editedMediaItem, tempFile.absolutePath)
    }

    private fun saveToMoviesDigiClipsPro(srcFile: File, displayName: String): String {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/DigiClipsPro")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
            ?: return srcFile.absolutePath
        resolver.openOutputStream(uri)?.use { out ->
            srcFile.inputStream().use { inp -> inp.copyTo(out) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        }
        return "Movies/DigiClipsPro/$displayName"
    }
}
