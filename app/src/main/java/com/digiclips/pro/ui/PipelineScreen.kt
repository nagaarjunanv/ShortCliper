package com.digiclips.pro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun PipelineScreen(
    currentStage: Int,
    stageMessage: String,
    onCancel: () -> Unit
) {
    val c = StudioTheme.colors
    val brandBlue = Color(0xFF4F46E5)
    var elapsedSec by remember { mutableIntStateOf(0) }
    val stageTimers = remember { mutableStateListOf(0, 0, 0, 0) }
    var miniGameScore by remember { mutableIntStateOf(0) }
    var miniGameBest by remember { mutableIntStateOf(0) }
    var isJumping by remember { mutableStateOf(false) }

    LaunchedEffect(currentStage) {
        while (true) {
            delay(1000L)
            elapsedSec++
            val idx = (currentStage - 1).coerceIn(0, 3)
            stageTimers[idx] = stageTimers[idx] + 1
        }
    }

    LaunchedEffect(isJumping) {
        if (isJumping) {
            delay(320L)
            isJumping = false
        }
    }

    val stages = listOf(
        "Import & Pre-Filter" to "Media stream & audio scan",
        "Transcribe Audio" to "Silero VAD + Whisper INT8",
        "AI Viral Brain" to "Storyboard, hook & peak moment selection",
        "Render & Captions" to "9:16 layout, brand kit & captions"
    )

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically)
        ) {
            Card(
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(68.dp)
                            .clip(CircleShape)
                            .background(brandBlue),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "${elapsedSec}s",
                            color = Color.White,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        "Creating Viral Clip",
                        color = c.textPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Elapsed: ${elapsedSec}s • 100% On-Device AI",
                        style = MaterialTheme.typography.labelMedium,
                        color = c.textSecondary
                    )
                    Text(
                        stageMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (c.isDark) c.accent else brandBlue,
                        fontWeight = FontWeight.SemiBold
                    )

                    Card(
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surfaceElevated),
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(
                                "Pipeline Stages",
                                color = c.textPrimary,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold
                            )
                            stages.forEachIndexed { idx, (title, sub) ->
                                val stepNum = idx + 1
                                val isDone = stepNum < currentStage
                                val isActive = stepNum == currentStage
                                val stateLabel = when {
                                    isDone -> "${stageTimers[idx]}s ✓"
                                    isActive -> "${stageTimers[idx]}s"
                                    else -> "Waiting"
                                }
                                val pillBg = when {
                                    isActive -> brandBlue
                                    isDone -> brandBlue.copy(alpha = 0.16f)
                                    else -> c.surface
                                }
                                val pillText = when {
                                    isActive -> Color.White
                                    isDone -> if (c.isDark) c.accent else brandBlue
                                    else -> c.textSecondary
                                }
                                val pillBorder = when {
                                    isActive || isDone -> brandBlue
                                    else -> c.border
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                        Text(
                                            "$stepNum. $title",
                                            color = c.textPrimary,
                                            fontWeight = FontWeight.SemiBold,
                                            style = MaterialTheme.typography.bodyMedium
                                        )
                                        Text(
                                            sub,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = c.textSecondary
                                        )
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(pillBg)
                                            .border(1.dp, pillBorder, RoundedCornerShape(10.dp))
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            stateLabel,
                                            color = pillText,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }

                    OutlinedButton(
                        onClick = onCancel,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textPrimary),
                        border = BorderStroke(1.dp, c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Cancel", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Pass The Time Mini-Game Card
            Card(
                shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable {
                        isJumping = true
                        miniGameScore++
                        if (miniGameScore > miniGameBest) miniGameBest = miniGameScore
                    }
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Pass The Time: Tap Jumper", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        Text("Score: $miniGameScore  Best: $miniGameBest", color = Color(0xFF4ADE80), style = MaterialTheme.typography.labelMedium)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xFF1E293B)),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .align(if (isJumping) Alignment.TopCenter else Alignment.BottomCenter)
                                .padding(8.dp)
                                .size(24.dp)
                                .clip(CircleShape)
                                .background(brandBlue)
                        )
                        Text("TAP ANYWHERE TO JUMP!", color = Color(0xFF94A3B8), style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
