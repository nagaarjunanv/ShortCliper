package com.digiclips.pro.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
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

data class WordCue(val word: String, val startUs: Long, val endUs: Long)

@UnstableApi
class Media3Clipper(private val context: Context) {

    fun exportWithEditorState(
        sourceUri: Uri,
        outputPath: String,
        state: ClipEditorState,
        cues: List<WordCue>,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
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

        // 1. Speed / Tempo
        if (state.playbackSpeed != 1.0f) {
            videoEffects += SpeedChangeEffect(state.playbackSpeed)
            audioProcessors += SonicAudioProcessor().apply { setSpeed(state.playbackSpeed) }
        }

        // 2. Aspect ratio & Resolution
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

        // 3. Hook Banner + Word-by-Word Karaoke Captions via GPU CanvasOverlay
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
                    canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                    val w = canvas.width.toFloat()
                    val h = canvas.height.toFloat()

                    // Top Hook Banner (face-safe zone)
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

                    // Lower-Third Dynamic Captions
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
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = onComplete(outputPath)
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    onError(exportException.localizedMessage ?: "Export failed")
                }
            })
            .build()

        transformer.start(editedMediaItem, outputPath)
    }
}
