package com.digiclips.pro.ui

import android.graphics.Typeface
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.LayoutInflater
import android.os.Build
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.digiclips.pro.R
import com.digiclips.pro.ai.CaptionCueTiming
import com.digiclips.pro.editor.*
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun ClipStudioEditorScreen(
    initialState: ClipEditorState,
    cues: List<WordCue>,
    isExporting: Boolean,
    isTranscribing: Boolean,
    statusMessage: String,
    onTranscribe: (ClipEditorState) -> Unit,
    onExport: (ClipEditorState, List<WordCue>) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    // A different selected clip can reuse the same source URI but have different trim bounds.
    // Key editor state to the complete incoming clip state, not only the URI.
    var state by remember(initialState) { mutableStateOf(initialState) }
    var editableCues by remember(cues) { mutableStateOf(cues) }
    var paragraphText by remember(cues) { mutableStateOf(cues.joinToString(" ") { it.word }) }
    var isParagraphMode by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showGamingDialog by remember { mutableStateOf(false) }
    val tabs = listOf("Trim & Speed", "Layout", "Hook Banner", "Captions", "Overlays", "Filters")

    val captionFontFamily = remember(state.captionFont) {
        runCatching { FontFamily(Typeface.createFromAsset(context.assets, state.captionFont.assetFile)) }
            .getOrElse { FontFamily.SansSerif }
    }
    val hookFontFamily = remember(state.hookFont) {
        runCatching { FontFamily(Typeface.createFromAsset(context.assets, state.hookFont.assetFile)) }
            .getOrElse { FontFamily.SansSerif }
    }

    val exoPlayer = remember(state.sourceUriString) {
        ExoPlayer.Builder(context).build().apply {
            if (state.sourceUriString.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(state.sourceUriString)))
                prepare()
                seekTo(state.startMs)
                playWhenReady = true
            }
        }
    }
    // A second synchronized decoder is used only as the blurred canvas layer.
    val blurBgPlayer = remember(state.sourceUriString) {
        ExoPlayer.Builder(context).build().apply {
            // This player is a visual-only duplicate (blur background / secondary
            // gameplay panel). The foreground player is the sole audio source.
            // Muting before prepare/play prevents doubled audio and echo in preview.
            volume = 0f
            if (state.sourceUriString.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(state.sourceUriString)))
                prepare()
                seekTo(state.startMs)
                playWhenReady = true
            }
        }
    }
    var isPlaying by remember { mutableStateOf(true) }
    var currentPosMs by remember { mutableLongStateOf(state.startMs) }

    DisposableEffect(exoPlayer, blurBgPlayer) {
        onDispose {
            exoPlayer.release()
            blurBgPlayer.release()
        }
    }

    LaunchedEffect(exoPlayer, blurBgPlayer, state.startMs, state.endMs, state.playbackSpeed, state.layoutMode) {
        exoPlayer.setPlaybackSpeed(state.playbackSpeed)
        blurBgPlayer.setPlaybackSpeed(state.playbackSpeed)
        // Reassert the invariant whenever editor playback state changes: only the
        // primary source player may contribute audio to the preview mix.
        blurBgPlayer.volume = 0f
        while (true) {
            currentPosMs = exoPlayer.currentPosition
            val needsSecondPreview = state.layoutMode == CanvasLayoutMode.BLUR_BG ||
                state.layoutMode == CanvasLayoutMode.GAMING_SPLIT
            if (currentPosMs >= state.endMs || currentPosMs < state.startMs) {
                exoPlayer.seekTo(state.startMs)
                blurBgPlayer.seekTo(state.startMs)
            } else if (needsSecondPreview && kotlin.math.abs(blurBgPlayer.currentPosition - currentPosMs) > 120L) {
                blurBgPlayer.seekTo(currentPosMs)
            }
            if (!needsSecondPreview || !exoPlayer.playWhenReady) blurBgPlayer.pause()
            else blurBgPlayer.play()
            delay(120L)
        }
    }

    if (showGamingDialog) {
        AlertDialog(
            onDismissRequest = { showGamingDialog = false },
            title = { Text("Gaming Split Cropper (16:9)", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. Streamer Facecam Corner (Top ${(state.gamingTopSplitRatio * 100).toInt()}%)")
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FacecamCorner.entries.forEach { corner ->
                            FilterChip(
                                selected = state.facecamCorner == corner,
                                onClick = { state = state.copy(facecamCorner = corner) },
                                label = { Text(corner.label) }
                            )
                        }
                    }
                    Text("2. Top/Bottom Split: ${(state.gamingTopSplitRatio * 100).toInt()}% / ${100 - (state.gamingTopSplitRatio * 100).toInt()}%")
                    Slider(value = state.gamingTopSplitRatio, onValueChange = { state = state.copy(gamingTopSplitRatio = it) }, valueRange = 0.25f..0.55f)
                }
            },
            confirmButton = { Button(onClick = { showGamingDialog = false }) { Text("Apply Gaming Layout") } }
        )
    }

    val previewW = 132.dp
    val previewH = 220.dp

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = Color(0xFFF8FAFC),
        topBar = {
            TopAppBar(
                title = { Text("Clip Studio Editor", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isExporting) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    Button(
                        onClick = { onExport(state, editableCues) },
                        enabled = !isExporting && state.sourceUriString.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Text(if (isExporting) "Exporting..." else "Save & Export")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (statusMessage.isNotBlank()) {
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color(0xFF4F46E5),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
                )
            }

            // 9:16 Live Preview
            Box(
                modifier = Modifier.fillMaxWidth().height(232.dp).background(Color(0xFF0F172A)),
                contentAlignment = Alignment.Center
            ) {
                val previewBg = when (state.layoutMode) {
                    CanvasLayoutMode.FILL_BG -> Color(state.fillBgColorHex)
                    CanvasLayoutMode.BLUR_BG -> Color(0xFF334155)
                    else -> Color.Black
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .width(previewW)
                        .height(previewH)
                        .clip(RoundedCornerShape(12.dp))
                        .background(previewBg)
                        .border(1.dp, Color(0xFF64748B), RoundedCornerShape(12.dp))
                ) {
                    val boxW = constraints.maxWidth.toFloat()
                    val boxH = constraints.maxHeight.toFloat()

                    if (state.sourceUriString.isNotBlank()) {
                        if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT) {
                            Column(Modifier.fillMaxSize()) {
                                AndroidView(
                                    factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                                        player = blurBgPlayer
                                        useController = false
                                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } },
                                    update = { view ->
                                        if (view.player !== blurBgPlayer) view.player = blurBgPlayer
                                        view.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    },
                                    modifier = Modifier.fillMaxWidth().weight(state.gamingTopSplitRatio.coerceIn(0.25f, 0.55f))
                                )
                                AndroidView(
                                    factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                                        player = exoPlayer
                                        useController = false
                                        resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } },
                                    update = { view ->
                                        if (view.player !== exoPlayer) view.player = exoPlayer
                                        view.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    },
                                    modifier = Modifier.fillMaxWidth().weight(1f - state.gamingTopSplitRatio.coerceIn(0.25f, 0.55f))
                                )
                            }
                        } else if (state.layoutMode == CanvasLayoutMode.BLUR_BG) {
                            // Full-bleed same-clip background, blurred; sharp original is
                            // composited above it in FIT mode so it stays fully visible.
                            AndroidView(
                                factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                                    player = blurBgPlayer
                                    useController = false
                                    resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                } },
                                update = { view ->
                                    if (view.player !== blurBgPlayer) view.player = blurBgPlayer
                                    view.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                        if (state.blurRadius <= 0f) {
                                            view.videoSurfaceView?.setRenderEffect(null)
                                        } else {
                                            val radiusPx = state.blurRadius.coerceIn(0f, 25f) * 1.7f
                                            view.videoSurfaceView?.setRenderEffect(
                                                RenderEffect.createBlurEffect(radiusPx, radiusPx, Shader.TileMode.CLAMP)
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                            AndroidView(
                                factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                                    player = exoPlayer
                                    useController = false
                                    resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                                } },
                                update = { view ->
                                    if (view.player !== exoPlayer) view.player = exoPlayer
                                    view.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) view.videoSurfaceView?.setRenderEffect(null)
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            AndroidView(
                                factory = { ctx -> PlayerView(ctx).apply {
                                    player = exoPlayer
                                    useController = false
                                    resizeMode = if (state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK) {
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                } },
                                update = { view ->
                                    if (view.player !== exoPlayer) view.player = exoPlayer
                                    view.resizeMode = if (state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK) {
                                        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    val filterTint = when (state.filterPreset) {
                        VideoFilterPreset.NORMAL -> Color.Transparent
                        VideoFilterPreset.VIBRANT_POP -> Color(0x18F59E0B)
                        VideoFilterPreset.WARM_GOLDEN -> Color(0x28F97316)
                        VideoFilterPreset.COOL_CYBER -> Color(0x2806B6D4)
                        VideoFilterPreset.DRAMATIC_BW -> Color(0x55111827)
                        VideoFilterPreset.CRISP_BRIGHT -> Color(0x1EFFFFFF)
                    }
                    if (filterTint != Color.Transparent) {
                        Box(Modifier.fillMaxSize().background(filterTint))
                    }

                    if (state.hookBannerEnabled && state.hookText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        ((state.hookPosX - 0.5f) * boxW).roundToInt(),
                                        (state.hookPosY * boxH).roundToInt()
                                    )
                                }
                                .align(Alignment.TopCenter)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        state = state.copy(
                                            hookPosX = (state.hookPosX + dragAmount.x / boxW).coerceIn(0.15f, 0.85f),
                                            hookPosY = (state.hookPosY + dragAmount.y / boxH).coerceIn(0.08f, 0.85f)
                                        )
                                    }
                                }
                                .then(if (state.showHookBackground) Modifier.background(Color(state.hookBgColorHex), RoundedCornerShape(5.dp)) else Modifier)
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = state.hookText,
                                color = Color(state.hookTextColorHex),
                                fontFamily = hookFontFamily,
                                fontSize = (9f * state.hookScale).sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (state.badgeEnabled && state.badgeText.isNotBlank()) {
                        Box(
                            modifier = Modifier
                                .offset {
                                    IntOffset(
                                        ((state.badgePosX - 0.5f) * boxW).roundToInt(),
                                        ((state.badgePosY - 0.24f) * boxH).roundToInt()
                                    )
                                }
                                .align(Alignment.TopCenter)
                                .padding(top = 38.dp)
                                .pointerInput(Unit) {
                                    detectDragGestures { change, dragAmount ->
                                        change.consume()
                                        state = state.copy(
                                            badgePosX = (state.badgePosX + dragAmount.x / boxW).coerceIn(0.15f, 0.85f),
                                            badgePosY = (state.badgePosY + dragAmount.y / boxH).coerceIn(0.08f, 0.88f)
                                        )
                                    }
                                }
                                .background(Color(state.badgeColorHex), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = state.badgeText,
                                color = Color.White,
                                fontFamily = hookFontFamily,
                                fontSize = (8f * state.badgeScale).sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    if (state.captionsEnabled && editableCues.isNotEmpty()) {
                        val activeIdx = CaptionCueTiming.activeIndex(editableCues, currentPosMs * 1000L)
                        // Empty during pauses and before/after speech. Never default to word 0.
                        if (activeIdx >= 0) {
                            val sliceStart = CaptionCueTiming.visibleStartIndex(
                                editableCues,
                                activeIdx,
                                oneByOne = state.captionAnimation == CaptionAnimation.ONE_BY_ONE
                            )
                            val sliceEnd = activeIdx + 1 // do not show words that have not started
                            val captionAnnotated = buildAnnotatedString {
                                for (i in sliceStart until sliceEnd) {
                                    val w = if (state.forceUppercase) editableCues[i].word.uppercase() else editableCues[i].word
                                    withStyle(SpanStyle(color = if (i == activeIdx) Color(state.activeWordColorHex) else Color(state.inactiveWordColorHex))) {
                                        append(if (i == sliceStart) w else " $w")
                                    }
                                }
                            }
                            Text(
                                text = captionAnnotated,
                                fontFamily = captionFontFamily,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = (10f * state.captionScale).sp,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = maxHeight * state.captionPosY.coerceIn(0.14f, 0.82f), start = 4.dp, end = 4.dp)
                                    .then(if (state.showCaptionBackground) Modifier.background(Color(state.captionBgColorHex), RoundedCornerShape(5.dp)) else Modifier)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            // Transport Bar with Play/Pause, -0.5s/+0.5s, and [In] / [Out] Playhead Trim buttons
            val relSec = ((currentPosMs - state.startMs).coerceAtLeast(0L)) / 1000f
            val clipLenSec = ((state.endMs - state.startMs).coerceAtLeast(0L)) / 1000f
            Row(
                modifier = Modifier.fillMaxWidth().background(Color(0xFF1E293B)).padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        if (exoPlayer.isPlaying) { exoPlayer.pause(); blurBgPlayer.pause(); isPlaying = false } else { exoPlayer.play(); blurBgPlayer.play(); isPlaying = true }
                    }) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause", tint = Color.White)
                    }
                    TextButton(onClick = { val p = (currentPosMs - 500L).coerceAtLeast(state.startMs); exoPlayer.seekTo(p); blurBgPlayer.seekTo(p) }) { Text("-0.5s", color = Color.White) }
                    TextButton(onClick = { val p = (currentPosMs + 500L).coerceAtMost(state.endMs); exoPlayer.seekTo(p); blurBgPlayer.seekTo(p) }) { Text("+0.5s", color = Color.White) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${"%.1f".format(relSec)}/${"%.1f".format(clipLenSec)}s", color = Color(0xFFCBD5E1), style = MaterialTheme.typography.labelSmall)
                    TextButton(onClick = {
                        val v = currentPosMs.coerceIn(state.windowMinMs, (state.endMs - 1000L).coerceAtLeast(state.windowMinMs))
                        state = state.copy(startMs = v)
                    }) { Text("[In", color = Color(0xFF38BDF8), fontWeight = FontWeight.Bold) }
                    TextButton(onClick = {
                        val v = currentPosMs.coerceIn((state.startMs + 1000L).coerceAtMost(state.windowMaxMs), state.windowMaxMs)
                        state = state.copy(endMs = v)
                    }) { Text("Out]", color = Color(0xFF4ADE80), fontWeight = FontWeight.Bold) }
                }
            }

            // Visual Green Waveform + Orange Word-Block Timeline Scrubber
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .background(Color(0xFF0F172A))
                    .pointerInput(state.startMs, state.endMs) {
                        detectDragGestures { change, _ ->
                            change.consume()
                            val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                            val targetMs = state.startMs + ((state.endMs - state.startMs) * frac).toLong()
                            exoPlayer.seekTo(targetMs)
                            blurBgPlayer.seekTo(targetMs)
                        }
                    }
            ) {
                val w = size.width
                val h = size.height
                val barCount = 64
                val barW = w / barCount
                for (i in 0 until barCount) {
                    val amp = 0.25f + 0.65f * kotlin.math.abs(kotlin.math.sin(i * 0.65f + 0.3f))
                    val bh = (h * 0.48f) * amp
                    drawLine(
                        color = Color(0xFF34D399),
                        start = Offset(i * barW + barW / 2f, h * 0.28f - bh / 2f),
                        end = Offset(i * barW + barW / 2f, h * 0.28f + bh / 2f),
                        strokeWidth = 2.5f
                    )
                }
                // Orange synced word cue blocks
                val spanUs = ((state.endMs - state.startMs).coerceAtLeast(1000L)) * 1000L
                val startUs = state.startMs * 1000L
                editableCues.filter { it.startUs in startUs..(state.endMs * 1000L) }.take(40).forEach { c ->
                    val x0 = ((c.startUs - startUs).toFloat() / spanUs) * w
                    val bw = (((c.endUs - c.startUs).toFloat() / spanUs) * w).coerceAtLeast(8f)
                    drawRoundRect(
                        color = Color(0xFFF59E0B),
                        topLeft = Offset(x0, h * 0.60f),
                        size = Size(bw.coerceAtMost(w - x0), h * 0.28f),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
                // Live Playhead
                val playFrac = ((currentPosMs - state.startMs).toFloat() / (state.endMs - state.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                val px = playFrac * w
                drawLine(color = Color.White, start = Offset(px, 0f), end = Offset(px, h), strokeWidth = 3f)
            }

            ScrollableTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(selected = selectedTab == index, onClick = { selectedTab = index }, text = { Text(title) })
                }
            }

            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    0 -> { // Trim & Speed (locked to clip range + Quick Duration Presets)
                        val minF = state.windowMinMs.toFloat()
                        val maxF = state.windowMaxMs.toFloat().coerceAtLeast(minF + 1000f)
                        Text("Active Range: ${"%.1f".format((state.startMs - state.windowMinMs) / 1000f)}s - ${"%.1f".format((state.endMs - state.windowMinMs) / 1000f)}s (${"%.1f".format(clipLenSec)}s)", fontWeight = FontWeight.SemiBold)
                        if (state.motionKeyframes.isNotEmpty()) {
                            Text("Auto motion keyframes: ${state.motionKeyframes.size} · punch-in / shake cues are applied on export", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
                        }
                        state.hookMarkerMs?.let { hookMs ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("AI hook marker: ${"%.1f".format(hookMs / 1000f)}s", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                TextButton(onClick = {
                                    val target = hookMs.coerceIn(state.startMs, state.endMs)
                                    currentPosMs = target
                                    exoPlayer.seekTo(target)
                                    blurBgPlayer.seekTo(target)
                                }) { Text("Jump to hook") }
                            }
                        }
                        Slider(
                            value = state.startMs.toFloat().coerceIn(minF, maxF),
                            onValueChange = {
                                val v = it.toLong().coerceIn(state.windowMinMs, (state.endMs - 1000L).coerceAtLeast(state.windowMinMs))
                                state = state.copy(startMs = v)
                                exoPlayer.seekTo(v)
                                blurBgPlayer.seekTo(v)
                            },
                            valueRange = minF..maxF
                        )
                        Slider(
                            value = state.endMs.toFloat().coerceIn(minF, maxF),
                            onValueChange = {
                                val v = it.toLong().coerceIn((state.startMs + 1000L).coerceAtMost(state.windowMaxMs), state.windowMaxMs)
                                state = state.copy(endMs = v)
                            },
                            valueRange = minF..maxF
                        )
                        Text("Quick Duration Presets", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(5, 10, 15, 20, 0).forEach { sec ->
                                val label = if (sec == 0) "Full" else "${sec}s"
                                OutlinedButton(
                                    onClick = {
                                        val newEnd = if (sec == 0) state.windowMaxMs else (state.startMs + sec * 1000L).coerceAtMost(state.windowMaxMs)
                                        state = state.copy(endMs = newEnd.coerceAtLeast(state.startMs + 1000L))
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    modifier = Modifier.weight(1f)
                                ) { Text(label, style = MaterialTheme.typography.labelSmall) }
                            }
                        }
                        Text("Playback Tempo / Speed", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0.75f, 1.0f, 1.25f, 1.5f).forEach { spd ->
                                FilterChip(selected = state.playbackSpeed == spd, onClick = { state = state.copy(playbackSpeed = spd) }, label = { Text("${spd}x") })
                            }
                        }
                    }
                    1 -> { // Layout
                        Text("9:16 Canvas Layout Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CanvasLayoutMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.layoutMode == mode,
                                    onClick = {
                                        state = state.copy(layoutMode = mode)
                                        if (mode == CanvasLayoutMode.GAMING_SPLIT) showGamingDialog = true
                                    },
                                    label = { Text(mode.label) }
                                )
                            }
                        }
                        if (state.layoutMode == CanvasLayoutMode.BLUR_BG) {
                            Text("Background Blur Intensity: ${state.blurRadius.toInt()}", style = MaterialTheme.typography.titleSmall)
                            Slider(value = state.blurRadius.coerceIn(0f, 25f), onValueChange = { state = state.copy(blurRadius = it) }, valueRange = 0f..25f)
                        }
                        if (state.layoutMode == CanvasLayoutMode.FILL_BG) {
                            Text("Top & Bottom Fill Color", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                listOf(0xFF000000L, 0xFF0F172AL, 0xFF1E1B4BL, 0xFF7F1D1DL, 0xFF3B0764L, 0xFFFFFFFFL).forEach { hex ->
                                    Box(
                                        modifier = Modifier.size(36.dp).clip(CircleShape).background(Color(hex))
                                            .border(if (state.fillBgColorHex == hex) 3.dp else 1.dp, if (state.fillBgColorHex == hex) Color(0xFF4F46E5) else Color.Gray, CircleShape)
                                            .clickable { state = state.copy(fillBgColorHex = hex) }
                                    )
                                }
                            }
                        }
                        if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT) {
                            OutlinedButton(onClick = { showGamingDialog = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Adjust Streamer Cam (${state.facecamCorner.label}) & Split")
                            }
                        }
                        Text("Export Quality", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExportResolution.entries.forEach { res ->
                                FilterChip(selected = state.resolution == res, onClick = { state = state.copy(resolution = res) }, label = { Text(res.label) })
                            }
                        }
                    }
                    2 -> { // Hook Banner + 5 Banner Color Themes
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Viral Hook Header (Drag in Preview)")
                            Switch(checked = state.hookBannerEnabled, onCheckedChange = { state = state.copy(hookBannerEnabled = it) })
                        }
                        OutlinedTextField(value = state.hookText, onValueChange = { state = state.copy(hookText = it) }, label = { Text("Hook Headline") }, modifier = Modifier.fillMaxWidth())
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Show background behind hook text")
                            Switch(checked = state.showHookBackground, onCheckedChange = { state = state.copy(showHookBackground = it) })
                        }
                        Text("Banner Color Theme", style = MaterialTheme.typography.titleSmall)
                        val hookThemes = listOf(
                            Triple("Dark Slate", 0xFF141414L, 0xFFFACC15L),
                            Triple("Crimson Alert", 0xFFB91C1CL, 0xFFFFFFFFL),
                            Triple("Neon Cyber", 0xFF1E1B4BL, 0xFF22D3EEL),
                            Triple("Golden Sunset", 0xFFD97706L, 0xFF111827L),
                            Triple("Minimal Black", 0xFF000000L, 0xFFFFFFFFL)
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            hookThemes.forEach { (name, bg, fg) ->
                                FilterChip(
                                    selected = state.hookBgColorHex == bg && state.hookTextColorHex == fg,
                                    onClick = { state = state.copy(hookBgColorHex = bg, hookTextColorHex = fg) },
                                    label = { Text(name) }
                                )
                            }
                        }
                        Text("Hook Vertical Position: ${(state.hookPosY * 100).toInt()}%")
                        Slider(value = state.hookPosY.coerceIn(0.08f, 0.85f), onValueChange = { state = state.copy(hookPosY = it.coerceIn(0.08f, 0.85f)) }, valueRange = 0.08f..0.85f)
                        Text("Hook Size: ${"%.1f".format(state.hookScale)}x")
                        Slider(value = state.hookScale, onValueChange = { state = state.copy(hookScale = it) }, valueRange = 0.7f..1.6f)
                        Text("Hook Font Family", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionFont.entries.forEach { font ->
                                FilterChip(selected = state.hookFont == font, onClick = { state = state.copy(hookFont = font) }, label = { Text(font.label) })
                            }
                        }
                    }
                    3 -> { // Captions + Color Presets + Manual Paragraph / Cue List Editor
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Dynamic Video Subtitles")
                            Switch(checked = state.captionsEnabled, onCheckedChange = { state = state.copy(captionsEnabled = it) })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Force UPPERCASE Font")
                            Switch(checked = state.forceUppercase, onCheckedChange = { state = state.copy(forceUppercase = it) })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Caption Background Pill (Optional)")
                            Switch(checked = state.showCaptionBackground, onCheckedChange = { state = state.copy(showCaptionBackground = it) })
                        }
                        Button(
                            onClick = { onTranscribe(state) },
                            enabled = !isTranscribing && state.sourceUriString.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isTranscribing) "Transcribing..." else "Re-Transcribe Clip Audio (Sherpa-ONNX)")
                        }
                        Text("Color Preset", style = MaterialTheme.typography.titleSmall)
                        val captionPresets = listOf(
                            "Viral Yellow" to 0xFFFACC15L,
                            "Neon Cyan" to 0xFF22D3EEL,
                            "Modern Clean" to 0xFFFFFFFFL,
                            "High Energy Lime" to 0xFF4ADE80L,
                            "Sunset Amber" to 0xFFFB923CL
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            captionPresets.forEach { (label, hex) ->
                                FilterChip(
                                    selected = state.activeWordColorHex == hex,
                                    onClick = { state = state.copy(activeWordColorHex = hex) },
                                    label = { Text(label) }
                                )
                            }
                        }
                        Text("Caption Vertical Position: ${(state.captionPosY * 100).toInt()}%")
                        Slider(value = state.captionPosY.coerceIn(0.14f, 0.82f), onValueChange = { state = state.copy(captionPosY = it.coerceIn(0.14f, 0.82f)) }, valueRange = 0.14f..0.82f)
                        Text("Caption Size: ${"%.1f".format(state.captionScale)}x")
                        Slider(value = state.captionScale, onValueChange = { state = state.copy(captionScale = it) }, valueRange = 0.7f..1.5f)
                        Text("Caption Font Family", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionFont.entries.forEach { font ->
                                FilterChip(selected = state.captionFont == font, onClick = { state = state.copy(captionFont = font) }, label = { Text(font.label) })
                            }
                        }

                        Text("Caption Animation", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionAnimation.entries.forEach { anim ->
                                FilterChip(
                                    selected = state.captionAnimation == anim,
                                    onClick = { state = state.copy(captionAnimation = anim) },
                                    label = { Text(anim.label) }
                                )
                            }
                        }

                        // Manual Caption Editor (Paragraph vs Cue List)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Edit Captions (${editableCues.size} words)", fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(selected = isParagraphMode, onClick = { isParagraphMode = true }, label = { Text("Paragraph") })
                                FilterChip(selected = !isParagraphMode, onClick = { isParagraphMode = false }, label = { Text("Cue List") })
                            }
                        }
                        if (isParagraphMode) {
                            OutlinedTextField(
                                value = paragraphText,
                                onValueChange = { paragraphText = it },
                                label = { Text("Edit full caption text") },
                                modifier = Modifier.fillMaxWidth().height(110.dp)
                            )
                            OutlinedButton(
                                onClick = {
                                    val words = paragraphText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                                    if (words.isNotEmpty()) {
                                        val durUs = ((state.endMs - state.startMs).coerceAtLeast(1000L)) * 1000L
                                        val perUs = (durUs / words.size).coerceAtLeast(150_000L)
                                        val baseUs = state.startMs * 1000L
                                        editableCues = words.mapIndexed { i, w ->
                                            WordCue(w, baseUs + i * perUs, baseUs + (i + 1) * perUs)
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Apply Paragraph Changes") }
                        } else {
                            editableCues.take(20).forEachIndexed { idx, cue ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("${"%.1f".format(cue.startUs / 1_000_000f)}s", style = MaterialTheme.typography.labelSmall)
                                    OutlinedTextField(
                                        value = cue.word,
                                        onValueChange = { newWord ->
                                            val updated = editableCues.toMutableList()
                                            updated[idx] = cue.copy(word = newWord)
                                            editableCues = updated
                                            paragraphText = updated.joinToString(" ") { it.word }
                                        },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                    4 -> { // Overlays: Badge Color Themes + Position Presets + Drag
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Stickers & Floating Badges")
                            Switch(checked = state.badgeEnabled, onCheckedChange = { state = state.copy(badgeEnabled = it) })
                        }
                        OutlinedTextField(value = state.badgeText, onValueChange = { state = state.copy(badgeText = it) }, label = { Text("Badge Text") }, modifier = Modifier.fillMaxWidth())
                        Text("Badge Color Theme", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Fire Red" to 0xFFEF4444L, "Golden Star" to 0xFFD97706L, "Neon Cyber" to 0xFF06B6D4L, "Electric Lime" to 0xFF16A34AL).forEach { (name, hex) ->
                                FilterChip(selected = state.badgeColorHex == hex, onClick = { state = state.copy(badgeColorHex = hex) }, label = { Text(name) })
                            }
                        }
                        Text("Screen Position", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                Triple("Top Left", 0.22f, 0.20f),
                                Triple("Top Right", 0.78f, 0.20f),
                                Triple("Center", 0.50f, 0.50f),
                                Triple("Bottom Left", 0.22f, 0.80f),
                                Triple("Bottom Right", 0.78f, 0.80f)
                            ).forEach { (posName, px, py) ->
                                AssistChip(onClick = { state = state.copy(badgePosX = px, badgePosY = py) }, label = { Text(posName) })
                            }
                        }
                        Text("Badge Scale: ${"%.1f".format(state.badgeScale)}x")
                        Slider(value = state.badgeScale, onValueChange = { state = state.copy(badgeScale = it) }, valueRange = 0.7f..1.6f)
                    }
                    5 -> { // Filters
                        Text("Color Grading & Visual Filters", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        VideoFilterPreset.entries.forEach { f ->
                            Card(
                                onClick = { state = state.copy(filterPreset = f) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = if (state.filterPreset == f) Color(0xFFEDE9FE) else Color(0xFFF1F5F9))
                            ) {
                                Text(f.label, modifier = Modifier.padding(14.dp), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}
