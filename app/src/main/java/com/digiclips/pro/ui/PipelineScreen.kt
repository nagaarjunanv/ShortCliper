package com.digiclips.pro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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

/** A calm, three-stage progress view. Internal pipeline substeps are intentionally grouped. */
@Composable
fun PipelineScreen(
    currentStage: Int,
    stageMessage: String,
    onCancel: () -> Unit
) {
    val c = StudioTheme.colors
    val accent = Color(0xFF6D75F5)
    val uiStage = when (currentStage) {
        1, 2 -> 1 // import, audio scan and transcription are one user-facing preparation stage
        3 -> 2    // moment discovery and hook selection
        else -> 3 // render, captions and output validation
    }
    var elapsedSec by remember { mutableIntStateOf(0) }
    val stageTimers = remember { mutableStateListOf(0, 0, 0) }

    LaunchedEffect(uiStage) {
        while (true) {
            delay(1_000L)
            elapsedSec++
            stageTimers[(uiStage - 1).coerceIn(0, 2)]++
        }
    }

    val stages = listOf(
        "Prepare footage" to "Import · audio · speech · scene scan",
        "Find the best moments" to "Hooks · reactions · story · clip timing",
        "Create your clips" to "Layout · captions · brand · export"
    )

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg
    ) { insets ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize().padding(insets).padding(horizontal = 18.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center
        ) {
            val compact = maxHeight < 700.dp
            Column(
                modifier = Modifier.fillMaxWidth().widthIn(max = 560.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 20.dp)
            ) {
                Box(
                    modifier = Modifier.size(if (compact) 62.dp else 76.dp)
                        .clip(CircleShape).background(accent.copy(alpha = 0.16f))
                        .border(1.dp, accent.copy(alpha = 0.55f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "${elapsedSec}s",
                        color = c.textPrimary,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Creating your clips", color = c.textPrimary, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("Your footage stays on your device", color = c.textSecondary, style = MaterialTheme.typography.bodyMedium)
                }

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = c.surface),
                    border = BorderStroke(1.dp, c.border)
                ) {
                    Column(Modifier.padding(if (compact) 16.dp else 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text("PROGRESS", color = c.textSecondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text("Stage $uiStage of 3", color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                        stages.forEachIndexed { index, stage ->
                            val number = index + 1
                            val done = number < uiStage
                            val active = number == uiStage
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(
                                    modifier = Modifier.size(34.dp).clip(CircleShape)
                                        .background(if (done || active) accent else c.surfaceElevated)
                                        .border(1.dp, if (done || active) accent else c.border, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(if (done) "✓" else number.toString(), color = if (done || active) Color.White else c.textSecondary, fontWeight = FontWeight.Bold)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(stage.first, color = c.textPrimary, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                    Text(stage.second, color = c.textSecondary, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(
                                    when { done -> "${stageTimers[index]}s ✓"; active -> "${stageTimers[index]}s"; else -> "Next" },
                                    color = if (active) accent else c.textSecondary,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            if (active) {
                                LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                                    color = accent,
                                    trackColor = c.surfaceElevated
                                )
                            }
                        }
                        Text(
                            stageMessage,
                            color = c.textSecondary,
                            style = MaterialTheme.typography.bodySmall,
                            minLines = 2
                        )
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.fillMaxWidth().height(48.dp),
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, c.border),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = c.textPrimary)
                        ) {
                            Text("Cancel", fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}
