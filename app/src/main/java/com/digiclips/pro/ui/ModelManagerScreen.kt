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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.digiclips.pro.models.ModelCatalog
import com.digiclips.pro.models.ModelStorageManager
import com.digiclips.pro.models.ModelTier
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelManagerScreen(
    storage: ModelStorageManager,
    onDone: () -> Unit
) {
    val c = StudioTheme.colors
    val scope = rememberCoroutineScope()
    val deviceRamGb = remember { storage.getDeviceRamGb() }
    var activeId by remember { mutableStateOf(storage.getActiveModelId()) }
    var progressMap by remember { mutableStateOf<Map<String, Int>>(emptyMap()) }
    var errorBanner by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("On-Device AI Models", fontWeight = FontWeight.Bold)
                        Text(
                            "Device RAM: ~${deviceRamGb} GB • Local Viral Brain & Speech",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF4F46E5)
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onDone) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        bottomBar = {
            Surface(shadowElevation = 8.dp, color = c.surface) {
                OutlinedButton(
                    onClick = onDone,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Done / Return to Home", fontWeight = FontWeight.SemiBold)
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            if (errorBanner != null) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFFEE2E2)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
                ) {
                    Text(
                        text = errorBanner!!,
                        color = Color(0xFF991B1B),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, Color(0xFF10B981)),
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("OpenCV 4.10.0 • Built into APK", fontWeight = FontWeight.Bold, color = c.textPrimary)
                    Text("Native motion-analysis runtime is packaged with the app. No separate model download is required.", style = MaterialTheme.typography.bodySmall, color = Color(0xFF475569))
                    Text("INCLUDED • Initialises on first use", style = MaterialTheme.typography.labelSmall, color = Color(0xFF059669), fontWeight = FontWeight.Bold)
                }
            }

            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(ModelCatalog.models, key = { "${it.id}_$refreshTick" }) { model ->
                    val downloaded = storage.isDownloaded(model)
                    val isActive = activeId == model.id || ((model.tier == ModelTier.SPEECH || model.isAuxiliary) && downloaded)
                    val progress = progressMap[model.id]
                    val ramOk = deviceRamGb >= model.minRamGb

                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = c.surface),
                        border = BorderStroke(
                            width = if (isActive) 2.dp else 1.dp,
                            color = if (isActive) Color(0xFF10B981) else Color(0xFFE2E8F0)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (model.isRecommended) {
                                    Box(
                                        modifier = Modifier
                                            .background(Color(0xFFEDE9FE), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text("RECOMMENDED", style = MaterialTheme.typography.labelSmall, color = Color(0xFF5B21B6), fontWeight = FontWeight.Bold)
                                    }
                                } else {
                                    Spacer(Modifier.width(1.dp))
                                }
                                if (isActive) {
                                    Box(
                                        modifier = Modifier
                                            .background(Color(0xFFD1FAE5), RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text("READY", style = MaterialTheme.typography.labelSmall, color = Color(0xFF065F46), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }

                            Text(model.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                AssistChip(onClick = {}, colors = AssistChipDefaults.assistChipColors(containerColor = c.surfaceElevated, labelColor = c.textPrimary), label = { Text("Size: ${model.sizeLabel}") })
                                AssistChip(onClick = {}, colors = AssistChipDefaults.assistChipColors(containerColor = c.surfaceElevated, labelColor = c.textPrimary), label = { Text("Min RAM: ${model.minRamGb} GB") })
                            }

                            Text(model.subtitle, style = MaterialTheme.typography.bodySmall, color = Color(0xFF475569))
                            if (!ramOk) {
                                Text(
                                    "Warning: Recommended for ${model.minRamGb}GB+ RAM devices",
                                    color = Color(0xFFD97706),
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                            if (progress != null && progress < 100) {
                                LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                                Text("Downloading... $progress%", style = MaterialTheme.typography.labelSmall, color = Color(0xFF4F46E5))
                            } else if (downloaded) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (model.isAuxiliary) {
                                        OutlinedButton(onClick = {}, enabled = false, modifier = Modifier.weight(1f)) {
                                            Text("Installed • Available")
                                        }
                                    } else if (model.tier != ModelTier.SPEECH) {
                                        Button(
                                            onClick = {
                                                storage.setActiveModel(model.id)
                                                activeId = model.id
                                            },
                                            enabled = activeId != model.id,
                                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(if (activeId == model.id) "Active in App" else "Use Model")
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = {},
                                            enabled = false,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text("Installed")
                                        }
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
                                        errorBanner = null
                                        progressMap = progressMap + (model.id to 0)
                                        scope.launch {
                                            runCatching {
                                                storage.downloadModel(model).collect { pct ->
                                                    progressMap = progressMap + (model.id to pct)
                                                    if (pct == 100) {
                                                        activeId = storage.getActiveModelId()
                                                        refreshTick++
                                                    }
                                                }
                                            }.onFailure { err ->
                                                progressMap = progressMap - model.id
                                                errorBanner = "Download failed (${model.name}): ${err.message}"
                                            }
                                        }
                                    },
                                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF4F46E5)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Download (${model.sizeLabel})")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
