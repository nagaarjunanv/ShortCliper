package com.digiclips.pro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.digiclips.pro.history.PipelineRunRecord

@Composable
fun HistoryScreen(
    runs: List<PipelineRunRecord>,
    onOpenResults: (PipelineRunRecord) -> Unit,
    onEditClip: (RenderedClipItem) -> Unit,
    onBack: () -> Unit
) {
    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = Color(0xFFF8FAFC),
        topBar = {
            TopAppBar(
                title = { Text("Pipeline History & Clips", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        }
    ) { innerPadding ->
        if (runs.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(innerPadding), contentAlignment = Alignment.Center) {
                Text("No pipeline runs yet. Generate a clip to see stage logs & history here.", color = Color(0xFF64748B))
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(runs, key = { it.id }) { run ->
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = Color.White),
                        border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(run.sourceLabel, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Text(run.timestampLabel, style = MaterialTheme.typography.labelSmall, color = Color(0xFF64748B))
                            }

                            run.stages.forEach { st ->
                                val bg = if (st.passed) Color(0xFFD1FAE5) else Color(0xFFFEE2E2)
                                val fg = if (st.passed) Color(0xFF065F46) else Color(0xFF991B1B)
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(Color(0xFFF8FAFC), RoundedCornerShape(8.dp))
                                        .padding(8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(st.stageName, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                        Text(st.detail, style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                                    }
                                    Box(
                                        modifier = Modifier.background(bg, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(if (st.passed) "PASS" else "FAIL", color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            if (run.clips.isNotEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        onClick = { onOpenResults(run) },
                                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("View ${run.clips.size} Clip(s)")
                                    }
                                    OutlinedButton(
                                        onClick = { onEditClip(run.clips.first()) },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text("Edit Clip 1")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
