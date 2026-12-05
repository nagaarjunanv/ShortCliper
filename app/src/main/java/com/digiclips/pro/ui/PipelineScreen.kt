package com.digiclips.pro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
    var elapsedSec by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000L)
            elapsedSec++
        }
    }

    val stages = listOf(
        "Import & Pre-Filter" to "Stream / retention heatmap & segments",
        "Transcribe Audio" to "Silero VAD + Whisper INT8 word timing",
        "AI Viral Brain" to "Qwen 3 hook headline & clip scoring",
        "Open Clip Studio" to "9:16 layout, blur & captions ready"
    )

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = Color(0xFFF8FAFC)
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF4F46E5)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text("${elapsedSec}s", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    }

                    Text("Creating Viral Clip", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    Text("100% On-Device Neural AI Pipeline", style = MaterialTheme.typography.bodySmall, color = Color(0xFF64748B))

                    Text(stageMessage, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF4F46E5), fontWeight = FontWeight.Medium)

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("Pipeline Stages", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            stages.forEachIndexed { idx, (title, sub) ->
                                val stepNum = idx + 1
                                val stateLabel = when {
                                    stepNum < currentStage -> "Done"
                                    stepNum == currentStage -> "Running"
                                    else -> "Waiting"
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text("$stepNum. $title", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                                        Text(sub, style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
                                    }
                                    AssistChip(onClick = {}, label = { Text(stateLabel) })
                                }
                            }
                        }
                    }

                    OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
                        Text("Cancel")
                    }
                }
            }
        }
    }
}
