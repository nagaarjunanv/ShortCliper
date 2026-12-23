package com.digiclips.pro.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.RenderEffect
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.view.LayoutInflater
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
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
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.digiclips.pro.R
import com.digiclips.pro.ai.CaptionCueTiming
import com.digiclips.pro.editor.*
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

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
    val sc = StudioTheme.colors
    val context = LocalContext.current
    val brandRepo = remember { BrandKitRepository(context) }
    var brandPresets by remember { mutableStateOf(brandRepo.loadAllPresets()) }

    var state by remember(initialState) { mutableStateOf(initialState) }
    var editableCues by remember(cues) { mutableStateOf(cues) }
    var paragraphText by remember(cues) { mutableStateOf(cues.joinToString(" ") { it.word }) }
    var isParagraphMode by remember { mutableStateOf(true) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showGamingDialog by remember { mutableStateOf(false) }
    val tabs = listOf("Trim & Speed", "Keyframes", "Layout", "Hook", "Captions", "Brand", "Filters & FX")

    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            state = state.copy(brandLogoUriString = uri.toString())
        }
    }
    val logoBitmap = remember(state.brandLogoUriString) {
        if (state.brandLogoUriString.isBlank()) null
        else runCatching {
            context.contentResolver.openInputStream(Uri.parse(state.brandLogoUriString))?.use {
                BitmapFactory.decodeStream(it)?.asImageBitmap()
            }
        }.getOrNull()
    }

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
    val blurBgPlayer = remember(state.sourceUriString) {
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            if (state.sourceUriString.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(state.sourceUriString)))
                prepare()
                seekTo(state.startMs)
                playWhenReady = false
            }
        }
    }
    // Keep export preview on separate players: two PlayerViews sharing one ExoPlayer
    // can steal the video surface from the editor when the dialog is dismissed.
    val exportPreviewPlayer = remember(state.sourceUriString) {
        ExoPlayer.Builder(context).build().apply {
            if (state.sourceUriString.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(state.sourceUriString)))
            }
            playWhenReady = false
        }
    }
    val exportPreviewBlurPlayer = remember(state.sourceUriString) {
        ExoPlayer.Builder(context).build().apply {
            volume = 0f
            if (state.sourceUriString.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(state.sourceUriString)))
            }
            playWhenReady = false
        }
    }
    var editorWasPlayingBeforePreview by remember { mutableStateOf(false) }
    var editorPositionBeforePreview by remember { mutableLongStateOf(state.startMs) }
    var previewSessionActive by remember { mutableStateOf(false) }

    var isPlaying by remember { mutableStateOf(false) }
    var showExportPreview by remember { mutableStateOf(false) }
    var currentPosMs by remember { mutableLongStateOf(state.startMs) }
    var playerError by remember { mutableStateOf<String?>(null) }
    var isBuffering by remember { mutableStateOf(false) }

    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isNowPlaying: Boolean) {
                isPlaying = isNowPlaying
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playerError = error.errorCodeName
                isPlaying = false
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) playerError = null
            }
        }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    DisposableEffect(exoPlayer, blurBgPlayer) {
        onDispose {
            exoPlayer.release()
            blurBgPlayer.release()
        }
    }

    DisposableEffect(exportPreviewPlayer, exportPreviewBlurPlayer) {
        onDispose {
            exportPreviewPlayer.release()
            exportPreviewBlurPlayer.release()
        }
    }

    LaunchedEffect(showExportPreview, showGamingDialog, exportPreviewPlayer, exportPreviewBlurPlayer) {
        if (showExportPreview || showGamingDialog) {
            previewSessionActive = true
            editorPositionBeforePreview = exoPlayer.currentPosition
                .coerceIn(state.startMs, state.endMs.coerceAtLeast(state.startMs))
            editorWasPlayingBeforePreview = exoPlayer.isPlaying || exoPlayer.playWhenReady
            exoPlayer.pause()
            blurBgPlayer.pause()
            exportPreviewPlayer.setPlaybackSpeed(state.playbackSpeed)
            exportPreviewBlurPlayer.setPlaybackSpeed(state.playbackSpeed)
            if (exportPreviewPlayer.playbackState == Player.STATE_IDLE) exportPreviewPlayer.prepare()
            exportPreviewPlayer.seekTo(editorPositionBeforePreview)
            val needsSecondary = showExportPreview && (
                state.layoutMode == CanvasLayoutMode.BLUR_BG ||
                state.layoutMode == CanvasLayoutMode.GAMING_SPLIT ||
                state.layoutMode == CanvasLayoutMode.DUAL_PIP
            )
            if (needsSecondary) {
                if (exportPreviewBlurPlayer.playbackState == Player.STATE_IDLE) exportPreviewBlurPlayer.prepare()
                exportPreviewBlurPlayer.seekTo(editorPositionBeforePreview)
            }
            exportPreviewPlayer.playWhenReady = editorWasPlayingBeforePreview
            exportPreviewBlurPlayer.playWhenReady = needsSecondary && editorWasPlayingBeforePreview
        } else if (previewSessionActive) {
            previewSessionActive = false
            // Continue the editor from the exact point reached in Export Preview, not
            // the stale position from when the dialog was opened.
            val previewPosition = if (exportPreviewPlayer.playbackState == Player.STATE_READY) {
                exportPreviewPlayer.currentPosition
            } else editorPositionBeforePreview
            val restorePosition = previewPosition.coerceIn(state.startMs, state.endMs.coerceAtLeast(state.startMs))
            exportPreviewPlayer.pause()
            exportPreviewBlurPlayer.pause()
            exportPreviewPlayer.stop()
            exportPreviewBlurPlayer.stop()
            exoPlayer.seekTo(restorePosition)
            blurBgPlayer.seekTo(restorePosition)
            if (editorWasPlayingBeforePreview) exoPlayer.play() else exoPlayer.pause()
        }
    }

    LaunchedEffect(showExportPreview, showGamingDialog, exportPreviewPlayer, exportPreviewBlurPlayer, state.layoutMode) {
        var lastModalSyncAtMs = 0L
        while (showExportPreview || showGamingDialog) {
            val needsSecondary = showExportPreview && (
                state.layoutMode == CanvasLayoutMode.BLUR_BG ||
                state.layoutMode == CanvasLayoutMode.GAMING_SPLIT ||
                state.layoutMode == CanvasLayoutMode.DUAL_PIP
            )
            if (needsSecondary && exportPreviewPlayer.isPlaying &&
                exportPreviewBlurPlayer.playbackState == Player.STATE_READY) {
                val driftMs = kotlin.math.abs(exportPreviewBlurPlayer.currentPosition - exportPreviewPlayer.currentPosition)
                val nowMs = System.currentTimeMillis()
                if (driftMs > 750L && nowMs - lastModalSyncAtMs >= 1_500L) {
                    exportPreviewBlurPlayer.seekTo(exportPreviewPlayer.currentPosition)
                    lastModalSyncAtMs = nowMs
                }
            }
            delay(250L)
        }
    }

    LaunchedEffect(exoPlayer, blurBgPlayer, state.startMs, state.endMs, state.playbackSpeed, state.layoutMode) {
        exoPlayer.setPlaybackSpeed(state.playbackSpeed)
        blurBgPlayer.setPlaybackSpeed(state.playbackSpeed)
        blurBgPlayer.volume = 0f
        var lastSecondarySyncAtMs = 0L
        while (true) {
            val needsSecondPreview = state.layoutMode == CanvasLayoutMode.BLUR_BG ||
                state.layoutMode == CanvasLayoutMode.GAMING_SPLIT ||
                state.layoutMode == CanvasLayoutMode.DUAL_PIP

            // Do not enforce trim bounds until Media3 has a valid timeline. Seeking every
            // polling tick while BUFFERING/IDLE can continually restart preparation.
            if (exoPlayer.playbackState == Player.STATE_READY) {
                currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                when {
                    currentPosMs >= state.endMs -> {
                        val resume = exoPlayer.playWhenReady
                        exoPlayer.seekTo(state.startMs)
                        if (resume) exoPlayer.play()
                    }
                    currentPosMs < state.startMs -> exoPlayer.seekTo(state.startMs)
                }
            }

            if (!needsSecondPreview || !exoPlayer.isPlaying) {
                if (blurBgPlayer.isPlaying) blurBgPlayer.pause()
            } else if (blurBgPlayer.playbackState == Player.STATE_READY) {
                val primaryPosition = exoPlayer.currentPosition
                val driftMs = kotlin.math.abs(blurBgPlayer.currentPosition - primaryPosition)
                val nowMs = System.currentTimeMillis()
                // Frequent corrective seeks fight decoder clocks and create visible preview stutter.
                // Let both players run; correct only substantial drift and throttle corrections.
                if (driftMs > 750L && nowMs - lastSecondarySyncAtMs >= 1_500L) {
                    blurBgPlayer.seekTo(primaryPosition)
                    lastSecondarySyncAtMs = nowMs
                }
                if (!blurBgPlayer.isPlaying) blurBgPlayer.play()
            }
            delay(250L)
        }
    }

    if (showGamingDialog) {
        var drawHumanMode by remember { mutableStateOf(true) }
        var draftHuman by remember { mutableStateOf(state.gamingHumanRect) }
        var draftGame by remember { mutableStateOf(state.gamingGameRect) }
        var draftHumanOnTop by remember { mutableStateOf(state.gamingHumanOnTop) }
        var draftSplit by remember { mutableStateOf(state.gamingTopSplitRatio) }

        AlertDialog(
            onDismissRequest = { showGamingDialog = false },
            containerColor = sc.surface,
            title = {
                Column {
                    Text("Gaming Split Cropper (16:9)", color = sc.textPrimary, fontWeight = FontWeight.Bold)
                    Text("Drag or resize Human Facecam & Game areas", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = drawHumanMode,
                            onClick = { drawHumanMode = true },
                            label = { Text("1. Draw Human Cam", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !drawHumanMode,
                            onClick = { drawHumanMode = false },
                            label = { Text("2. Draw Game Area", fontSize = 11.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    // Interactive 16:9 Video Frame with HUMAN (Cyan) & GAME (Green) boxes
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.Black)
                            .border(1.dp, sc.border, RoundedCornerShape(10.dp))
                    ) {
                        val boxW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                        val boxH = constraints.maxHeight.toFloat().coerceAtLeast(1f)

                        AndroidView(
                            factory = { ctx -> texturePlayerView(ctx).apply { useController = false; player = exportPreviewPlayer } },
                            update = { if (it.player !== exportPreviewPlayer) it.player = exportPreviewPlayer },
                            modifier = Modifier.fillMaxSize()
                        )

                        @Composable
                        fun CropBoxOverlay(
                            label: String,
                            rect: NormalizedCropRect,
                            boxColor: Color,
                            active: Boolean,
                            onUpdate: (NormalizedCropRect) -> Unit
                        ) {
                            val latestRect by rememberUpdatedState(rect)
                            val handles = listOf(
                                CropResizeHandle.TOP_LEFT to Alignment.TopStart,
                                CropResizeHandle.TOP to Alignment.TopCenter,
                                CropResizeHandle.TOP_RIGHT to Alignment.TopEnd,
                                CropResizeHandle.LEFT to Alignment.CenterStart,
                                CropResizeHandle.RIGHT to Alignment.CenterEnd,
                                CropResizeHandle.BOTTOM_LEFT to Alignment.BottomStart,
                                CropResizeHandle.BOTTOM to Alignment.BottomCenter,
                                CropResizeHandle.BOTTOM_RIGHT to Alignment.BottomEnd
                            )
                            val leftPx = (rect.left * boxW).roundToInt()
                            val topPx = (rect.top * boxH).roundToInt()
                            val wDp = with(androidx.compose.ui.platform.LocalDensity.current) { ((rect.right - rect.left) * boxW).toDp() }
                            val hDp = with(androidx.compose.ui.platform.LocalDensity.current) { ((rect.bottom - rect.top) * boxH).toDp() }

                            Box(
                                modifier = Modifier
                                    .offset { IntOffset(leftPx, topPx) }
                                    .size(wDp, hDp)
                                    .background(boxColor.copy(alpha = if (active) 0.18f else 0.08f))
                                    .border(if (active) 2.dp else 1.5.dp, boxColor)
                                    .pointerInput(active, boxW, boxH) {
                                        if (!active) return@pointerInput
                                        var selectedHandle: CropResizeHandle? = null
                                        val edgeSlop = 24.dp.toPx()
                                        detectDragGestures(
                                            onDragStart = { down ->
                                                val nearLeft = down.x <= edgeSlop
                                                val nearRight = down.x >= size.width - edgeSlop
                                                val nearTop = down.y <= edgeSlop
                                                val nearBottom = down.y >= size.height - edgeSlop
                                                selectedHandle = when {
                                                    nearLeft && nearTop -> CropResizeHandle.TOP_LEFT
                                                    nearRight && nearTop -> CropResizeHandle.TOP_RIGHT
                                                    nearLeft && nearBottom -> CropResizeHandle.BOTTOM_LEFT
                                                    nearRight && nearBottom -> CropResizeHandle.BOTTOM_RIGHT
                                                    nearTop -> CropResizeHandle.TOP
                                                    nearBottom -> CropResizeHandle.BOTTOM
                                                    nearLeft -> CropResizeHandle.LEFT
                                                    nearRight -> CropResizeHandle.RIGHT
                                                    else -> null
                                                }
                                            },
                                            onDragEnd = { selectedHandle = null },
                                            onDragCancel = { selectedHandle = null }
                                        ) { change, drag ->
                                            change.consume()
                                            val latest = latestRect
                                            val dx = drag.x / boxW
                                            val dy = drag.y / boxH
                                            val handle = selectedHandle
                                            onUpdate(if (handle == null) CropRectEditor.move(latest, dx, dy)
                                                else CropRectEditor.resize(latest, handle, dx, dy))
                                        }
                                    }
                            ) {
                                Text(
                                    label,
                                    color = Color.Black,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.align(Alignment.TopStart).padding(3.dp)
                                        .background(boxColor, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                                if (active) {
                                    handles.forEach { (handle, alignment) ->
                                        Box(
                                            modifier = Modifier
                                                .align(alignment)
                                                .size(14.dp)
                                                .background(Color.White, CircleShape)
                                                .border(2.dp, boxColor, CircleShape)
                                                
                                        )
                                    }
                                }
                            }
                        }

                        CropBoxOverlay("GAME", draftGame, Color(0xFF22C55E), !drawHumanMode) { draftGame = it }
                        CropBoxOverlay("HUMAN", draftHuman, Color(0xFF06B6D4), drawHumanMode) { draftHuman = it }
                    }

                    // Quick Presets
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        AssistChip(onClick = { draftHuman = NormalizedCropRect(0.02f, 0.54f, 0.34f, 0.96f) }, label = { Text("Cam Bottom-Left", fontSize = 10.sp) })
                        AssistChip(onClick = { draftHuman = NormalizedCropRect(0.02f, 0.04f, 0.34f, 0.46f) }, label = { Text("Cam Top-Left", fontSize = 10.sp) })
                        AssistChip(onClick = { draftHuman = NormalizedCropRect(0.66f, 0.04f, 0.98f, 0.46f) }, label = { Text("Cam Top-Right", fontSize = 10.sp) })
                        AssistChip(onClick = { draftGame = NormalizedCropRect(0.18f, 0.02f, 0.88f, 0.98f) }, label = { Text("Center Game", fontSize = 10.sp) })
                    }

                    // Stack direction
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = draftHumanOnTop,
                            onClick = { draftHumanOnTop = true },
                            label = { Text("Human Top / Game Bottom", fontSize = 10.sp) },
                            modifier = Modifier.weight(1f)
                        )
                        FilterChip(
                            selected = !draftHumanOnTop,
                            onClick = { draftHumanOnTop = false },
                            label = { Text("Game Top / Human Bottom", fontSize = 10.sp) },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text(
                        "Top Box Height: ${(draftSplit * 100).toInt()}% | Bottom Box: ${100 - (draftSplit * 100).toInt()}%",
                        color = sc.textSecondary,
                        style = MaterialTheme.typography.labelSmall
                    )
                    Slider(value = draftSplit, onValueChange = { draftSplit = it }, valueRange = 0.25f..0.60f)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        state = state.copy(
                            gamingHumanRect = draftHuman,
                            gamingGameRect = draftGame,
                            gamingHumanOnTop = draftHumanOnTop,
                            gamingTopSplitRatio = draftSplit
                        )
                        showGamingDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = sc.accent, contentColor = Color.White)
                ) {
                    Text("Apply Gaming Layout", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showGamingDialog = false }) {
                    Text("Cancel", color = sc.textPrimary)
                }
            }
        )
    }

    // Compute live motion keyframe transform for preview parity
    val relClipMs = (currentPosMs - state.startMs).coerceAtLeast(0L).toFloat()
    val activeKf = state.motionKeyframes.lastOrNull {
        relClipMs >= it.timeMs && relClipMs <= it.timeMs + it.durationMs.coerceAtLeast(1L)
    }
    var kfScale = 1f
    var kfTx = 0f
    var kfTy = 0f
    if (activeKf != null) {
        val dur = activeKf.durationMs.coerceAtLeast(1L).toFloat()
        val p = ((relClipMs - activeKf.timeMs) / dur).coerceIn(0f, 1f)
        when (activeKf.type) {
            MotionKeyframeType.ZOOM_IN -> {
                val amt = activeKf.strength.coerceIn(0.02f, 0.25f)
                kfScale = 1f + amt * p
            }
            MotionKeyframeType.PUNCH_IN -> kfScale = 1f + activeKf.strength.coerceIn(0.02f, 0.22f) * (1f - p) * (1f - p)
            MotionKeyframeType.ZOOM_OUT -> {
                val amt = activeKf.strength.coerceIn(0.02f, 0.22f)
                kfScale = (1f + amt) - amt * p
            }
            MotionKeyframeType.SHAKE -> {
                val decay = 1f - p
                val phase = (relClipMs - activeKf.timeMs) * 0.075f
                val amp = activeKf.strength.coerceIn(0.002f, 0.02f) * 320f * decay
                kfScale = 1.035f
                kfTx = sin(phase.toDouble()).toFloat() * amp
                kfTy = cos(phase.toDouble() * 1.3).toFloat() * amp
            }
        }
    }

    val previewW = if (state.isVertical916) 132.dp else 220.dp
    val previewH = if (state.isVertical916) 220.dp else 124.dp

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = sc.bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = sc.surface, titleContentColor = sc.textPrimary),
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text("Clip Studio", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                        Text("Edit your moment", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, enabled = !isExporting) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = sc.textPrimary)
                    }
                },
                actions = {
                    OutlinedButton(
                        onClick = { showExportPreview = true },
                        enabled = !isExporting && state.sourceUriString.isNotBlank(),
                        border = BorderStroke(1.dp, sc.border),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = sc.textPrimary),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(end = 6.dp)
                    ) {
                        Text("Preview", fontWeight = FontWeight.SemiBold)
                    }
                    Button(
                        onClick = { onExport(state, editableCues) },
                        enabled = !isExporting && state.sourceUriString.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = sc.accent, contentColor = Color.White),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Text(if (isExporting) "Exporting..." else "Export", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            if (statusMessage.isNotBlank()) {
                Surface(
                    color = sc.accentSoft,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.labelMedium,
                        color = sc.textPrimary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        maxLines = 2
                    )
                }
            }

            // 9:16 Live Preview
            Box(
                modifier = Modifier.fillMaxWidth().height(232.dp).background(Color(0xFF060911)),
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
                        .border(1.dp, Color(0xFF475569), RoundedCornerShape(12.dp))
                ) {
                    val boxW = constraints.maxWidth.toFloat()
                    val boxH = constraints.maxHeight.toFloat()

                    // Video Layer with Live Motion Keyframes
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                scaleX = kfScale
                                scaleY = kfScale
                                translationX = kfTx
                                translationY = kfTy
                            }
                    ) {
                        if (state.sourceUriString.isNotBlank()) {
                            when (state.layoutMode) {
                                CanvasLayoutMode.GAMING_SPLIT -> {
                                    val topWeight = state.gamingTopSplitRatio.coerceIn(0.25f, 0.60f)
                                    Column(Modifier.fillMaxSize()) {
                                        if (state.gamingHumanOnTop) {
                                            GamingCropPreviewPlayer(blurBgPlayer, state.gamingHumanRect, Modifier.fillMaxWidth().weight(topWeight))
                                            GamingCropPreviewPlayer(exoPlayer, state.gamingGameRect, Modifier.fillMaxWidth().weight(1f - topWeight))
                                        } else {
                                            GamingCropPreviewPlayer(exoPlayer, state.gamingGameRect, Modifier.fillMaxWidth().weight(topWeight))
                                            GamingCropPreviewPlayer(blurBgPlayer, state.gamingHumanRect, Modifier.fillMaxWidth().weight(1f - topWeight))
                                        }
                                    }
                                }
                                CanvasLayoutMode.BLUR_BG -> {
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
                                }
                                CanvasLayoutMode.DUAL_PIP -> {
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
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    val pipAlign = when (state.pipCorner) {
                                        FacecamCorner.TOP_LEFT -> Alignment.TopStart
                                        FacecamCorner.TOP_RIGHT -> Alignment.TopEnd
                                        FacecamCorner.BOTTOM_LEFT -> Alignment.BottomStart
                                        FacecamCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                                    }
                                    val pipW = (132f * state.pipScale.coerceIn(0.22f, 0.46f)).dp
                                    Box(
                                        modifier = Modifier
                                            .align(pipAlign)
                                            .padding(8.dp)
                                            .width(pipW)
                                            .aspectRatio(0.85f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .border(1.5.dp, Color(0xFF818CF8), RoundedCornerShape(10.dp))
                                    ) {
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
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                }
                                else -> {
                                    val isZoom = state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK
                                    AndroidView(
                                        factory = { ctx -> texturePlayerView(ctx).apply {
                                            player = exoPlayer
                                            useController = false
                                            resizeMode = if (isZoom) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        } },
                                        update = { view ->
                                            if (view.player !== exoPlayer) view.player = exoPlayer
                                            view.resizeMode = if (isZoom) androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM else androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        },
                                        modifier = Modifier.fillMaxSize().then(
                                            if (state.layoutMode == CanvasLayoutMode.FACE_TRACK) Modifier.graphicsLayer {
                                                translationX = (0.5f - state.faceTrackCenterX.coerceIn(0.15f, 0.85f)) * size.width
                                            } else Modifier
                                        )
                                    )
                                }
                            }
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

                    // Watermark Preview
                    if (state.watermarkMode == WatermarkMode.TILED && state.watermarkText.isNotBlank()) {
                        Column(
                            modifier = Modifier.fillMaxSize().rotate(-25f).alpha(state.watermarkOpacity),
                            verticalArrangement = Arrangement.SpaceEvenly,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            repeat(4) { Text(state.watermarkText, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold) }
                        }
                    } else if (state.watermarkMode == WatermarkMode.CORNER && state.watermarkText.isNotBlank()) {
                        Text(
                            state.watermarkText,
                            color = Color.White,
                            fontSize = 7.sp,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp).alpha(state.watermarkOpacity)
                        )
                    }

                    // Brand Logo Preview
                    if (logoBitmap != null) {
                        val align = when (state.brandLogoCorner) {
                            FacecamCorner.TOP_LEFT -> Alignment.TopStart
                            FacecamCorner.TOP_RIGHT -> Alignment.TopEnd
                            FacecamCorner.BOTTOM_LEFT -> Alignment.BottomStart
                            FacecamCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                        }
                        val isCircleLogo = state.brandLogoShape == BrandLogoShape.CIRCLE
                        Image(
                            bitmap = logoBitmap,
                            contentDescription = "Brand Logo",
                            contentScale = if (isCircleLogo) ContentScale.Crop else ContentScale.Fit,
                            modifier = Modifier
                                .align(align)
                                .padding(6.dp)
                                .size((22 * state.brandLogoScale).dp)
                                .clip(if (isCircleLogo) CircleShape else RoundedCornerShape(3.dp))
                                .alpha(state.brandLogoOpacity)
                        )
                    }

                    // Brand Text Preview
                    if (state.brandText.isNotBlank()) {
                        Text(
                            state.brandText,
                            color = Color(state.brandTextColorHex),
                            fontSize = 7.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = (maxHeight * state.brandTextPosY.coerceIn(0.06f, 0.92f)))
                        )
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
                        if (activeIdx >= 0) {
                            val sliceStart = CaptionCueTiming.visibleStartIndex(
                                editableCues,
                                activeIdx,
                                oneByOne = state.captionAnimation == CaptionAnimation.ONE_BY_ONE
                            )
                            val sliceEnd = activeIdx + 1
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
                                    .padding(top = maxHeight * state.captionPosY.coerceIn(0.14f, 0.85f), start = 4.dp, end = 4.dp)
                                    .then(if (state.showCaptionBackground) Modifier.background(Color(state.captionBgColorHex), RoundedCornerShape(5.dp)) else Modifier)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }

            // Transport Bar
            val relSec = ((currentPosMs - state.startMs).coerceAtLeast(0L)) / 1000f
            val clipLenSec = ((state.endMs - state.startMs).coerceAtLeast(0L)) / 1000f
            Row(
                modifier = Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 8.dp, vertical = 4.dp),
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

            if (playerError != null) {
                Text("Preview playback failed: $playerError", color = sc.danger, style = MaterialTheme.typography.labelSmall)
            } else if (isBuffering) {
                Text("Buffering preview…", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
            }

            // Waveform + Word Cues + Motion Keyframe Markers
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .background(Color(0xFF090D16))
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
                    val amp = 0.25f + 0.65f * kotlin.math.abs(sin(i * 0.65f + 0.3f))
                    val bh = (h * 0.44f) * amp
                    drawLine(
                        color = Color(0xFF34D399),
                        start = Offset(i * barW + barW / 2f, h * 0.26f - bh / 2f),
                        end = Offset(i * barW + barW / 2f, h * 0.26f + bh / 2f),
                        strokeWidth = 2.5f
                    )
                }
                val spanMs = (state.endMs - state.startMs).coerceAtLeast(1000L)
                val spanUs = spanMs * 1000L
                val startUs = state.startMs * 1000L
                editableCues.filter { it.startUs in startUs..(state.endMs * 1000L) }.take(40).forEach { cue ->
                    val x0 = ((cue.startUs - startUs).toFloat() / spanUs) * w
                    val bw = (((cue.endUs - cue.startUs).toFloat() / spanUs) * w).coerceAtLeast(8f)
                    drawRoundRect(
                        color = Color(0xFFF59E0B),
                        topLeft = Offset(x0, h * 0.56f),
                        size = Size(bw.coerceAtMost(w - x0), h * 0.22f),
                        cornerRadius = CornerRadius(4f, 4f)
                    )
                }
                // Keyframe markers at bottom
                state.motionKeyframes.forEach { kf ->
                    val kx = ((kf.timeMs.toFloat() / spanMs.toFloat()).coerceIn(0f, 1f)) * w
                    drawCircle(color = Color(0xFFA78BFA), radius = 5.5f, center = Offset(kx, h * 0.88f))
                }
                val playFrac = ((currentPosMs - state.startMs).toFloat() / spanMs).coerceIn(0f, 1f)
                val px = playFrac * w
                drawLine(color = Color.White, start = Offset(px, 0f), end = Offset(px, h), strokeWidth = 3f)
            }

            ScrollableTabRow(
                selectedTabIndex = selectedTab,
                containerColor = sc.surface,
                contentColor = sc.accent,
                edgePadding = 12.dp
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        selectedContentColor = sc.accent,
                        unselectedContentColor = sc.textSecondary,
                        text = {
                            Text(
                                title,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    0 -> { // Trim & Speed
                        val timelineWindow = ClipTimelineWindow(state.windowMinMs, state.windowMaxMs)
                        val timelineDurationMs = timelineWindow.durationMs
                        val localStartMs = timelineWindow.toLocalMs(state.startMs)
                        val localEndMs = timelineWindow.toLocalMs(state.endMs)
                        val maxF = timelineDurationMs.toFloat().coerceAtLeast(1000f)
                        Text(
                            "Clip timeline  00:00 — ${formatTimelineTime(timelineDurationMs)}",
                            color = sc.textPrimary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            "Selected: ${formatTimelineTime(localStartMs)} — ${formatTimelineTime(localEndMs)}  (${"%.1f".format(clipLenSec)}s)",
                            color = sc.textSecondary,
                            style = MaterialTheme.typography.bodySmall
                        )
                        state.hookMarkerMs?.let { hookMs ->
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("AI hook marker: ${"%.1f".format(hookMs / 1000f)}s", style = MaterialTheme.typography.bodySmall, color = sc.accent)
                                TextButton(onClick = {
                                    val target = hookMs.coerceIn(state.startMs, state.endMs)
                                    currentPosMs = target
                                    exoPlayer.seekTo(target)
                                    blurBgPlayer.seekTo(target)
                                }) { Text("Jump to hook") }
                            }
                        }
                        Slider(
                            value = localStartMs.toFloat().coerceIn(0f, maxF),
                            onValueChange = { localMs ->
                                val sourceMs = timelineWindow.toSourceMs(localMs.toLong())
                                val v = sourceMs.coerceIn(state.windowMinMs, (state.endMs - 1000L).coerceAtLeast(state.windowMinMs))
                                state = state.copy(startMs = v)
                                exoPlayer.seekTo(v)
                                blurBgPlayer.seekTo(v)
                            },
                            valueRange = 0f..maxF
                        )
                        Slider(
                            value = localEndMs.toFloat().coerceIn(0f, maxF),
                            onValueChange = { localMs ->
                                val sourceMs = timelineWindow.toSourceMs(localMs.toLong())
                                val v = sourceMs.coerceIn((state.startMs + 1000L).coerceAtMost(state.windowMaxMs), state.windowMaxMs)
                                state = state.copy(endMs = v)
                            },
                            valueRange = 0f..maxF
                        )
                        Text("Quick Duration Presets", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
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
                                ) { Text(label, fontSize = 11.sp) }
                            }
                        }
                        Text("Playback Tempo / Speed", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                                FilterChip(selected = state.playbackSpeed == spd, onClick = { state = state.copy(playbackSpeed = spd) }, label = { Text("${spd}x") })
                            }
                        }
                    }
                    1 -> { // Motion Keyframes (Interactive + Live Preview Parity)
                        val atMs = (currentPosMs - state.startMs).coerceAtLeast(0L)
                        Text("Motion Keyframes (Live Preview + Export)", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Text("Add camera motion at playhead (${"%.1f".format(atMs / 1000f)}s):", color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            MotionKeyframeType.entries.forEach { kfType ->
                                Button(
                                    onClick = {
                                        val newKf = MotionKeyframe(
                                            timeMs = atMs,
                                            durationMs = if (kfType == MotionKeyframeType.SHAKE) 420L else 700L,
                                            type = kfType,
                                            strength = if (kfType == MotionKeyframeType.SHAKE) 0.014f else 0.12f
                                        )
                                        state = state.copy(motionKeyframes = (state.motionKeyframes + newKf).sortedBy { it.timeMs })
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = sc.accent),
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(3.dp))
                                    Text(kfType.label, fontSize = 11.sp)
                                }
                            }
                        }
                        if (state.motionKeyframes.isEmpty()) {
                            Text("No keyframes yet. Tap a button above to add one at the playhead.", color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                        } else {
                            state.motionKeyframes.forEachIndexed { idx, kf ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(sc.surfaceElevated)
                                        .clickable {
                                            val target = (state.startMs + kf.timeMs).coerceIn(state.startMs, state.endMs)
                                            exoPlayer.seekTo(target)
                                            blurBgPlayer.seekTo(target)
                                        }
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text("${kf.type.label} @ ${"%.1f".format(kf.timeMs / 1000f)}s", color = sc.textPrimary, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                        Text("Duration: ${kf.durationMs}ms · Strength: ${"%.2f".format(kf.strength)}", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                                    }
                                    IconButton(onClick = {
                                        state = state.copy(motionKeyframes = state.motionKeyframes.filterIndexed { i, _ -> i != idx })
                                    }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Delete, contentDescription = "Remove keyframe", tint = sc.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                    2 -> { // Layout (7 Editing Modes)
                        Text("Canvas Editing Modes (7 Modes)", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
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
                            Text("Background Blur Intensity: ${state.blurRadius.toInt()}", color = sc.textSecondary, style = MaterialTheme.typography.titleSmall)
                            Slider(value = state.blurRadius, onValueChange = { state = state.copy(blurRadius = it) }, valueRange = 0f..25f)
                        }
                        if (state.layoutMode == CanvasLayoutMode.FILL_BG) {
                            Text("Top & Bottom Fill Color", color = sc.textSecondary, style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                listOf(0xFF000000L, 0xFF1E1B4BL, 0xFF450A0AL, 0xFF064E3BL, 0xFFF1F5F9L).forEach { hex ->
                                    Surface(
                                        onClick = { state = state.copy(fillBgColorHex = hex) },
                                        shape = CircleShape,
                                        color = Color(hex),
                                        border = BorderStroke(if (state.fillBgColorHex == hex) 3.dp else 1.dp, sc.accent),
                                        modifier = Modifier.size(34.dp)
                                    ) {}
                                }
                            }
                        }
                        if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT) {
                            OutlinedButton(onClick = { showGamingDialog = true }) {
                                Text("Adjust Streamer Cam (${state.facecamCorner.label}) & Split")
                            }
                        }
                        if (state.layoutMode == CanvasLayoutMode.FACE_TRACK) {
                            Text("Face Track Horizontal Focus: ${(state.faceTrackCenterX * 100).toInt()}%", color = sc.textSecondary, style = MaterialTheme.typography.titleSmall)
                            Slider(value = state.faceTrackCenterX, onValueChange = { state = state.copy(faceTrackCenterX = it) }, valueRange = 0.15f..0.85f)
                        }
                        if (state.layoutMode == CanvasLayoutMode.DUAL_PIP) {
                            Text("PiP Window Corner", color = sc.textSecondary, style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FacecamCorner.entries.forEach { corner ->
                                    FilterChip(
                                        selected = state.pipCorner == corner,
                                        onClick = { state = state.copy(pipCorner = corner) },
                                        label = { Text(corner.label, fontSize = 11.sp) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Text("PiP Window Size: ${(state.pipScale * 100).toInt()}%", color = sc.textSecondary, style = MaterialTheme.typography.titleSmall)
                            Slider(value = state.pipScale, onValueChange = { state = state.copy(pipScale = it) }, valueRange = 0.22f..0.46f)
                        }
                        Text("Export Quality", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExportResolution.entries.forEach { res ->
                                FilterChip(selected = state.resolution == res, onClick = { state = state.copy(resolution = res) }, label = { Text(res.label) })
                            }
                        }
                    }
                    3 -> { // Hook Banner
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Viral Hook Header (Drag in Preview)", color = sc.textPrimary)
                            Switch(checked = state.hookBannerEnabled, onCheckedChange = { state = state.copy(hookBannerEnabled = it) })
                        }
                        OutlinedTextField(value = state.hookText, onValueChange = { state = state.copy(hookText = it) }, label = { Text("Hook Headline") }, modifier = Modifier.fillMaxWidth())
                        Text("Hook Variety (Auto-Matched to Video Vibe)", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            HookVariety.entries.forEach { variety ->
                                FilterChip(
                                    selected = state.hookVariety == variety,
                                    onClick = {
                                        state = state.copy(
                                            hookVariety = variety,
                                            hookTextColorHex = variety.defaultTextColorHex,
                                            hookBgColorHex = variety.defaultBgColorHex,
                                            showHookBackground = variety.defaultShowBg
                                        )
                                    },
                                    label = { Text(variety.label, fontSize = 11.sp) }
                                )
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Show background behind hook text", color = sc.textSecondary)
                            Switch(checked = state.showHookBackground, onCheckedChange = { state = state.copy(showHookBackground = it) })
                        }
                        Text("Banner Color Theme", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                Triple("Dark Gold", 0xFF141414L, 0xFFFACC15L),
                                Triple("Red White", 0xFFDC2626L, 0xFFFFFFFFL),
                                Triple("Indigo", 0xFF4F46E5L, 0xFFFFFFFFL),
                                Triple("White Black", 0xFFFFFFFFL, 0xFF0F172AL)
                            ).forEach { (name, bg, fg) ->
                                FilterChip(selected = state.hookBgColorHex == bg && state.hookTextColorHex == fg, onClick = {
                                    state = state.copy(hookBgColorHex = bg, hookTextColorHex = fg)
                                }, label = { Text(name) })
                            }
                        }
                        Text("Hook Vertical Position: ${(state.hookPosY * 100).toInt()}%", color = sc.textSecondary)
                        Slider(value = state.hookPosY, onValueChange = { state = state.copy(hookPosY = it) }, valueRange = 0.08f..0.85f)
                        Text("Hook Size: ${"%.1f".format(state.hookScale)}x", color = sc.textSecondary)
                        Slider(value = state.hookScale, onValueChange = { state = state.copy(hookScale = it) }, valueRange = 0.7f..1.6f)
                        Text("Hook Font Family", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionFont.entries.forEach { f ->
                                FilterChip(selected = state.hookFont == f, onClick = { state = state.copy(hookFont = f) }, label = { Text(f.label) })
                            }
                        }
                    }
                    4 -> { // Captions
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Dynamic Video Subtitles", color = sc.textPrimary)
                            Switch(checked = state.captionsEnabled, onCheckedChange = { state = state.copy(captionsEnabled = it) })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Force UPPERCASE Font", color = sc.textPrimary)
                            Switch(checked = state.forceUppercase, onCheckedChange = { state = state.copy(forceUppercase = it) })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Caption Background Pill (Optional)", color = sc.textSecondary)
                            Switch(checked = state.showCaptionBackground, onCheckedChange = { state = state.copy(showCaptionBackground = it) })
                        }
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionLanguage.entries.forEach { lang ->
                                FilterChip(selected = state.captionLanguage == lang, onClick = { state = state.copy(captionLanguage = lang) }, label = { Text(lang.label) })
                            }
                        }
                        Button(onClick = { onTranscribe(state) }, enabled = !isTranscribing, modifier = Modifier.fillMaxWidth()) {
                            Text(if (isTranscribing) "Transcribing..." else "Generate / Re-Transcribe (${state.captionLanguage.label})")
                        }
                        Text("Color Preset", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        val captionPresets = listOf(
                            "Gold" to 0xFFFACC15L,
                            "Cyan" to 0xFF22D3EEL,
                            "Lime" to 0xFF4ADE80L,
                            "Amber" to 0xFFFB923CL,
                            "White" to 0xFFFFFFFFL
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            captionPresets.forEach { (label, hex) ->
                                FilterChip(
                                    selected = state.activeWordColorHex == hex,
                                    onClick = { state = state.copy(activeWordColorHex = hex) },
                                    label = { Text(label, color = if (state.activeWordColorHex == hex) sc.accent else Color(hex)) }
                                )
                            }
                        }
                        Text("Caption Vertical Position: ${(state.captionPosY * 100).toInt()}%", color = sc.textSecondary)
                        Slider(value = state.captionPosY, onValueChange = { state = state.copy(captionPosY = it) }, valueRange = 0.14f..0.85f)
                        Text("Caption Size: ${"%.1f".format(state.captionScale)}x", color = sc.textSecondary)
                        Slider(value = state.captionScale, onValueChange = { state = state.copy(captionScale = it) }, valueRange = 0.7f..1.6f)
                        Text("Caption Font Family", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionFont.entries.forEach { f ->
                                FilterChip(selected = state.captionFont == f, onClick = { state = state.copy(captionFont = f) }, label = { Text(f.label) })
                            }
                        }
                        Text("Caption Animation", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            CaptionAnimation.entries.forEach { anim ->
                                Card(
                                    onClick = { state = state.copy(captionAnimation = anim) },
                                    colors = CardDefaults.cardColors(containerColor = if (state.captionAnimation == anim) sc.accentSoft else sc.surfaceElevated),
                                    border = BorderStroke(1.dp, if (state.captionAnimation == anim) sc.accent else sc.border)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                        Text(anim.label, color = sc.textPrimary, fontWeight = FontWeight.Bold)
                                        Text(anim.subtitle, color = sc.textSecondary, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                        HorizontalDivider(color = sc.border)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Edit Captions (${editableCues.size} words)", color = sc.textPrimary, fontWeight = FontWeight.Bold)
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
                                modifier = Modifier.fillMaxWidth(),
                                minLines = 3
                            )
                            Button(
                                onClick = {
                                    val newWords = paragraphText.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
                                    if (newWords.isNotEmpty()) {
                                        val spanUs = ((state.endMs - state.startMs).coerceAtLeast(1000L)) * 1000L
                                        val stepUs = spanUs / newWords.size
                                        editableCues = newWords.mapIndexed { idx, wd ->
                                            val old = editableCues.getOrNull(idx)
                                            val st = old?.startUs ?: (state.startMs * 1000L + idx * stepUs)
                                            val en = old?.endUs ?: (st + stepUs - 20_000L)
                                            WordCue(wd, st, en)
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text("Apply Paragraph Changes") }
                        } else {
                            editableCues.take(60).forEachIndexed { idx, cue ->
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("${"%.1f".format(cue.startUs / 1_000_000f)}s", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                                    OutlinedTextField(
                                        value = cue.word,
                                        onValueChange = { nw ->
                                            editableCues = editableCues.toMutableList().also { it[idx] = cue.copy(word = nw) }
                                            paragraphText = editableCues.joinToString(" ") { it.word }
                                        },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                    5 -> { // Brand Studio inside Editor
                        Text("Apply Brand Preset", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            brandPresets.forEach { preset ->
                                FilterChip(
                                    selected = state.brandText == preset.brandText && state.watermarkMode == preset.watermarkMode && state.brandLogoUriString == preset.logoUriString,
                                    onClick = { state = preset.applyTo(state) },
                                    label = { Text(preset.name) }
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { logoPicker.launch(arrayOf("image/*")) }, modifier = Modifier.weight(1f)) {
                                Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(if (state.brandLogoUriString.isBlank()) "Attach Logo" else "Change Logo")
                            }
                            if (state.brandLogoUriString.isNotBlank()) {
                                OutlinedButton(onClick = { state = state.copy(brandLogoUriString = "") }) { Text("Remove", color = sc.danger) }
                            }
                        }
                        if (state.brandLogoUriString.isNotBlank()) {
                            Text("Logo Shape", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                BrandLogoShape.entries.forEach { shape ->
                                    FilterChip(
                                        selected = state.brandLogoShape == shape,
                                        onClick = { state = state.copy(brandLogoShape = shape) },
                                        label = { Text(shape.label, fontSize = 11.sp) }
                                    )
                                }
                            }
                            Text("Corner", color = sc.textSecondary, style = MaterialTheme.typography.labelSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FacecamCorner.entries.forEach { corner ->
                                    FilterChip(
                                        selected = state.brandLogoCorner == corner,
                                        onClick = { state = state.copy(brandLogoCorner = corner) },
                                        label = { Text(corner.label, fontSize = 11.sp) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                            Text("Logo Size: ${"%.1f".format(state.brandLogoScale)}x", color = sc.textSecondary)
                            Slider(value = state.brandLogoScale, onValueChange = { state = state.copy(brandLogoScale = it) }, valueRange = 0.5f..1.8f)
                        }
                        OutlinedTextField(
                            value = state.brandText,
                            onValueChange = { state = state.copy(brandText = it) },
                            label = { Text("Brand Handle / Text (e.g. @MachiFactu)") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = state.watermarkText,
                            onValueChange = { state = state.copy(watermarkText = it) },
                            label = { Text("Watermark Text") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            WatermarkMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = state.watermarkMode == mode,
                                    onClick = { state = state.copy(watermarkMode = mode) },
                                    label = { Text(mode.label) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        if (state.watermarkMode != WatermarkMode.NONE) {
                            Text("Watermark Opacity: ${(state.watermarkOpacity * 100).toInt()}%", color = sc.textSecondary)
                            Slider(value = state.watermarkOpacity, onValueChange = { state = state.copy(watermarkOpacity = it) }, valueRange = 0.08f..0.60f)
                        }
                    }
                    6 -> { // Filters & Badges
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Stickers & Floating Badges", color = sc.textPrimary)
                            Switch(checked = state.badgeEnabled, onCheckedChange = { state = state.copy(badgeEnabled = it) })
                        }
                        OutlinedTextField(value = state.badgeText, onValueChange = { state = state.copy(badgeText = it) }, label = { Text("Badge Text") }, modifier = Modifier.fillMaxWidth())
                        Text("Badge Color Theme", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("Red" to 0xFFEF4444L, "Indigo" to 0xFF4F46E5L, "Emerald" to 0xFF10B981L, "Amber" to 0xFFF59E0BL).forEach { (name, hex) ->
                                FilterChip(selected = state.badgeColorHex == hex, onClick = { state = state.copy(badgeColorHex = hex) }, label = { Text(name) })
                            }
                        }
                        Text("Color Grading & Visual Filters", color = sc.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        VideoFilterPreset.entries.forEach { f ->
                            Card(
                                onClick = { state = state.copy(filterPreset = f) },
                                colors = CardDefaults.cardColors(containerColor = if (state.filterPreset == f) sc.accentSoft else sc.surfaceElevated),
                                border = BorderStroke(1.dp, if (state.filterPreset == f) sc.accent else sc.border)
                            ) {
                                Text(f.label, color = sc.textPrimary, modifier = Modifier.fillMaxWidth().padding(12.dp), fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }

    if (showExportPreview) {
        AlertDialog(
            onDismissRequest = { showExportPreview = false },
            containerColor = sc.surface,
            title = {
                Text("Export Preview & Confirmation", color = sc.textPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier
                            .width(if (state.isVertical916) 170.dp else 290.dp)
                            .height(if (state.isVertical916) 290.dp else 164.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(when (state.layoutMode) {
                                CanvasLayoutMode.FILL_BG -> Color(state.fillBgColorHex)
                                CanvasLayoutMode.CINEMA_FIT -> Color.Black
                                else -> Color.Black
                            })
                            .border(1.dp, sc.border, RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        val modalVideoModifier = Modifier.fillMaxSize().graphicsLayer {
                            scaleX = kfScale
                            scaleY = kfScale
                            translationX = kfTx
                            translationY = kfTy
                        }
                        when (state.layoutMode) {
                            CanvasLayoutMode.GAMING_SPLIT -> {
                                val topWeight = state.gamingTopSplitRatio.coerceIn(0.25f, 0.60f)
                                Column(modalVideoModifier) {
                                    if (state.gamingHumanOnTop) {
                                        GamingCropPreviewPlayer(exportPreviewBlurPlayer, state.gamingHumanRect, Modifier.fillMaxWidth().weight(topWeight))
                                        GamingCropPreviewPlayer(exportPreviewPlayer, state.gamingGameRect, Modifier.fillMaxWidth().weight(1f - topWeight))
                                    } else {
                                        GamingCropPreviewPlayer(exportPreviewPlayer, state.gamingGameRect, Modifier.fillMaxWidth().weight(topWeight))
                                        GamingCropPreviewPlayer(exportPreviewBlurPlayer, state.gamingHumanRect, Modifier.fillMaxWidth().weight(1f - topWeight))
                                    }
                                }
                            }
                            CanvasLayoutMode.BLUR_BG -> {
                                AndroidView(
                                    factory = { ctx -> (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                                        player = exportPreviewBlurPlayer; useController = false
                                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    } },
                                    update = { view ->
                                        if (view.player !== exportPreviewBlurPlayer) view.player = exportPreviewBlurPlayer
                                        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                            val radius = state.blurRadius.coerceIn(0f, 25f) * 1.7f
                                            view.videoSurfaceView?.setRenderEffect(if (radius <= 0f) null else RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP))
                                        }
                                    }, modifier = modalVideoModifier
                                )
                                AndroidView(
                                    factory = { ctx -> texturePlayerView(ctx).apply { player = exportPreviewPlayer; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT } },
                                    update = { if (it.player !== exportPreviewPlayer) it.player = exportPreviewPlayer }, modifier = modalVideoModifier
                                )
                            }
                            CanvasLayoutMode.DUAL_PIP -> {
                                AndroidView(
                                    factory = { ctx -> texturePlayerView(ctx).apply { player = exportPreviewPlayer; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM } },
                                    update = { if (it.player !== exportPreviewPlayer) it.player = exportPreviewPlayer }, modifier = modalVideoModifier
                                )
                                val pipAlignment = when (state.pipCorner) {
                                    FacecamCorner.TOP_LEFT -> Alignment.TopStart
                                    FacecamCorner.TOP_RIGHT -> Alignment.TopEnd
                                    FacecamCorner.BOTTOM_LEFT -> Alignment.BottomStart
                                    FacecamCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                                }
                                Box(Modifier.align(pipAlignment).padding(8.dp).width((170f * state.pipScale.coerceIn(0.22f, 0.46f)).dp).aspectRatio(0.85f).clip(RoundedCornerShape(8.dp)).border(1.dp, sc.accent, RoundedCornerShape(8.dp))) {
                                    AndroidView(
                                        factory = { ctx -> texturePlayerView(ctx).apply { player = exportPreviewBlurPlayer; useController = false; resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM } },
                                        update = { if (it.player !== exportPreviewBlurPlayer) it.player = exportPreviewBlurPlayer }, modifier = Modifier.fillMaxSize()
                                    )
                                }
                            }
                            else -> {
                                AndroidView(
                                    factory = { ctx -> texturePlayerView(ctx).apply {
                                        useController = false; player = exportPreviewPlayer
                                        resizeMode = if (state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    } },
                                    update = { view ->
                                        if (view.player !== exportPreviewPlayer) view.player = exportPreviewPlayer
                                        view.resizeMode = if (state.layoutMode == CanvasLayoutMode.FULL_CROP || state.layoutMode == CanvasLayoutMode.FACE_TRACK) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    }, modifier = modalVideoModifier.then(
                                        if (state.layoutMode == CanvasLayoutMode.FACE_TRACK) Modifier.graphicsLayer {
                                            translationX = (0.5f - state.faceTrackCenterX.coerceIn(0.15f, 0.85f)) * size.width
                                        } else Modifier
                                    )
                                )
                            }
                        }
                        val modalFilterTint = when (state.filterPreset) {
                            VideoFilterPreset.NORMAL -> Color.Transparent
                            VideoFilterPreset.VIBRANT_POP -> Color(0x18F59E0B)
                            VideoFilterPreset.WARM_GOLDEN -> Color(0x28F97316)
                            VideoFilterPreset.COOL_CYBER -> Color(0x2806B6D4)
                            VideoFilterPreset.DRAMATIC_BW -> Color(0x55111827)
                            VideoFilterPreset.CRISP_BRIGHT -> Color(0x1EFFFFFF)
                        }
                        if (modalFilterTint != Color.Transparent) Box(Modifier.fillMaxSize().background(modalFilterTint))
                        if (logoBitmap != null) {
                            val isCircle = state.brandLogoShape == BrandLogoShape.CIRCLE
                            val align = when (state.brandLogoCorner) {
                                FacecamCorner.TOP_LEFT -> Alignment.TopStart
                                FacecamCorner.TOP_RIGHT -> Alignment.TopEnd
                                FacecamCorner.BOTTOM_LEFT -> Alignment.BottomStart
                                FacecamCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                            }
                            Image(
                                bitmap = logoBitmap,
                                contentDescription = "Logo",
                                contentScale = if (isCircle) ContentScale.Crop else ContentScale.Fit,
                                modifier = Modifier
                                    .align(align)
                                    .padding(8.dp)
                                    .size((24 * state.brandLogoScale).dp)
                                    .clip(if (isCircle) CircleShape else RoundedCornerShape(3.dp))
                                    .alpha(state.brandLogoOpacity)
                            )
                        }
                        if (state.hookBannerEnabled && state.hookText.isNotBlank()) {
                            Text(
                                state.hookText,
                                color = Color(state.hookTextColorHex),
                                fontFamily = hookFontFamily,
                                fontSize = (11f * state.hookScale).sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier.align(Alignment.TopCenter)
                                    .offset(
                                        x = ((state.hookPosX - 0.5f) * if (state.isVertical916) 170f else 290f).dp,
                                        y = (state.hookPosY * if (state.isVertical916) 290f else 164f).dp
                                    )
                                    .padding(horizontal = 8.dp)
                                    .then(if (state.showHookBackground) Modifier.background(Color(state.hookBgColorHex), RoundedCornerShape(5.dp)) else Modifier)
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (state.brandText.isNotBlank()) {
                            Text(
                                state.brandText,
                                color = Color(state.brandTextColorHex),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = ((if (state.isVertical916) 290f else 164f) * state.brandTextPosY.coerceIn(0.06f, 0.92f)).dp)
                            )
                        }
                        if (state.watermarkText.isNotBlank() && state.watermarkMode == WatermarkMode.CORNER) {
                            Text(state.watermarkText, color = Color.White, fontSize = 8.sp,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(7.dp).alpha(state.watermarkOpacity))
                        }
                        if (state.watermarkText.isNotBlank() && state.watermarkMode == WatermarkMode.TILED) {
                            Column(Modifier.fillMaxSize().rotate(-25f).alpha(state.watermarkOpacity),
                                verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally) {
                                repeat(4) { Text(state.watermarkText, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold) }
                            }
                        }
                        if (state.badgeEnabled && state.badgeText.isNotBlank()) {
                            Text(state.badgeText, color = Color.White, fontSize = 8.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopEnd).padding(top = 52.dp, end = 8.dp)
                                    .background(Color(state.badgeColorHex), RoundedCornerShape(4.dp)).padding(horizontal = 5.dp, vertical = 2.dp))
                        }
                        if (state.captionsEnabled && editableCues.isNotEmpty()) {
                            val activeIdx = CaptionCueTiming.activeIndex(editableCues, currentPosMs * 1000L)
                            if (activeIdx >= 0) {
                                val sliceStart = CaptionCueTiming.visibleStartIndex(editableCues, activeIdx,
                                    oneByOne = state.captionAnimation == CaptionAnimation.ONE_BY_ONE)
                                val captionText = (sliceStart..activeIdx).joinToString(" ") { idx ->
                                    val word = editableCues[idx].word
                                    if (state.forceUppercase) word.uppercase() else word
                                }
                                Text(captionText, color = Color(state.activeWordColorHex), fontFamily = captionFontFamily,
                                    fontSize = (11f * state.captionScale).sp, fontWeight = FontWeight.ExtraBold,
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = ((if (state.isVertical916) 290f else 164f) * state.captionPosY.coerceIn(0.14f, 0.85f)).dp, start = 5.dp, end = 5.dp)
                                        .then(if (state.showCaptionBackground) Modifier.background(Color(state.captionBgColorHex), RoundedCornerShape(5.dp)) else Modifier)
                                        .padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }
                    Text(
                        "${state.layoutMode.label} · ${state.resolution.label} · ${(state.endMs - state.startMs) / 1000}s · ${state.motionKeyframes.size} Keyframe(s)",
                        color = sc.textSecondary,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExportPreview = false
                        onExport(state, editableCues)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = sc.accent, contentColor = Color.White)
                ) {
                    Text("Confirm & Export", color = Color.White, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showExportPreview = false }) {
                    Text("Back to Edit", color = sc.textPrimary)
                }
            }
        )
    }

}


/** Preview one normalized source crop in a clipped destination viewport, matching the export crop intent. */
@Composable
private fun GamingCropPreviewPlayer(
    player: ExoPlayer,
    crop: NormalizedCropRect,
    modifier: Modifier = Modifier
) {
    val videoSizeState = remember(player) { mutableStateOf(player.videoSize) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                videoSizeState.value = videoSize
            }
        }
        player.addListener(listener)
        videoSizeState.value = player.videoSize
        onDispose { player.removeListener(listener) }
    }
    BoxWithConstraints(modifier = modifier.clipToBounds().background(Color.Black)) {
        val widthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val heightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val videoSize = videoSizeState.value
        val sourceAspect = if (videoSize.width > 0 && videoSize.height > 0) {
            (videoSize.width * videoSize.pixelWidthHeightRatio).toFloat() / videoSize.height.toFloat()
        } else 16f / 9f
        val viewportAspect = widthPx / heightPx
        val fittedWidth: Float
        val fittedHeight: Float
        if (sourceAspect >= viewportAspect) {
            fittedWidth = widthPx
            fittedHeight = widthPx / sourceAspect
        } else {
            fittedHeight = heightPx
            fittedWidth = heightPx * sourceAspect
        }
        val safeCrop = CropRectEditor.normalize(crop)
        val safeLeft = safeCrop.left
        val safeTop = safeCrop.top
        val safeRight = safeCrop.right
        val safeBottom = safeCrop.bottom
        val cropWidth = safeRight - safeLeft
        val cropHeight = safeBottom - safeTop
        val centerX = (safeLeft + safeRight) / 2f
        val centerY = (safeTop + safeBottom) / 2f
        val cropScale = max(widthPx / (fittedWidth * cropWidth), heightPx / (fittedHeight * cropHeight))

        AndroidView(
            factory = { ctx ->
                (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
                    useController = false
                    this.player = player
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setShutterBackgroundColor(android.graphics.Color.BLACK)
                }
            },
            update = { view ->
                if (view.player !== player) view.player = player
                view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            },
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = cropScale
                scaleY = cropScale
                translationX = (0.5f - centerX) * fittedWidth * cropScale
                translationY = (0.5f - centerY) * fittedHeight * cropScale
            }
        )
    }
}


private fun formatTimelineTime(milliseconds: Long): String {
    val seconds = (milliseconds.coerceAtLeast(0L) / 1000L)
    return "%02d:%02d".format(seconds / 60L, seconds % 60L)
}


private fun texturePlayerView(context: android.content.Context): PlayerView =
    (LayoutInflater.from(context).inflate(R.layout.player_view_texture, null, false) as PlayerView).apply {
        useController = false
        setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
    }
