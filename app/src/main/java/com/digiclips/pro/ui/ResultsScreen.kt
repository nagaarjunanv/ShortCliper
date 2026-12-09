package com.digiclips.pro.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
    onExportSrt: (RenderedClipItem) -> String,
    onEditInStudio: (RenderedClipItem) -> Unit,
    onOpenHistory: () -> Unit,
    onBackHome: () -> Unit
) {
    val c = StudioTheme.colors
    val context = LocalContext.current
    var selectedIdx by remember { mutableIntStateOf(0) }
    var savedMsg by remember { mutableStateOf<String?>(null) }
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
                "${clips.size} Unique Clip(s) Generated • Tap to switch",
                style = MaterialTheme.typography.labelLarge,
                color = c.textSecondary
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
                        factory = { ctx -> PlayerView(ctx).apply {
                            useController = false
                            player = exoPlayer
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
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val sb = active.candidate.storyboard
                    if (sb.hookContent.isNotBlank() || sb.mainContent.isNotBlank()) {
                        Text("AI STORYBOARD", style = MaterialTheme.typography.labelSmall, color = c.success, fontWeight = FontWeight.Bold)
                        if (sb.hookContent.isNotBlank()) {
                            Text("Hook (0-3s): ${sb.hookContent}", style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                        }
                        if (sb.mainContent.isNotBlank()) {
                            Text("Main Content: ${sb.mainContent}", style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                        }
                        if (sb.ctaOrPayoff.isNotBlank()) {
                            Text("Payoff / Twist: ${sb.ctaOrPayoff}", style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                        }
                        Spacer(Modifier.height(4.dp))
                    }
                    Text("AI SUMMARY", style = MaterialTheme.typography.labelSmall, color = c.accent, fontWeight = FontWeight.Bold)
                    Text(active.candidate.summary, style = MaterialTheme.typography.bodySmall, color = c.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    Text("WHY IT WILL GO VIRAL", style = MaterialTheme.typography.labelSmall, color = Color(0xFFF59E0B), fontWeight = FontWeight.Bold)
                    Text(active.candidate.whyViral, style = MaterialTheme.typography.bodySmall, color = c.textSecondary)
                    Spacer(Modifier.height(4.dp))
                    Text(active.candidate.hashtags, style = MaterialTheme.typography.labelSmall, color = c.accent)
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
                Text("Save to Gallery", color = Color.White, fontWeight = FontWeight.Bold)
            }

            OutlinedButton(
                onClick = { savedMsg = onExportSrt(active) },
                colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textPrimary),
                border = BorderStroke(1.dp, c.border),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Export .SRT Subtitles", fontWeight = FontWeight.SemiBold)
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
                Text("Edit Clip in Studio", color = Color.White, fontWeight = FontWeight.Bold)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { shareClip("com.google.android.youtube") },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFDC2626),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Text("Share YouTube", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
                Button(
                    onClick = { shareClip("com.instagram.android") },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFDB2777),
                        contentColor = Color.White
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f).height(46.dp)
                ) {
                    Text("Share Instagram", color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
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
