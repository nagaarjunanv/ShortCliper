package com.digiclips.pro.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.digiclips.pro.editor.*
import com.digiclips.pro.video.WordCue
import kotlinx.coroutines.delay

@Composable
fun ClipStudioEditorScreen(
    initialState: ClipEditorState,
    cues: List<WordCue>,
    isExporting: Boolean,
    isTranscribing: Boolean,
    statusMessage: String,
    onTranscribe: (ClipEditorState) -> Unit,
    onExport: (ClipEditorState) -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    var state by remember { mutableStateOf(initialState) }
    var selectedTab by remember { mutableIntStateOf(0) }
    var showGamingDialog by remember { mutableStateOf(false) }
    val tabs = listOf("Trim & Speed", "Layout", "Hook Banner", "Captions", "Overlays", "Filters")

    // Real ExoPlayer bound to selected clip Uri & [startMs, endMs]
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
    var isPlaying by remember { mutableStateOf(true) }
    var currentPosMs by remember { mutableLongStateOf(state.startMs) }

    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer.release() }
    }

    LaunchedEffect(exoPlayer, state.startMs, state.endMs, state.playbackSpeed) {
        exoPlayer.setPlaybackSpeed(state.playbackSpeed)
        while (true) {
            currentPosMs = exoPlayer.currentPosition
            if (currentPosMs >= state.endMs) {
                exoPlayer.seekTo(state.startMs)
            }
            delay(150L)
        }
    }

    if (showGamingDialog) {
        AlertDialog(
            onDismissRequest = { showGamingDialog = false },
            title = { Text("Gaming Split Cropper (16:9)", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("1. Choose Streamer Facecam Corner (Top ${(state.gamingTopSplitRatio * 100).toInt()}%)")
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FacecamCorner.entries.forEach { corner ->
                            FilterChip(
                                selected = state.facecamCorner == corner,
                                onClick = { state = state.copy(facecamCorner = corner) },
                                label = { Text(corner.label) }
                            )
                        }
                    }
                    Text("2. Top/Bottom Split Ratio: ${(state.gamingTopSplitRatio * 100).toInt()}% / ${100 - (state.gamingTopSplitRatio * 100).toInt()}%")
                    Slider(
                        value = state.gamingTopSplitRatio,
                        onValueChange = { state = state.copy(gamingTopSplitRatio = it) },
                        valueRange = 0.25f..0.55f
                    )
                }
            },
            confirmButton = {
                Button(onClick = { showGamingDialog = false }) { Text("Apply Gaming Layout") }
            }
        )
    }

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
                        onClick = { onExport(state) },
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

            // Real 9:16 Video Preview with ExoPlayer + Live Hook & Caption Overlay
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(Color(0xFF0F172A)),
                contentAlignment = Alignment.Center
            ) {
                val previewBg = when (state.layoutMode) {
                    CanvasLayoutMode.FILL_BG -> Color(state.fillBgColorHex)
                    CanvasLayoutMode.BLUR_BG -> Color(0xFF334155)
                    else -> Color.Black
                }
                Box(
                    modifier = Modifier
                        .width(124.dp)
                        .height(206.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(previewBg)
                        .border(1.dp, Color(0xFF64748B), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.sourceUriString.isNotBlank()) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    player = exoPlayer
                                    useController = false
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("No video selected", color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }

                    if (state.hookBannerEnabled) {
                        Text(
                            text = state.hookText,
                            color = Color(state.hookTextColorHex),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 10.dp, start = 4.dp, end = 4.dp)
                                .background(Color(state.hookBgColorHex), RoundedCornerShape(4.dp))
                                .padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                    if (state.badgeEnabled) {
                        Text(
                            text = state.badgeText,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 34.dp, end = 4.dp)
                                .background(Color(state.badgeColorHex), RoundedCornerShape(4.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp)
                        )
                    }
                    if (state.captionsEnabled) {
                        val activeWord = cues.firstOrNull { currentPosMs * 1000L in it.startUs..it.endUs }?.word
                            ?: cues.firstOrNull()?.word ?: "CAPTION"
                        val displayWord = if (state.forceUppercase) activeWord.uppercase() else activeWord
                        Text(
                            text = displayWord,
                            color = Color(state.activeWordColorHex),
                            fontWeight = FontWeight.ExtraBold,
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 16.dp)
                                .background(Color(state.captionBgColorHex), RoundedCornerShape(4.dp))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            // Playback & Scrub Controls
            Row(
                modifier = Modifier.fillMaxWidth().background(Color(0xFF1E293B)).padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        if (exoPlayer.isPlaying) {
                            exoPlayer.pause()
                            isPlaying = false
                        } else {
                            exoPlayer.play()
                            isPlaying = true
                        }
                    }) {
                        Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = "Play/Pause", tint = Color.White)
                    }
                    FilledTonalButton(onClick = {
                        val next = (currentPosMs - 500L).coerceAtLeast(state.startMs)
                        exoPlayer.seekTo(next)
                    }) { Text("-0.5s") }
                    FilledTonalButton(onClick = {
                        val next = (currentPosMs + 500L).coerceAtMost(state.endMs)
                        exoPlayer.seekTo(next)
                    }) { Text("+0.5s") }
                }
                Text(
                    "${"%.1f".format(currentPosMs / 1000f)}s / ${"%.1f".format(state.endMs / 1000f)}s",
                    color = Color.White,
                    style = MaterialTheme.typography.labelMedium
                )
            }

            ScrollableTabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title) }
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (selectedTab) {
                    0 -> { // Trim & Speed
                        Text("Start Position: ${"%.1f".format(state.startMs / 1000f)}s")
                        Slider(
                            value = state.startMs.toFloat(),
                            onValueChange = {
                                val v = it.toLong().coerceAtMost((state.endMs - 1000L).coerceAtLeast(0L))
                                state = state.copy(startMs = v)
                                exoPlayer.seekTo(v)
                            },
                            valueRange = 0f..state.totalDurationMs.toFloat().coerceAtLeast(1000f)
                        )
                        Text("End Position: ${"%.1f".format(state.endMs / 1000f)}s")
                        Slider(
                            value = state.endMs.toFloat(),
                            onValueChange = { state = state.copy(endMs = it.toLong().coerceAtLeast(state.startMs + 1000L)) },
                            valueRange = 0f..state.totalDurationMs.toFloat().coerceAtLeast(1000f)
                        )
                        Text("Playback Tempo / Speed", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0.75f, 1.0f, 1.25f, 1.5f).forEach { spd ->
                                FilterChip(
                                    selected = state.playbackSpeed == spd,
                                    onClick = { state = state.copy(playbackSpeed = spd) },
                                    label = { Text("${spd}x") }
                                )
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
                            Slider(value = state.blurRadius, onValueChange = { state = state.copy(blurRadius = it) }, valueRange = 2f..25f)
                        }
                        if (state.layoutMode == CanvasLayoutMode.FILL_BG) {
                            Text("Top & Bottom Fill Color", style = MaterialTheme.typography.titleSmall)
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                listOf(0xFF000000L, 0xFF0F172AL, 0xFF1E1B4BL, 0xFF7F1D1DL, 0xFF3B0764L, 0xFFFFFFFFL).forEach { hex ->
                                    Box(
                                        modifier = Modifier
                                            .size(36.dp)
                                            .clip(CircleShape)
                                            .background(Color(hex))
                                            .border(if (state.fillBgColorHex == hex) 3.dp else 1.dp, if (state.fillBgColorHex == hex) Color(0xFF4F46E5) else Color.Gray, CircleShape)
                                            .clickable { state = state.copy(fillBgColorHex = hex) }
                                    )
                                }
                            }
                        }
                        if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT) {
                            OutlinedButton(onClick = { showGamingDialog = true }, modifier = Modifier.fillMaxWidth()) {
                                Text("Adjust Streamer Cam (${state.facecamCorner.label}) & Split Ratio")
                            }
                        }
                        Text("Export Video Resolution", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExportResolution.entries.forEach { res ->
                                FilterChip(
                                    selected = state.resolution == res,
                                    onClick = { state = state.copy(resolution = res) },
                                    label = { Text(res.label) }
                                )
                            }
                        }
                    }
                    2 -> { // Hook Banner
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Enable Top Hook Banner")
                            Switch(checked = state.hookBannerEnabled, onCheckedChange = { state = state.copy(hookBannerEnabled = it) })
                        }
                        OutlinedTextField(
                            value = state.hookText,
                            onValueChange = { state = state.copy(hookText = it) },
                            label = { Text("Hook Headline") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("WAIT FOR IT 😱", "BEST MOMENT 🔥", "PART 2 IS CRAZY", "DON'T BLINK").forEach { preset ->
                                AssistChip(onClick = { state = state.copy(hookText = preset) }, label = { Text(preset) })
                            }
                        }
                    }
                    3 -> { // Captions
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Dynamic Video Subtitles")
                            Switch(checked = state.captionsEnabled, onCheckedChange = { state = state.copy(captionsEnabled = it) })
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Force UPPERCASE Font")
                            Switch(checked = state.forceUppercase, onCheckedChange = { state = state.copy(forceUppercase = it) })
                        }
                        Button(
                            onClick = { onTranscribe(state) },
                            enabled = !isTranscribing && state.sourceUriString.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (isTranscribing) "Transcribing with Silero VAD + Whisper..." else "Auto-Transcribe Audio (Sherpa-ONNX)")
                        }
                        Text("Caption Language", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionLanguage.entries.forEach { lang ->
                                FilterChip(selected = state.captionLanguage == lang, onClick = { state = state.copy(captionLanguage = lang) }, label = { Text(lang.label) })
                            }
                        }
                        Text("Font Family", style = MaterialTheme.typography.titleSmall)
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CaptionFont.entries.forEach { font ->
                                FilterChip(selected = state.captionFont == font, onClick = { state = state.copy(captionFont = font) }, label = { Text(font.label) })
                            }
                        }
                        Text("Active Word Color", style = MaterialTheme.typography.titleSmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            listOf(0xFFFACC15L, 0xFF22D3EEL, 0xFF4ADE80L, 0xFFF43F5EL, 0xFFFFFFFFL).forEach { hex ->
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .background(Color(hex))
                                        .border(if (state.activeWordColorHex == hex) 3.dp else 1.dp, if (state.activeWordColorHex == hex) Color.Black else Color.Gray, CircleShape)
                                        .clickable { state = state.copy(activeWordColorHex = hex) }
                                )
                            }
                        }
                        Text("Caption Animation", style = MaterialTheme.typography.titleSmall)
                        CaptionAnimation.entries.forEach { anim ->
                            Card(
                                onClick = { state = state.copy(captionAnimation = anim) },
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = if (state.captionAnimation == anim) Color(0xFFEDE9FE) else Color(0xFFF1F5F9))
                            ) {
                                Column(Modifier.padding(12.dp)) {
                                    Text(anim.label, fontWeight = FontWeight.Bold)
                                    Text(anim.subtitle, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    4 -> { // Overlays (Stickers & Floating Badges)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("Stickers & Floating Badges")
                            Switch(checked = state.badgeEnabled, onCheckedChange = { state = state.copy(badgeEnabled = it) })
                        }
                        OutlinedTextField(
                            value = state.badgeText,
                            onValueChange = { state = state.copy(badgeText = it) },
                            label = { Text("Badge Text") },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("VIRAL", "WAIT FOR END", "BREAKING", "100% REAL").forEach { b ->
                                AssistChip(onClick = { state = state.copy(badgeEnabled = true, badgeText = b) }, label = { Text(b) })
                            }
                        }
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
