package com.digiclips.pro.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.digiclips.pro.editor.GeneratedClipCandidate
import java.io.File

data class RenderedClipItem(
    val candidate: GeneratedClipCandidate,
    val renderedFilePath: String?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultsScreen(
    clips: List<RenderedClipItem>,
    onSaveToGallery: (RenderedClipItem) -> String,
    onEditInStudio: (RenderedClipItem) -> Unit,
    onOpenHistory: () -> Unit,
    onBackHome: () -> Unit
) {
    val c = StudioTheme.colors
    val context = LocalContext.current
    var selectedIdx by remember { mutableIntStateOf(0) }
    var savedMsg by remember { mutableStateOf<String?>(null) }
    var playbackError by remember { mutableStateOf<String?>(null) }
    var showAiNotes by remember { mutableStateOf(false) }
    LaunchedEffect(clips.size) {
        selectedIdx = selectedIdx.coerceIn(0, (clips.size - 1).coerceAtLeast(0))
    }
    val active = clips.getOrNull(selectedIdx) ?: return

    val previewUri = remember(active.renderedFilePath) {
        active.renderedFilePath
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.exists() && it.length() > 0L }
            ?.let { Uri.fromFile(it) }
    }

    val exoPlayer = remember(previewUri) {
        previewUri?.let { uri ->
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(uri))
                repeatMode = Player.REPEAT_MODE_ONE
                prepare()
                playWhenReady = true
            }
        }
    }
    DisposableEffect(exoPlayer) {
        val player = exoPlayer
        if (player == null) {
            onDispose { }
        } else {
            val listener = object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    playbackError = error.errorCodeName
                }
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_READY) playbackError = null
                }
            }
            player.addListener(listener)
            onDispose { player.removeListener(listener) }
        }
    }
    DisposableEffect(exoPlayer) {
        onDispose { exoPlayer?.release() }
    }

    fun shareClip(targetPackage: String? = null) {
        val f = active.renderedFilePath?.let { File(it) }
        if (f == null || !f.isFile || !f.exists() || f.length() <= 0L) {
            savedMsg = "Rendered clip is missing or empty—open Edit in Studio and export again."
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", f)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TEXT, "${active.candidate.editorState.hookText} ${active.candidate.hashtags}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (targetPackage != null) setPackage(targetPackage)
        }
        runCatching {
            context.startActivity(Intent.createChooser(intent, "Share Viral Clip"))
        }.onFailure {
            intent.setPackage(null)
            context.startActivity(Intent.createChooser(intent, "Share Viral Clip"))
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = c.surface,
                    titleContentColor = c.textPrimary,
                    navigationIconContentColor = c.textPrimary
                ),
                title = { Text("Your Viral Clip", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBackHome) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Home")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "${clips.size} clips ready",
                style = MaterialTheme.typography.titleSmall,
                color = c.textSecondary,
                fontWeight = FontWeight.SemiBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                clips.forEachIndexed { idx, _ ->
                    FilterChip(
                        selected = selectedIdx == idx,
                        onClick = {
                            selectedIdx = idx
                            savedMsg = null
                        },
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = c.surface,
                            labelColor = c.textPrimary,
                            selectedContainerColor = Color(0xFF4F46E5),
                            selectedLabelColor = Color.White
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selectedIdx == idx,
                            borderColor = c.border,
                            selectedBorderColor = Color(0xFF4F46E5)
                        ),
                        label = { Text("Clip ${idx + 1}", fontWeight = FontWeight.SemiBold) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(280.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (exoPlayer != null) {
                    AndroidView(
                        factory = { ctx -> (android.view.LayoutInflater.from(ctx).inflate(com.digiclips.pro.R.layout.player_view_texture, null, false) as PlayerView).apply {
                            useController = true
                            player = exoPlayer
                            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                        } },
                        update = { view ->
                            if (view.player !== exoPlayer) view.player = exoPlayer
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Text(
                        "Rendered clip unavailable. Re-open the editor and export this clip again.",
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            if (playbackError != null) {
                Text("Playback failed: $playbackError. Try re-exporting this clip.", color = c.danger, style = MaterialTheme.typography.labelSmall)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(
                    onClick = {},
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = c.surfaceElevated,
                        labelColor = c.textPrimary
                    ),
                    border = BorderStroke(1.dp, c.border),
                    label = {
                        Text(
                            "${(active.candidate.editorState.endMs - active.candidate.editorState.startMs) / 1000}s Clip",
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                )
                AssistChip(
                    onClick = {},
                    colors = AssistChipDefaults.assistChipColors(
                        containerColor = Color(0xFF4F46E5).copy(alpha = 0.16f),
                        labelColor = if (c.isDark) c.accent else Color(0xFF4F46E5)
                    ),
                    border = BorderStroke(1.dp, Color(0xFF4F46E5)),
                    label = {
                        Text(
                            "${active.candidate.viralScore} Viral Score",
                            fontWeight = FontWeight.Bold
                        )
                    }
                )
            }

            Text(
                active.candidate.editorState.hookText,
                color = c.textPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )

            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("CLIP NOTES", style = MaterialTheme.typography.labelSmall, color = c.accent, fontWeight = FontWeight.Bold)
                    val sb = active.candidate.storyboard
                    val hook = sb.hookContent.ifBlank { active.candidate.editorState.hookText }
                    if (hook.isNotBlank()) {
                        Text("Opening hook", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                        Text(hook, color = c.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    if (active.candidate.summary.isNotBlank()) {
                        Text(active.candidate.summary, color = c.textSecondary, style = MaterialTheme.typography.bodyMedium, maxLines = if (showAiNotes) Int.MAX_VALUE else 3)
                    }
                    TextButton(onClick = { showAiNotes = !showAiNotes }, contentPadding = PaddingValues(0.dp)) {
                        Text(if (showAiNotes) "Hide analysis" else "View AI analysis")
                    }
                    AnimatedVisibility(visible = showAiNotes) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (sb.mainContent.isNotBlank()) {
                                Text("Main moment", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                                Text(sb.mainContent, color = c.textPrimary, style = MaterialTheme.typography.bodySmall)
                            }
                            if (sb.ctaOrPayoff.isNotBlank()) {
                                Text("Payoff", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                                Text(sb.ctaOrPayoff, color = c.textPrimary, style = MaterialTheme.typography.bodySmall)
                            }
                            if (active.candidate.whyViral.isNotBlank()) {
                                Text("Why this moment", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                                Text(active.candidate.whyViral, color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                    if (active.candidate.hashtags.isNotBlank()) {
                        Text(active.candidate.hashtags, color = c.accent, style = MaterialTheme.typography.labelMedium)
                    }
                }
            }

            if (savedMsg != null) {
                Text(
                    savedMsg!!,
                    color = if (savedMsg!!.startsWith("Saved to ")) c.success else c.danger,
                    fontWeight = FontWeight.SemiBold
                )
            }

            Button(
                onClick = {
                    val result = onSaveToGallery(active)
                    savedMsg = if (result.startsWith("Movies/")) "Saved to $result" else result
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF4F46E5),
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Icon(Icons.Filled.SaveAlt, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Save to Gallery", color = Color.White, fontWeight = FontWeight.Bold)
            }

            Button(
                onClick = { onEditInStudio(active) },
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFF6D28D9),
                    contentColor = Color.White
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().height(50.dp)
            ) {
                Icon(Icons.Filled.Edit, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Edit Clip in Studio", color = Color.White, fontWeight = FontWeight.Bold)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PlatformShareButton(
                    title = "YouTube",
                    platform = SharePlatform.YOUTUBE,
                    container = Color(0xFFE62117),
                    modifier = Modifier.weight(1f),
                    onClick = { shareClip("com.google.android.youtube") }
                )
                PlatformShareButton(
                    title = "Instagram",
                    platform = SharePlatform.INSTAGRAM,
                    container = Color(0xFFC13584),
                    modifier = Modifier.weight(1f),
                    onClick = { shareClip("com.instagram.android") }
                )
            }

            OutlinedButton(
                onClick = { shareClip(null) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textPrimary),
                border = BorderStroke(1.dp, c.border),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("More Share Options", fontWeight = FontWeight.SemiBold)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenHistory,
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textPrimary),
                    border = BorderStroke(1.dp, c.border),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("View All Clips", fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = onBackHome,
                    colors = ButtonDefaults.textButtonColors(contentColor = c.accent),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Create Another Clip", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}


private enum class SharePlatform { YOUTUBE, INSTAGRAM }

@Composable
private fun PlatformShareButton(
    title: String,
    platform: SharePlatform,
    container: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        modifier = modifier.height(50.dp),
        shape = RoundedCornerShape(15.dp),
        colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = Color.White),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
    ) {
        PlatformMark(platform, Modifier.size(22.dp))
        Spacer(Modifier.width(9.dp))
        Text(title, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun PlatformMark(platform: SharePlatform, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (platform == SharePlatform.YOUTUBE) {
            drawRoundRect(Color.White, topLeft = Offset(w * .06f, h * .19f), size = Size(w * .88f, h * .62f), cornerRadius = CornerRadius(h * .18f))
            val path = Path().apply {
                moveTo(w * .43f, h * .34f)
                lineTo(w * .43f, h * .66f)
                lineTo(w * .68f, h * .50f)
                close()
            }
            drawPath(path, Color(0xFFE62117))
        } else {
            drawRoundRect(Color.White, topLeft = Offset(w * .12f, h * .12f), size = Size(w * .76f, h * .76f), cornerRadius = CornerRadius(w * .22f), style = Stroke(width = w * .09f))
            drawCircle(Color.White, radius = w * .19f, center = Offset(w * .50f, h * .51f), style = Stroke(width = w * .085f))
            drawCircle(Color.White, radius = w * .055f, center = Offset(w * .72f, h * .29f))
        }
    }
}
