package com.digiclips.pro.video

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.Size
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Brightness
import androidx.media3.effect.CanvasOverlay
import androidx.media3.effect.Crop
import androidx.media3.effect.GaussianBlur
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.MatrixTransformation
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.digiclips.pro.ai.CaptionCueTiming
import com.digiclips.pro.editor.*
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File

data class WordCue(val word: String, val startUs: Long, val endUs: Long, val isEstimatedTiming: Boolean = false)

@UnstableApi
class Media3Clipper(private val context: Context) {

    suspend fun renderClipToCacheSuspend(
        sourceUri: Uri,
        state: ClipEditorState,
        cues: List<WordCue>,
        clipIndex: Int
    ): File = suspendCancellableCoroutine { cont ->
        val outFile = File(context.cacheDir, "rendered_clip_${clipIndex}_${System.currentTimeMillis()}.mp4")
        var activeTransformer: Transformer? = null
        cont.invokeOnCancellation {
            Handler(Looper.getMainLooper()).post {
                runCatching { activeTransformer?.cancel() }
                runCatching { outFile.delete() }
            }
        }
        val composition = buildComposition(sourceUri, state, cues)
        Handler(Looper.getMainLooper()).post {
            if (!cont.isActive) {
                outFile.delete()
                return@post
            }
            val transformer = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (!cont.isActive) {
                            outFile.delete()
                            return
                        }
                        val validation = runCatching {
                            validateRenderedMp4(outFile, sourceUri, state)
                        }
                        if (validation.isSuccess) cont.resumeWith(Result.success(outFile))
                        else {
                            outFile.delete()
                            cont.resumeWith(Result.failure(validation.exceptionOrNull() ?: IllegalStateException("MP4 validation failed.")))
                        }
                    }
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        outFile.delete()
                        if (cont.isActive) cont.resumeWith(Result.failure(exportException))
                    }
                })
                .build()
            activeTransformer = transformer
            if (cont.isActive) transformer.start(composition, outFile.absolutePath)
            else outFile.delete()
        }
    }

    fun saveExistingFileToMovies(file: File): String {
        val name = "DigiClip_${System.currentTimeMillis()}.mp4"
        return saveToMoviesDigiClipsPro(file, name)
    }

    fun exportToMovies(
        sourceUri: Uri,
        state: ClipEditorState,
        cues: List<WordCue>,
        onComplete: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        val fileName = "DigiClip_${System.currentTimeMillis()}.mp4"
        val tempFile = File(context.cacheDir, fileName)
        val composition = buildComposition(sourceUri, state, cues)

        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    runCatching { validateRenderedMp4(tempFile, sourceUri, state) }
                        .onSuccess {
                            runCatching { saveToMoviesDigiClipsPro(tempFile, fileName) }
                                .onSuccess { savedLabel -> onComplete(savedLabel) }
                                .onFailure { error -> onError(error.localizedMessage ?: "Could not save rendered MP4 to Gallery") }
                        }
                        .onFailure { error ->
                            onError(error.localizedMessage ?: "Rendered MP4 failed video/audio validation.")
                        }
                    tempFile.delete()
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    tempFile.delete()
                    onError(exportException.localizedMessage ?: "Export failed")
                }
            })
            .build()

        transformer.start(composition, tempFile.absolutePath)
    }

    /**
     * Validate the actual muxed result, not just file size/duration. This catches the
     * audio-only MP4 failure mode before a clip is surfaced in Results or saved to Gallery.
     */
    private fun validateRenderedMp4(file: File, sourceUri: Uri, state: ClipEditorState) {
        require(file.isFile && file.length() > 1024L) { "Export produced an empty or incomplete MP4." }
        val extractor = MediaExtractor()
        var hasVideo = false
        var hasAudio = false
        var videoWidth = 0
        var videoHeight = 0
        try {
            extractor.setDataSource(file.absolutePath)
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    hasVideo = true
                    videoWidth = if (format.containsKey(MediaFormat.KEY_WIDTH)) format.getInteger(MediaFormat.KEY_WIDTH) else 0
                    videoHeight = if (format.containsKey(MediaFormat.KEY_HEIGHT)) format.getInteger(MediaFormat.KEY_HEIGHT) else 0
                } else if (mime.startsWith("audio/")) {
                    hasAudio = true
                }
            }
        } finally {
            extractor.release()
        }
        require(hasVideo && videoWidth > 0 && videoHeight > 0) {
            "Exported MP4 has no readable video track; refusing audio-only output."
        }

        val inputHasAudio = runCatching {
            val input = MediaExtractor()
            try {
                input.setDataSource(context, sourceUri, null)
                (0 until input.trackCount).any { index ->
                    input.getTrackFormat(index).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
                }
            } finally {
                input.release()
            }
        }.getOrNull()
        if (inputHasAudio == true) {
            require(hasAudio) { "Exported MP4 lost the source audio track." }
        }

        val retriever = MediaMetadataRetriever()
        val durationMs = try {
            retriever.setDataSource(file.absolutePath)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        } finally {
            retriever.release()
        }
        require(durationMs > 0L) { "Exported MP4 has no readable duration." }
        val expectedMs = ((state.endMs - state.startMs).coerceAtLeast(0L) /
            state.playbackSpeed.coerceAtLeast(0.1f)).toLong()
        val toleranceMs = maxOf(1_000L, (expectedMs * 0.12f).toLong())
        require(durationMs in (expectedMs - toleranceMs).coerceAtLeast(1L)..(expectedMs + toleranceMs)) {
            "Export duration mismatch: expected about ${expectedMs}ms, received ${durationMs}ms."
        }
    }

    private fun buildComposition(sourceUri: Uri, state: ClipEditorState, cues: List<WordCue>): Composition {
        val outW = if (state.isVertical916) state.resolution.width else 1920
        val outH = if (state.isVertical916) state.resolution.height else 1080

        val baseClip = MediaItem.Builder()
            .setUri(sourceUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(state.startMs)
                    .setEndPositionMs(state.endMs)
                    .build()
            )
            .build()

        val audioProcessors = mutableListOf<AudioProcessor>()
        val speedAndFilterEffects = mutableListOf<Effect>()
        if (state.playbackSpeed != 1.0f) {
            speedAndFilterEffects += SpeedChangeEffect(state.playbackSpeed)
            audioProcessors += SonicAudioProcessor().apply { setSpeed(state.playbackSpeed) }
        }
        buildColorFilterEffect(state.filterPreset)?.let { speedAndFilterEffects += it }

        val captionOverlay = buildOverlayEffect(state, cues)
        val clipDurationMs = ((state.endMs - state.startMs) / state.playbackSpeed).toLong().coerceAtLeast(1000L)

        return when {
            state.isVertical916 && state.layoutMode == CanvasLayoutMode.BLUR_BG -> {
                val bgEffects = speedAndFilterEffects + listOf(
                    Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + if (state.blurRadius <= 0f) emptyList() else listOf(GaussianBlur(state.blurRadius.coerceIn(1f, 25f)))
                val bgItem = EditedMediaItem.Builder(baseClip)
                    .setRemoveAudio(true)
                    .setEffects(Effects(emptyList(), bgEffects))
                    .build()

                val fgEffects = speedAndFilterEffects + listOf(
                    Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + listOfNotNull(captionOverlay)
                val fgItem = EditedMediaItem.Builder(baseClip)
                    .setEffects(Effects(audioProcessors, fgEffects))
                    .build()

                Composition.Builder(
                    EditedMediaItemSequence.Builder(fgItem).build(),
                    EditedMediaItemSequence.Builder(bgItem).build()
                ).setVideoCompositorSettings(simpleCompositor(outW, outH)).build()
            }

            state.isVertical916 && (state.layoutMode == CanvasLayoutMode.FILL_BG || state.layoutMode == CanvasLayoutMode.CINEMA_FIT) -> {
                val bgColor = if (state.layoutMode == CanvasLayoutMode.CINEMA_FIT) Color.BLACK else state.fillBgColorHex.toInt()
                val bgFile = createSolidColorPng(bgColor)
                val bgMedia = MediaItem.Builder()
                    .setUri(Uri.fromFile(bgFile))
                    .setImageDurationMs(clipDurationMs)
                    .build()
                val bgItem = EditedMediaItem.Builder(bgMedia).setFrameRate(30).build()

                val fgEffects = speedAndFilterEffects + listOf(
                    Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + listOfNotNull(captionOverlay)
                val fgItem = EditedMediaItem.Builder(baseClip)
                    .setEffects(Effects(audioProcessors, fgEffects))
                    .build()

                Composition.Builder(
                    EditedMediaItemSequence.Builder(fgItem).build(),
                    EditedMediaItemSequence.Builder(bgItem).build()
                ).setVideoCompositorSettings(simpleCompositor(outW, outH)).build()
            }

            state.isVertical916 && state.layoutMode == CanvasLayoutMode.GAMING_SPLIT -> {
                val topH = (outH * state.gamingTopSplitRatio.coerceIn(0.25f, 0.60f)).toInt()
                val botH = outH - topH
                val humanTargetH = if (state.gamingHumanOnTop) topH else botH
                val gameTargetH = if (state.gamingHumanOnTop) botH else topH

                fun toMedia3Crop(r: NormalizedCropRect): Crop {
                    val safe = CropRectEditor.normalize(r)
                    val l = safe.left * 2f - 1f
                    val ri = safe.right * 2f - 1f
                    val b = 1f - safe.bottom * 2f
                    val t = 1f - safe.top * 2f
                    return Crop(l.coerceIn(-1f, 0.95f), ri.coerceIn(-0.95f, 1f), b.coerceIn(-1f, 0.95f), t.coerceIn(-0.95f, 1f))
                }

                val gameEffects = speedAndFilterEffects + listOf(
                    toMedia3Crop(state.gamingGameRect),
                    Presentation.createForWidthAndHeight(outW, gameTargetH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + (if (!state.gamingHumanOnTop) listOfNotNull(captionOverlay) else emptyList())
                val gameItem = EditedMediaItem.Builder(baseClip)
                    .setEffects(Effects(audioProcessors, gameEffects))
                    .build()

                val camEffects = speedAndFilterEffects + listOf(
                    toMedia3Crop(state.gamingHumanRect),
                    Presentation.createForWidthAndHeight(outW, humanTargetH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + (if (state.gamingHumanOnTop) listOfNotNull(captionOverlay) else emptyList())
                val camItem = EditedMediaItem.Builder(baseClip)
                    .setRemoveAudio(true)
                    .setEffects(Effects(emptyList(), camEffects))
                    .build()

                val topItem = if (state.gamingHumanOnTop) camItem else gameItem
                val botItem = if (state.gamingHumanOnTop) gameItem else camItem

                Composition.Builder(
                    EditedMediaItemSequence.Builder(topItem).build(),
                    EditedMediaItemSequence.Builder(botItem).build()
                ).setVideoCompositorSettings(object : VideoCompositorSettings {
                    override fun getOutputSize(inputSizes: MutableList<Size>): Size = Size(outW, outH)
                    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
                        return if (inputId == 0) {
                            StaticOverlaySettings.Builder()
                                .setOverlayFrameAnchor(0f, 1f)
                                .setBackgroundFrameAnchor(0f, 1f)
                                .build()
                        } else {
                            StaticOverlaySettings.Builder()
                                .setOverlayFrameAnchor(0f, -1f)
                                .setBackgroundFrameAnchor(0f, -1f)
                                .build()
                        }
                    }
                }).build()
            }

            state.isVertical916 && state.layoutMode == CanvasLayoutMode.DUAL_PIP -> {
                val pipScale = state.pipScale.coerceIn(0.22f, 0.46f)
                val pipW = (outW * pipScale).toInt().coerceAtLeast(120)
                val pipH = (pipW * 1.15f).toInt().coerceAtLeast(140)
                val mainEffects = speedAndFilterEffects + listOf(
                    Presentation.createForWidthAndHeight(outW, outH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + listOfNotNull(captionOverlay)
                val mainItem = EditedMediaItem.Builder(baseClip)
                    .setEffects(Effects(audioProcessors, mainEffects))
                    .build()

                val pipEffects = speedAndFilterEffects + listOf(
                    Presentation.createForWidthAndHeight(pipW, pipH, Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP)
                )
                val pipItem = EditedMediaItem.Builder(baseClip)
                    .setRemoveAudio(true)
                    .setEffects(Effects(emptyList(), pipEffects))
                    .build()

                val (ax, ay, bx, by) = when (state.pipCorner) {
                    FacecamCorner.TOP_LEFT -> listOf(-1f, 1f, -0.92f, 0.90f)
                    FacecamCorner.TOP_RIGHT -> listOf(1f, 1f, 0.92f, 0.90f)
                    FacecamCorner.BOTTOM_LEFT -> listOf(-1f, -1f, -0.92f, -0.82f)
                    FacecamCorner.BOTTOM_RIGHT -> listOf(1f, -1f, 0.92f, -0.82f)
                }

                Composition.Builder(
                    EditedMediaItemSequence.Builder(pipItem).build(),
                    EditedMediaItemSequence.Builder(mainItem).build()
                ).setVideoCompositorSettings(object : VideoCompositorSettings {
                    override fun getOutputSize(inputSizes: MutableList<Size>): Size = Size(outW, outH)
                    override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
                        return if (inputId == 0) {
                            StaticOverlaySettings.Builder()
                                .setOverlayFrameAnchor(ax, ay)
                                .setBackgroundFrameAnchor(bx, by)
                                .build()
                        } else {
                            StaticOverlaySettings.Builder().build()
                        }
                    }
                }).build()
            }

            else -> {
                val layoutConst = if (state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK) {
                    Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP
                } else {
                    Presentation.LAYOUT_SCALE_TO_FIT
                }
                val faceTrackCrop = if (state.layoutMode == CanvasLayoutMode.FACE_TRACK) {
                    val ndcCenter = (state.faceTrackCenterX.coerceIn(0.15f, 0.85f) * 2f) - 1f
                    val halfSpan = 0.56f
                    val left = (ndcCenter - halfSpan).coerceIn(-1f, 1f - halfSpan * 2f)
                    val right = (left + halfSpan * 2f).coerceAtMost(1f)
                    listOf(Crop(left, right, -1f, 1f))
                } else emptyList()

                val fx = speedAndFilterEffects + faceTrackCrop + listOf(
                    Presentation.createForWidthAndHeight(outW, outH, layoutConst)
                ) + listOfNotNull(buildMotionEffect(state.motionKeyframes)) + listOfNotNull(captionOverlay)
                val singleItem = EditedMediaItem.Builder(baseClip)
                    .setEffects(Effects(audioProcessors, fx))
                    .build()
                Composition.Builder(EditedMediaItemSequence.Builder(singleItem).build()).build()
            }
        }
    }

    /** Animated, timestamp-driven zoom/shake keyframes rendered by Media3 Transformer. */
    private fun buildMotionEffect(keyframes: List<MotionKeyframe>): Effect? {
        if (keyframes.isEmpty()) return null
        val ordered = keyframes.sortedBy { it.timeMs }
        return MatrixTransformation { presentationTimeUs ->
            val timeMs = presentationTimeUs / 1000f
            val active = ordered.lastOrNull {
                timeMs >= it.timeMs && timeMs <= it.timeMs + it.durationMs.coerceAtLeast(1L)
            }
            val matrix = Matrix()
            if (active != null) {
                val duration = active.durationMs.coerceAtLeast(1L).toFloat()
                val progress = ((timeMs - active.timeMs) / duration).coerceIn(0f, 1f)
                when (active.type) {
                    MotionKeyframeType.ZOOM_IN -> {
                        val amount = active.strength.coerceIn(0.02f, 0.25f)
                        val scale = 1f + amount * progress
                        matrix.postScale(scale, scale)
                    }
                    MotionKeyframeType.PUNCH_IN -> {
                        val amount = active.strength.coerceIn(0.02f, 0.22f)
                        val scale = 1f + amount * (1f - progress) * (1f - progress)
                        matrix.postScale(scale, scale)
                    }
                    MotionKeyframeType.ZOOM_OUT -> {
                        val amount = active.strength.coerceIn(0.02f, 0.22f)
                        val scale = (1f + amount) - amount * progress
                        matrix.postScale(scale, scale)
                    }
                    MotionKeyframeType.SHAKE -> {
                        val decay = 1f - progress
                        val phase = (timeMs - active.timeMs) * 0.075f
                        val amplitude = active.strength.coerceIn(0.002f, 0.02f) * decay
                        matrix.postScale(1.035f, 1.035f)
                        matrix.postTranslate(
                            kotlin.math.sin(phase.toDouble()).toFloat() * amplitude,
                            kotlin.math.cos(phase.toDouble() * 1.3).toFloat() * amplitude
                        )
                    }
                }
            }
            matrix
        }
    }

    private fun buildColorFilterEffect(preset: VideoFilterPreset): Effect? = when (preset) {
        VideoFilterPreset.NORMAL -> null
        VideoFilterPreset.VIBRANT_POP -> HslAdjustment.Builder().adjustSaturation(30f).build()
        VideoFilterPreset.WARM_GOLDEN -> HslAdjustment.Builder().adjustHue(-12f).adjustSaturation(18f).build()
        VideoFilterPreset.COOL_CYBER -> HslAdjustment.Builder().adjustHue(18f).adjustSaturation(15f).build()
        VideoFilterPreset.DRAMATIC_BW -> RgbFilter.createGrayscaleFilter()
        VideoFilterPreset.CRISP_BRIGHT -> Brightness(0.12f)
    }

    private fun simpleCompositor(w: Int, h: Int) = object : VideoCompositorSettings {
        override fun getOutputSize(inputSizes: MutableList<Size>): Size = Size(w, h)
        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings =
            StaticOverlaySettings.Builder().build()
    }

    private fun createSolidColorPng(colorInt: Int): File {
        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(colorInt)
        val f = File(context.cacheDir, "fill_bg_${colorInt}.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        return f
    }

    private fun loadScaledBrandLogo(uriStr: String): Bitmap? {
        if (uriStr.isBlank()) return null
        return runCatching {
            val uri = Uri.parse(uriStr)
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val raw = BitmapFactory.decodeStream(stream) ?: return null
                val maxSide = 220
                if (raw.width <= maxSide && raw.height <= maxSide) return raw
                val ratio = minOf(maxSide.toFloat() / raw.width, maxSide.toFloat() / raw.height)
                val scaled = Bitmap.createScaledBitmap(
                    raw,
                    (raw.width * ratio).toInt().coerceAtLeast(1),
                    (raw.height * ratio).toInt().coerceAtLeast(1),
                    true
                )
                if (scaled != raw) raw.recycle()
                scaled
            }
        }.getOrNull()
    }

    private fun buildOverlayEffect(state: ClipEditorState, cues: List<WordCue>): OverlayEffect? {
        val hasBrand = state.brandLogoUriString.isNotBlank() ||
            state.brandText.isNotBlank() ||
            (state.watermarkMode != WatermarkMode.NONE && state.watermarkText.isNotBlank())
        if (!state.hookBannerEnabled && !state.captionsEnabled && !state.badgeEnabled && !hasBrand) return null

        val logoBitmap = loadScaledBrandLogo(state.brandLogoUriString)
        val overlay: TextureOverlay = object : CanvasOverlay(true) {
            private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            private val captionTypeface: Typeface = runCatching {
                Typeface.createFromAsset(context.assets, state.captionFont.assetFile)
            }.getOrElse { Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
            private val hookTypeface: Typeface = runCatching {
                Typeface.createFromAsset(context.assets, state.hookFont.assetFile)
            }.getOrElse { Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }

            private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
            }

            override fun onDraw(canvas: Canvas, presentationTimeUs: Long) {
                canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
                val w = canvas.width.toFloat()
                val h = canvas.height.toFloat()

                // Watermark layer (behind hook/captions)
                if (state.watermarkMode != WatermarkMode.NONE && state.watermarkText.isNotBlank()) {
                    textPaint.typeface = captionTypeface
                    textPaint.color = Color.WHITE
                    textPaint.alpha = (state.watermarkOpacity.coerceIn(0.05f, 0.75f) * 255).toInt()
                    if (state.watermarkMode == WatermarkMode.TILED) {
                        textPaint.textSize = w * 0.042f
                        textPaint.textAlign = Paint.Align.CENTER
                        canvas.save()
                        canvas.rotate(-28f, w / 2f, h / 2f)
                        val stepX = w * 0.45f
                        val stepY = h * 0.20f
                        var y = -h * 0.2f
                        while (y < h * 1.2f) {
                            var x = -w * 0.2f
                            while (x < w * 1.2f) {
                                canvas.drawText(state.watermarkText, x, y, textPaint)
                                x += stepX
                            }
                            y += stepY
                        }
                        canvas.restore()
                    } else {
                        textPaint.textSize = w * 0.032f
                        textPaint.textAlign = Paint.Align.RIGHT
                        canvas.drawText(state.watermarkText, w * 0.94f, h * 0.94f, textPaint)
                        textPaint.textAlign = Paint.Align.CENTER
                    }
                    textPaint.alpha = 255
                }

                // Brand Logo (supports Square or Circle shape + size scale)
                if (logoBitmap != null && !logoBitmap.isRecycled) {
                    val targetW = w * 0.14f * state.brandLogoScale.coerceIn(0.4f, 2.0f)
                    val isCircle = state.brandLogoShape == BrandLogoShape.CIRCLE
                    val targetH = if (isCircle) targetW else targetW * (logoBitmap.height.toFloat() / logoBitmap.width.coerceAtLeast(1))
                    val marginX = w * 0.05f
                    val marginY = h * 0.06f
                    val left = when (state.brandLogoCorner) {
                        FacecamCorner.TOP_LEFT, FacecamCorner.BOTTOM_LEFT -> marginX
                        FacecamCorner.TOP_RIGHT, FacecamCorner.BOTTOM_RIGHT -> w - marginX - targetW
                    }
                    val top = when (state.brandLogoCorner) {
                        FacecamCorner.TOP_LEFT, FacecamCorner.TOP_RIGHT -> marginY
                        FacecamCorner.BOTTOM_LEFT, FacecamCorner.BOTTOM_RIGHT -> h - marginY - targetH
                    }
                    bitmapPaint.alpha = (state.brandLogoOpacity.coerceIn(0.1f, 1.0f) * 255).toInt()
                    val dst = RectF(left, top, left + targetW, top + targetH)
                    if (isCircle) {
                        canvas.save()
                        val clip = Path().apply { addOval(dst, Path.Direction.CW) }
                        canvas.clipPath(clip)
                        canvas.drawBitmap(logoBitmap, null, dst, bitmapPaint)
                        canvas.restore()
                    } else {
                        canvas.drawBitmap(logoBitmap, null, dst, bitmapPaint)
                    }
                }

                // Brand Handle / Text
                if (state.brandText.isNotBlank()) {
                    textPaint.typeface = captionTypeface
                    textPaint.textSize = w * 0.036f
                    textPaint.color = state.brandTextColorHex.toInt()
                    textPaint.textAlign = Paint.Align.CENTER
                    textPaint.setShadowLayer(6f, 0f, 2f, Color.BLACK)
                    canvas.drawText(state.brandText, w / 2f, (h * state.brandTextPosY).coerceIn(h * 0.06f, h * 0.95f), textPaint)
                    textPaint.clearShadowLayer()
                }

                if (state.hookBannerEnabled && state.hookText.isNotBlank()) {
                    textPaint.typeface = hookTypeface
                    textPaint.textSize = w * 0.048f * state.hookScale
                    textPaint.color = state.hookTextColorHex.toInt()
                    val padX = w * 0.035f
                    val padY = h * 0.012f
                    val maxTextW = w * 0.84f
                    val hookLines = mutableListOf<String>()
                    var remaining = state.hookText.trim()
                    while (remaining.isNotEmpty()) {
                        val count = textPaint.breakText(remaining, true, maxTextW, null)
                        if (count <= 0) break
                        var take = count.coerceAtMost(remaining.length)
                        if (take < remaining.length) {
                            val boundary = remaining.substring(0, take).lastIndexOf(' ')
                            if (boundary > 0) take = boundary
                        }
                        hookLines += remaining.substring(0, take).trim()
                        remaining = remaining.substring(take).trimStart()
                    }
                    if (hookLines.isEmpty()) hookLines += state.hookText.take(40)
                    val lineWidths = hookLines.map { textPaint.measureText(it) }
                    val textW = (lineWidths.maxOrNull() ?: 0f).coerceAtMost(maxTextW)
                    val lineH = textPaint.textSize * 1.12f
                    val blockH = lineH * hookLines.size
                    val cx = (w * state.hookPosX).coerceIn(textW / 2f + padX, (w - textW / 2f - padX).coerceAtLeast(textW / 2f + padX))
                    val cy = (h * state.hookPosY).coerceIn(blockH + 10f, h - 20f)
                    if (state.showHookBackground) {
                        bgPaint.color = state.hookBgColorHex.toInt()
                        val rect = RectF(cx - textW / 2f - padX, cy - blockH, cx + textW / 2f + padX, cy + padY)
                        canvas.drawRoundRect(rect, 20f, 20f, bgPaint)
                    }
                    hookLines.forEachIndexed { index, line ->
                        canvas.drawText(line, cx, cy - (hookLines.lastIndex - index) * lineH, textPaint)
                    }
                }

                if (state.badgeEnabled && state.badgeText.isNotBlank()) {
                    textPaint.typeface = hookTypeface
                    textPaint.textSize = w * 0.034f * state.badgeScale
                    textPaint.color = Color.WHITE
                    val bw = textPaint.measureText(state.badgeText)
                    val cx = (w * state.badgePosX).coerceIn(bw / 2f + 24f, (w - bw / 2f - 24f).coerceAtLeast(bw / 2f + 24f))
                    val cy = (h * state.badgePosY).coerceIn(textPaint.textSize + 10f, h - 30f)
                    bgPaint.color = state.badgeColorHex.toInt()
                    val rect = RectF(cx - bw / 2f - 20f, cy - textPaint.textSize, cx + bw / 2f + 20f, cy + 14f)
                    canvas.drawRoundRect(rect, 14f, 14f, bgPaint)
                    canvas.drawText(state.badgeText, cx, cy, textPaint)
                }

                if (state.captionsEnabled && cues.isNotEmpty()) {
                    val activeIdx = CaptionCueTiming.activeIndex(cues, presentationTimeUs, state.playbackSpeed)
                    if (activeIdx >= 0) {
                        textPaint.typeface = captionTypeface
                        val baseSize = w * 0.056f * state.captionScale
                        val cy = h * state.captionPosY
                        val groupEnd = activeIdx + 1
                        val sliceStart = CaptionCueTiming.visibleStartIndex(
                            cues,
                            activeIdx,
                            oneByOne = state.captionAnimation == CaptionAnimation.ONE_BY_ONE
                        )
                        val words = (sliceStart until groupEnd).map { idx ->
                            val raw = cues[idx].word
                            (if (state.forceUppercase) raw.uppercase() else raw) to (idx == activeIdx)
                        }
                        val maxSafeW = w * 0.84f
                        val fullLine = words.joinToString(" ") { it.first }
                        var fittedSize = baseSize
                        textPaint.textSize = fittedSize
                        var totalW = textPaint.measureText(fullLine)
                        if (totalW > maxSafeW && totalW > 0f) {
                            fittedSize *= (maxSafeW / totalW)
                            textPaint.textSize = fittedSize
                            totalW = textPaint.measureText(fullLine)
                        }
                        val safeCy = cy.coerceIn(h * 0.14f, h * 0.85f)
                        val activeCue = cues[activeIdx]
                        val speed = state.playbackSpeed.coerceAtLeast(0.1f)
                        val cueStartOutUs = (activeCue.startUs / speed).toLong()
                        val cueEndOutUs = (activeCue.endUs / speed).toLong()
                        val cueDuration = (cueEndOutUs - cueStartOutUs).coerceAtLeast(1L)
                        val cueProgress = ((presentationTimeUs - cueStartOutUs).toFloat() / cueDuration).coerceIn(0f, 1f)
                        val pulse = 1f + 0.08f * kotlin.math.sin(cueProgress * Math.PI).toFloat()
                        val animatedBaseline = if (state.captionAnimation == CaptionAnimation.SLIDE_UP) {
                            safeCy + (1f - cueProgress) * fittedSize * 0.28f
                        } else safeCy

                        if (state.showCaptionBackground) {
                            bgPaint.color = state.captionBgColorHex.toInt()
                            val boxRect = RectF(
                                (w / 2f - totalW / 2f - 20f).coerceAtLeast(w * 0.06f),
                                safeCy - fittedSize * 1.1f,
                                (w / 2f + totalW / 2f + 20f).coerceAtMost(w * 0.94f),
                                safeCy + fittedSize * 0.35f
                            )
                            canvas.drawRoundRect(boxRect, 14f, 14f, bgPaint)
                        }

                        val strokePaint = Paint(textPaint).apply {
                            style = Paint.Style.STROKE
                            strokeWidth = (fittedSize * 0.14f).coerceAtLeast(4f)
                            color = Color.BLACK
                            textAlign = Paint.Align.LEFT
                        }
                        textPaint.style = Paint.Style.FILL
                        textPaint.textAlign = Paint.Align.LEFT
                        var cursorX = (w / 2f - totalW / 2f).coerceAtLeast(w * 0.08f)
                        words.forEach { (wd, isActive) ->
                            val sz = when {
                                isActive && state.captionAnimation == CaptionAnimation.POP_BOUNCE -> fittedSize * 1.15f
                                isActive && state.captionAnimation == CaptionAnimation.NEON_PULSE -> fittedSize * pulse
                                else -> fittedSize
                            }
                            textPaint.textSize = sz
                            strokePaint.textSize = sz
                            textPaint.color = if (isActive) state.activeWordColorHex.toInt() else state.inactiveWordColorHex.toInt()
                            if (isActive && (state.captionAnimation == CaptionAnimation.KARAOKE_GLOW || state.captionAnimation == CaptionAnimation.NEON_PULSE)) {
                                textPaint.setShadowLayer(if (state.captionAnimation == CaptionAnimation.NEON_PULSE) fittedSize * 0.42f else fittedSize * 0.28f, 0f, 0f, state.activeWordColorHex.toInt())
                            } else {
                                textPaint.clearShadowLayer()
                            }
                            canvas.drawText(wd, cursorX, animatedBaseline, strokePaint)
                            canvas.drawText(wd, cursorX, animatedBaseline, textPaint)
                            textPaint.clearShadowLayer()
                            cursorX += textPaint.measureText("$wd ")
                        }
                        textPaint.textSize = baseSize
                        textPaint.textAlign = Paint.Align.CENTER
                    }
                }
            }
        }
        return OverlayEffect(listOf(overlay))
    }

    private fun saveToMoviesDigiClipsPro(srcFile: File, displayName: String): String {
        require(srcFile.exists() && srcFile.isFile && srcFile.length() > 0L) {
            "Rendered MP4 is missing or empty; refusing to save an invalid clip."
        }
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
            ?: error("Could not create the Gallery video entry.")
        try {
            val output = resolver.openOutputStream(uri)
                ?: error("Could not open the Gallery output stream.")
            output.use { out -> srcFile.inputStream().use { inp -> inp.copyTo(out) } }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val publish = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, publish, null, null)
            }
            return "Movies/DigiClipsPro/$displayName"
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }
}
