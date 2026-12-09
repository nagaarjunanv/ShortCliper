package com.digiclips.pro.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
    onEditClip: (PipelineRunRecord, RenderedClipItem) -> Unit,
    onDeleteRuns: (Set<String>) -> Unit,
    onDeleteAll: () -> Unit,
    onBack: () -> Unit
) {
    val c = StudioTheme.colors
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expandedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val allSelected = runs.isNotEmpty() && selectedIds.size == runs.size

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg,
        topBar = {
            TopAppBar(
                title = { Text("Pipeline History", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    if (runs.isNotEmpty()) {
                        TextButton(onClick = {
                            selectedIds = if (allSelected) emptySet() else runs.map { it.id }.toSet()
                        }) {
                            Text(if (allSelected) "Clear" else "Select All")
                        }
                        if (selectedIds.isNotEmpty()) {
                            TextButton(onClick = {
                                onDeleteRuns(selectedIds)
                                selectedIds = emptySet()
                            }) {
                                Text("Delete (${selectedIds.size})", color = Color(0xFFDC2626), fontWeight = FontWeight.Bold)
                            }
                        } else {
                            TextButton(onClick = onDeleteAll) {
                                Text("Delete All", color = Color(0xFFDC2626))
                            }
                        }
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
                    val checked = run.id in selectedIds
                    val expanded = run.id in expandedIds
                    val passCount = run.stages.count { it.passed }
                    val totalStages = run.stages.size.coerceAtLeast(1)

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surface),
                        border = BorderStroke(1.dp, if (checked) Color(0xFF4F46E5) else Color(0xFFE2E8F0)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        expandedIds = if (expanded) expandedIds - run.id else expandedIds + run.id
                                    },
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Checkbox(
                                    checked = checked,
                                    onCheckedChange = { isChecked ->
                                        selectedIds = if (isChecked) selectedIds + run.id else selectedIds - run.id
                                    }
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(run.sourceLabel, fontWeight = FontWeight.Bold)
                                    Text(
                                        "${run.timestampLabel} • $passCount/$totalStages Stages Passed",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (passCount == totalStages) Color(0xFF059669) else Color(0xFFD97706)
                                    )
                                }
                                IconButton(onClick = { onDeleteRuns(setOf(run.id)) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete run", tint = Color(0xFFDC2626))
                                }
                                Icon(
                                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                    contentDescription = if (expanded) "Collapse" else "Expand",
                                    tint = Color(0xFF475569)
                                )
                            }

                            AnimatedVisibility(visible = expanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    run.stages.forEach { st ->
                                        val bg = if (st.passed) Color(0xFFD1FAE5) else Color(0xFFFEE2E2)
                                        val fg = if (st.passed) Color(0xFF065F46) else Color(0xFF991B1B)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .background(c.surfaceElevated, RoundedCornerShape(8.dp))
                                                .padding(8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(Modifier.weight(1f)) {
                                                Text(st.stageName, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                                Text(st.detail, style = MaterialTheme.typography.labelSmall, color = Color(0xFF475569))
                                            }
                                            Box(modifier = Modifier.background(bg, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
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
                                                onClick = { onEditClip(run, run.clips.first()) },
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
    }
}
