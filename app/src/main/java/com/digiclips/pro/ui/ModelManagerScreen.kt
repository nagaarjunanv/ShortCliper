package com.digiclips.pro.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.digiclips.pro.models.LocalAiModel
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import kotlinx.coroutines.launch

@Composable
fun ModelManagerScreen(
    storage: ModelStorageManager,
    onDone: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val deviceRamGb = remember { storage.getDeviceRamGb() }
    var activeId by remember { mutableStateOf(storage.getActiveModelId()) }
    var progressMap by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var refreshTick by remember { mutableIntStateOf(0) }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        Text("On-Device AI Model Manager", style = MaterialTheme.typography.titleLarge)
        Text(
            "Detected Device RAM: ~${deviceRamGb} GB • Download, activate, or delete models anytime.",
            style = MaterialTheme.typography.bodySmall,
            color = Color.Gray
        )
        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(ModelCatalog.models, key = { "${it.id}_$refreshTick" }) { model ->
                val downloaded = storage.isDownloaded(model)
                val isActive = activeId == model.id
                val progress = progressMap[model.id]
                val ramOk = deviceRamGb >= model.minRamGb

                Card(
                    border = if (isActive) BorderStroke(2.dp, Color(0xFF10B981)) else null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(model.name, style = MaterialTheme.typography.titleMedium)
                            AssistChip(
                                onClick = {},
                                label = { Text(if (isActive) "ACTIVE" else model.sizeLabel) }
                            )
                        }
                        Text(model.subtitle, style = MaterialTheme.typography.bodySmall)
                        if (!ramOk) {
                            Text("Recommended for ${model.minRamGb}GB+ RAM", color = Color(0xFFD97706), style = MaterialTheme.typography.labelSmall)
                        }

                        if (progress != null && progress < 100) {
                            LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                            Text("Downloading... $progress%", style = MaterialTheme.typography.labelSmall)
                        } else if (downloaded) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        storage.setActiveModel(model.id)
                                        activeId = model.id
                                    },
                                    enabled = !isActive,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(if (isActive) "Active in App" else "Use Model")
                                }
                                OutlinedButton(
                                    onClick = {
                                        storage.deleteModel(model)
                                        activeId = storage.getActiveModelId()
                                        refreshTick++
                                    }
                                ) {
                                    Text("Delete")
                                }
                            }
                        } else {
                            Button(
                                onClick = {
                                    scope.launch {
                                        storage.downloadModel(model).collect { pct ->
                                            progressMap = progressMap + (model.id to pct)
                                            if (pct == 100) {
                                                activeId = storage.getActiveModelId()
                                                refreshTick++
                                            }
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Download (${model.sizeLabel})")
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
            Text("Done / Return to Home")
        }
    }
}
