package com.digiclips.pro.ui

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.digiclips.pro.editor.BrandKitRepository
import com.digiclips.pro.editor.BrandLogoShape
import com.digiclips.pro.editor.BrandPreset
import com.digiclips.pro.editor.FacecamCorner
import com.digiclips.pro.editor.WatermarkMode

@Composable
fun BrandStudioScreen(
    repo: BrandKitRepository,
    onBack: () -> Unit
) {
    val c = StudioTheme.colors
    val context = LocalContext.current
    var presets by remember { mutableStateOf(repo.loadAllPresets()) }
    var activePreset by remember { mutableStateOf(repo.getActivePreset()) }
    var presetNameInput by remember { mutableStateOf("") }
    var statusMsg by remember { mutableStateOf("") }

    val logoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            activePreset = activePreset.copy(logoUriString = uri.toString())
            statusMsg = "Logo attached. Tap Save Preset to store it."
        }
    }

    val logoBitmap = remember(activePreset.logoUriString) {
        if (activePreset.logoUriString.isBlank()) null
        else runCatching {
            context.contentResolver.openInputStream(Uri.parse(activePreset.logoUriString))?.use {
                BitmapFactory.decodeStream(it)?.asImageBitmap()
            }
        }.getOrNull()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().safeDrawingPadding(),
        containerColor = c.bg,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = c.surface, titleContentColor = c.textPrimary),
                title = {
                    Column {
                        Text("Brand Studio", fontWeight = FontWeight.Bold)
                        Text("Logo • Text • Watermark • Presets", style = MaterialTheme.typography.labelSmall, color = c.accent)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = c.textPrimary)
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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Live 9:16 Brand Preview Card
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(c.surface, RoundedCornerShape(18.dp))
                    .border(1.dp, c.border, RoundedCornerShape(18.dp))
                    .padding(14.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .width(168.dp)
                        .aspectRatio(9f / 16f)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF1E293B), Color(0xFF0F172A))))
                        .border(1.dp, c.accent.copy(alpha = 0.5f), RoundedCornerShape(16.dp))
                ) {
                    // Tiled or Corner Watermark preview
                    if (activePreset.watermarkMode == WatermarkMode.TILED && activePreset.watermarkText.isNotBlank()) {
                        Column(
                            modifier = Modifier.fillMaxSize().rotate(-25f).alpha(activePreset.watermarkOpacity),
                            verticalArrangement = Arrangement.SpaceEvenly,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            repeat(4) {
                                Text(activePreset.watermarkText, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    } else if (activePreset.watermarkMode == WatermarkMode.CORNER && activePreset.watermarkText.isNotBlank()) {
                        Text(
                            activePreset.watermarkText,
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.align(Alignment.BottomEnd).padding(10.dp).alpha(activePreset.watermarkOpacity)
                        )
                    }

                    // Logo preview
                    if (logoBitmap != null) {
                        val align = when (activePreset.logoCorner) {
                            FacecamCorner.TOP_LEFT -> Alignment.TopStart
                            FacecamCorner.TOP_RIGHT -> Alignment.TopEnd
                            FacecamCorner.BOTTOM_LEFT -> Alignment.BottomStart
                            FacecamCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                        }
                        val isCircleLogo = activePreset.logoShape == BrandLogoShape.CIRCLE
                        Image(
                            bitmap = logoBitmap,
                            contentDescription = "Brand Logo",
                            contentScale = if (isCircleLogo) ContentScale.Crop else ContentScale.Fit,
                            modifier = Modifier
                                .align(align)
                                .padding(10.dp)
                                .size((34 * activePreset.logoScale).dp)
                                .clip(if (isCircleLogo) CircleShape else RoundedCornerShape(4.dp))
                                .alpha(activePreset.logoOpacity)
                        )
                    }

                    // Brand Text preview
                    if (activePreset.brandText.isNotBlank()) {
                        Text(
                            activePreset.brandText,
                            color = Color(activePreset.brandTextColorHex),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = ((1f - activePreset.brandTextPosY).coerceIn(0.04f, 0.85f) * 260).dp)
                        )
                    }
                }
            }

            // Saved Brand Presets
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("BRAND PRESETS", style = MaterialTheme.typography.labelSmall, color = c.accent, fontWeight = FontWeight.Bold)
                    presets.forEach { preset ->
                        val isActive = activePreset.id == preset.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isActive) c.accentSoft else c.surfaceElevated)
                                .border(1.dp, if (isActive) c.accent else c.border, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(preset.name, color = c.textPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                val desc = listOfNotNull(
                                    if (preset.logoUriString.isNotBlank()) "Logo" else null,
                                    preset.brandText.takeIf { it.isNotBlank() },
                                    if (preset.watermarkMode != WatermarkMode.NONE) "WM: ${preset.watermarkMode.label}" else null
                                ).joinToString(" · ").ifBlank { "Clean (no overlays)" }
                                Text(desc, color = c.textSecondary, style = MaterialTheme.typography.labelSmall)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = {
                                    activePreset = preset
                                    repo.setActivePresetId(preset.id)
                                    statusMsg = "Active Brand Preset: ${preset.name}"
                                }) {
                                    if (isActive) {
                                        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = c.success, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                    }
                                    Text(if (isActive) "Active" else "Apply", color = if (isActive) c.success else c.accent)
                                }
                                if (!preset.isBuiltIn) {
                                    IconButton(onClick = {
                                        repo.deleteCustomPreset(preset.id)
                                        presets = repo.loadAllPresets()
                                    }, modifier = Modifier.size(28.dp)) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete", tint = c.danger, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Logo Section
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("LOGO OVERLAY", style = MaterialTheme.typography.labelSmall, color = c.accent, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { logoPicker.launch(arrayOf("image/*")) },
                            colors = ButtonDefaults.buttonColors(containerColor = c.accent),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (activePreset.logoUriString.isBlank()) "Upload Logo PNG" else "Change Logo")
                        }
                        if (activePreset.logoUriString.isNotBlank()) {
                            OutlinedButton(onClick = { activePreset = activePreset.copy(logoUriString = "") }) {
                                Text("Remove", color = c.danger)
                            }
                        }
                    }
                    Text("Logo Shape", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BrandLogoShape.entries.forEach { shape ->
                            FilterChip(
                                selected = activePreset.logoShape == shape,
                                onClick = { activePreset = activePreset.copy(logoShape = shape) },
                                label = { Text(shape.label, fontSize = 12.sp) }
                            )
                        }
                    }
                    Text("Corner Position", style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FacecamCorner.entries.forEach { corner ->
                            FilterChip(
                                selected = activePreset.logoCorner == corner,
                                onClick = { activePreset = activePreset.copy(logoCorner = corner) },
                                label = { Text(corner.label, fontSize = 11.sp) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Text("Logo Size: ${"%.1f".format(activePreset.logoScale)}x", color = c.textSecondary, style = MaterialTheme.typography.labelMedium)
                    Slider(value = activePreset.logoScale, onValueChange = { activePreset = activePreset.copy(logoScale = it) }, valueRange = 0.5f..1.8f)
                    Text("Logo Opacity: ${(activePreset.logoOpacity * 100).toInt()}%", color = c.textSecondary, style = MaterialTheme.typography.labelMedium)
                    Slider(value = activePreset.logoOpacity, onValueChange = { activePreset = activePreset.copy(logoOpacity = it) }, valueRange = 0.2f..1.0f)
                }
            }

            // Brand Text & Watermark Section
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("BRAND TEXT & WATERMARK", style = MaterialTheme.typography.labelSmall, color = c.accent, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = activePreset.brandText,
                        onValueChange = { activePreset = activePreset.copy(brandText = it) },
                        label = { Text("Channel Handle / Brand Text (e.g. @MachiFactu)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0xFFFFFFFFL, 0xFFFACC15L, 0xFF22D3EEL, 0xFF4ADE80L).forEach { hex ->
                            Surface(
                                onClick = { activePreset = activePreset.copy(brandTextColorHex = hex) },
                                shape = CircleShape,
                                color = Color(hex),
                                border = BorderStroke(if (activePreset.brandTextColorHex == hex) 3.dp else 1.dp, c.accent),
                                modifier = Modifier.size(30.dp)
                            ) {}
                        }
                    }
                    OutlinedTextField(
                        value = activePreset.watermarkText,
                        onValueChange = { activePreset = activePreset.copy(watermarkText = it) },
                        label = { Text("Watermark Text") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        WatermarkMode.entries.forEach { mode ->
                            FilterChip(
                                selected = activePreset.watermarkMode == mode,
                                onClick = { activePreset = activePreset.copy(watermarkMode = mode) },
                                label = { Text(mode.label) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (activePreset.watermarkMode != WatermarkMode.NONE) {
                        Text("Watermark Opacity: ${(activePreset.watermarkOpacity * 100).toInt()}%", color = c.textSecondary, style = MaterialTheme.typography.labelMedium)
                        Slider(value = activePreset.watermarkOpacity, onValueChange = { activePreset = activePreset.copy(watermarkOpacity = it) }, valueRange = 0.08f..0.60f)
                    }
                }
            }

            // Save Custom Preset
            Card(
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = c.surface),
                border = BorderStroke(1.dp, c.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = presetNameInput,
                        onValueChange = { presetNameInput = it },
                        label = { Text("Preset Name (e.g. Machi_Factu Kit)") },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true
                    )
                    Button(
                        onClick = {
                            val name = presetNameInput.trim().ifBlank { "Custom Kit ${presets.count { !it.isBuiltIn } + 1}" }
                            val newPreset = activePreset.copy(
                                id = "custom_${System.currentTimeMillis()}",
                                name = name,
                                isBuiltIn = false
                            )
                            repo.saveCustomPreset(newPreset)
                            presets = repo.loadAllPresets()
                            activePreset = newPreset
                            presetNameInput = ""
                            statusMsg = "Saved & activated '$name' for future clips!"
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = c.accent),
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                    ) {
                        Icon(Icons.Default.BookmarkAdd, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Save & Set as Active Brand Kit", fontWeight = FontWeight.Bold)
                    }
                    if (statusMsg.isNotBlank()) {
                        Text(statusMsg, color = c.success, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
