package com.digiclips.pro.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.digiclips.pro.history.PipelineRunRecord

@OptIn(ExperimentalMaterial3Api::class)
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
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var pendingDeleteIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val allSelected = runs.isNotEmpty() && selectedIds.containsAll(runs.map { it.id })

    LaunchedEffect(runs.map { it.id }) {
        val validIds = runs.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(validIds)
        expandedIds = expandedIds.intersect(validIds)
    }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text("Delete all history?") },
            text = { Text("This removes the saved run records. Exported videos are not deleted.") },
            confirmButton = {
                TextButton(onClick = { showDeleteAllConfirm = false; onDeleteAll(); selectedIds = emptySet(); expandedIds = emptySet() }) {
                    Text("Delete all", color = c.danger)
                }
            },
            dismissButton = { TextButton(onClick = { showDeleteAllConfirm = false }) { Text("Cancel") } }
        )
    }
    if (pendingDeleteIds.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { pendingDeleteIds = emptySet() },
            title = { Text("Delete selected history?") },
            text = { Text("${pendingDeleteIds.size} run record(s) will be removed. Exported clips remain on your device.") },
            confirmButton = {
                TextButton(onClick = { onDeleteRuns(pendingDeleteIds); selectedIds = selectedIds - pendingDeleteIds; expandedIds = expandedIds - pendingDeleteIds; pendingDeleteIds = emptySet() }) {
                    Text("Delete", color = c.danger)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDeleteIds = emptySet() }) { Text("Cancel") } }
        )
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg,
        topBar = {
            TopAppBar(
                title = { Text("History", fontWeight = FontWeight.Bold) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                actions = {
                    if (runs.isNotEmpty()) {
                        TextButton(onClick = { selectedIds = if (allSelected) emptySet() else runs.map { it.id }.toSet() }) {
                            Text(if (allSelected) "Clear" else "Select")
                        }
                        if (selectedIds.isNotEmpty()) {
                            TextButton(onClick = { pendingDeleteIds = selectedIds }) { Text("Delete ${selectedIds.size}", color = c.danger) }
                        } else {
                            TextButton(onClick = { showDeleteAllConfirm = true }) { Text("Clear all", color = c.danger) }
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (runs.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(innerPadding).padding(28.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Default.Movie, null, tint = c.textSecondary, modifier = Modifier.size(42.dp))
                    Text("No projects yet", color = c.textPrimary, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text("Your finished clips and recent projects will appear here.", color = c.textSecondary, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(runs, key = { it.id }) { run ->
                    val checked = run.id in selectedIds
                    val expanded = run.id in expandedIds
                    val passed = run.stages.count { it.passed }
                    val total = run.stages.size.coerceAtLeast(1)
                    val allPassed = passed == total
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surface),
                        border = BorderStroke(1.dp, if (checked) c.accent else c.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Checkbox(checked = checked, onCheckedChange = { yes -> selectedIds = if (yes) selectedIds + run.id else selectedIds - run.id })
                                Column(Modifier.weight(1f)) {
                                    Text(run.sourceLabel.ifBlank { "Untitled project" }, color = c.textPrimary, fontWeight = FontWeight.SemiBold, maxLines = 2)
                                    Spacer(Modifier.height(3.dp))
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(Modifier.size(7.dp).background(if (allPassed) c.success else Color(0xFFF59E0B), CircleShape))
                                        Text("${run.timestampLabel}  ·  ${run.clips.size} clips", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                                    }
                                }
                                IconButton(onClick = { pendingDeleteIds = setOf(run.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete project", tint = c.textSecondary)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Surface(shape = RoundedCornerShape(50), color = if (allPassed) c.success.copy(alpha = .13f) else Color(0xFFF59E0B).copy(alpha = .13f)) {
                                    Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                        Icon(Icons.Default.CheckCircle, null, tint = if (allPassed) c.success else Color(0xFFD97706), modifier = Modifier.size(14.dp))
                                        Text(if (allPassed) "Ready" else "$passed/$total checks", color = if (allPassed) c.success else Color(0xFFD97706), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                Text("${run.clips.size} clip${if (run.clips.size == 1) "" else "s"}", color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { expandedIds = if (expanded) expandedIds - run.id else expandedIds + run.id }) {
                                    Text(if (expanded) "Less" else "Details")
                                    Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, modifier = Modifier.size(18.dp))
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onOpenResults(run) }, enabled = run.clips.isNotEmpty(),
                                    modifier = Modifier.weight(1f).height(46.dp), shape = RoundedCornerShape(14.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = Color.White)
                                ) { Text("View clips", fontWeight = FontWeight.SemiBold) }
                                OutlinedButton(
                                    onClick = { run.clips.firstOrNull()?.let { onEditClip(run, it) } }, enabled = run.clips.isNotEmpty(),
                                    modifier = Modifier.weight(1f).height(46.dp), shape = RoundedCornerShape(14.dp),
                                    border = BorderStroke(1.dp, c.border)
                                ) { Text("Edit latest", fontWeight = FontWeight.SemiBold) }
                            }
                            AnimatedVisibility(visible = expanded) {
                                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    HorizontalDivider(color = c.border)
                                    Text("Run checks", color = c.textSecondary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                    run.stages.forEach { st ->
                                        Row(Modifier.fillMaxWidth().background(c.surfaceElevated, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Column(Modifier.weight(1f)) {
                                                Text(st.stageName, color = c.textPrimary, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                                                if (st.detail.isNotBlank()) Text(st.detail, color = c.textSecondary, style = MaterialTheme.typography.labelSmall, maxLines = 2)
                                            }
                                            Text(if (st.passed) "PASS" else "CHECK", color = if (st.passed) c.success else c.danger, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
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
