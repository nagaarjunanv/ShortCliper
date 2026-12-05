package com.digiclips.pro.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.digiclips.pro.editor.*

@Composable
fun ClipStudioEditorScreen(
    initialState: ClipEditorState,
    onExport: (ClipEditorState) -> Unit,
    onBack: () -> Unit
) {
    var state by remember { mutableStateOf(initialState) }
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Trim & Speed", "Layout", "Hook Banner", "Captions", "Overlays", "Filters")

    Column(modifier = Modifier.fillMaxSize()) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = onBack) { Text("Back") }
            Text("Clip Studio Editor", style = MaterialTheme.typography.titleMedium)
            Button(onClick = { onExport(state) }) { Text("Save & Export") }
        }

        // 9:16 Live Preview Box
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(210.dp)
                .background(Color(0xFF0F172A)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .width(118.dp)
                    .height(200.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color(0xFF334155)),
                contentAlignment = Alignment.Center
            ) {
                if (state.hookBannerEnabled) {
                    Text(
                        text = state.hookText,
                        color = Color(state.hookTextColorHex),
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 14.dp, start = 6.dp, end = 6.dp)
                            .background(Color(state.hookBgColorHex), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                Text("Preview (${state.layoutMode.label})", color = Color.White, style = MaterialTheme.typography.labelSmall)
                if (state.captionsEnabled) {
                    Text(
                        text = "SAMPLE WORD",
                        color = Color(state.activeWordColorHex),
                        fontWeight = FontWeight.ExtraBold,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 24.dp)
                            .background(Color(state.captionBgColorHex), RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        // Quick Scrub Controls
        Row(
            modifier = Modifier.fillMaxWidth().background(Color(0xFF1E293B)).padding(8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = {
                    state = state.copy(startMs = (state.startMs - 500L).coerceAtLeast(0L))
                }) { Text("-0.5s") }
                FilledTonalButton(onClick = {
                    state = state.copy(startMs = (state.startMs + 500L).coerceAtMost(state.endMs - 1000L))
                }) { Text("+0.5s") }
            }
            Text(
                "${state.startMs / 1000f}s - ${state.endMs / 1000f}s",
                color = Color.White,
                style = MaterialTheme.typography.labelMedium
            )
        }

        // Scrollable Tab Row
        ScrollableTabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { selectedTab = index },
                    text = { Text(title) }
                )
            }
        }

        // Tab Content
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (selectedTab) {
                0 -> { // Trim & Speed
                    Text("Start Position: ${state.startMs / 1000f}s")
                    Slider(
                        value = state.startMs.toFloat(),
                        onValueChange = { state = state.copy(startMs = it.toLong().coerceAtMost(state.endMs - 1000L)) },
                        valueRange = 0f..state.totalDurationMs.toFloat()
                    )
                    Text("End Position: ${state.endMs / 1000f}s")
                    Slider(
                        value = state.endMs.toFloat(),
                        onValueChange = { state = state.copy(endMs = it.toLong().coerceAtLeast(state.startMs + 1000L)) },
                        valueRange = 0f..state.totalDurationMs.toFloat()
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
                    Text("9:16 Canvas Layout Mode", style = MaterialTheme.typography.titleSmall)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CanvasLayoutMode.entries.forEach { mode ->
                            FilterChip(
                                selected = state.layoutMode == mode,
                                onClick = { state = state.copy(layoutMode = mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    Text("Export Video Resolution", style = MaterialTheme.typography.titleSmall)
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
                }
                3 -> { // Captions (Style, Color, Font, Animation)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text("Dynamic Video Subtitles")
                        Switch(checked = state.captionsEnabled, onCheckedChange = { state = state.copy(captionsEnabled = it) })
                    }
                    Text("Caption Language (Local AI)", style = MaterialTheme.typography.titleSmall)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CaptionLanguage.entries.forEach { lang ->
                            FilterChip(
                                selected = state.captionLanguage == lang,
                                onClick = { state = state.copy(captionLanguage = lang) },
                                label = { Text(lang.label) }
                            )
                        }
                    }
                    Text("Font Family", style = MaterialTheme.typography.titleSmall)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CaptionFont.entries.forEach { font ->
                            FilterChip(
                                selected = state.captionFont == font,
                                onClick = { state = state.copy(captionFont = font) },
                                label = { Text(font.label) }
                            )
                        }
                    }
                    Text("Active Word Highlight Color", style = MaterialTheme.typography.titleSmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        listOf(0xFFFACC15L, 0xFF22D3EEL, 0xFF4ADE80L, 0xFFF43F5EL, 0xFFFFFFFFL).forEach { hex ->
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(Color(hex))
                                    .border(
                                        width = if (state.activeWordColorHex == hex) 3.dp else 1.dp,
                                        color = if (state.activeWordColorHex == hex) Color.Black else Color.Gray,
                                        shape = CircleShape
                                    )
                                    .clickable { state = state.copy(activeWordColorHex = hex) }
                            )
                        }
                    }
                    Text("Caption Animation", style = MaterialTheme.typography.titleSmall)
                    CaptionAnimation.entries.forEach { anim ->
                        Card(
                            onClick = { state = state.copy(captionAnimation = anim) },
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (state.captionAnimation == anim) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Column(Modifier.padding(12.dp)) {
                                Text(anim.label, fontWeight = FontWeight.Bold)
                                Text(anim.subtitle, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                4 -> Text("Overlays: Add white-bordered reaction PIPs and stickers from device storage.")
                5 -> Text("Filters: Contrast, saturation, and -14 LUFS audio normalization.")
            }
        }
    }
}
