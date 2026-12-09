package com.digiclips.pro.editor

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class BrandPreset(
    val id: String,
    val name: String,
    val logoUriString: String = "",
    val logoShape: BrandLogoShape = BrandLogoShape.SQUARE,
    val logoCorner: FacecamCorner = FacecamCorner.TOP_LEFT,
    val logoScale: Float = 1.0f,
    val logoOpacity: Float = 0.92f,
    val brandText: String = "",
    val brandTextColorHex: Long = 0xFFFFFFFF,
    val brandTextPosY: Float = 0.90f,
    val watermarkText: String = "",
    val watermarkMode: WatermarkMode = WatermarkMode.NONE,
    val watermarkOpacity: Float = 0.22f,
    val isBuiltIn: Boolean = false
) {
    fun applyTo(state: ClipEditorState): ClipEditorState = state.copy(
        brandLogoUriString = logoUriString,
        brandLogoShape = logoShape,
        brandLogoCorner = logoCorner,
        brandLogoScale = logoScale,
        brandLogoOpacity = logoOpacity,
        brandText = brandText,
        brandTextColorHex = brandTextColorHex,
        brandTextPosY = brandTextPosY,
        watermarkText = watermarkText,
        watermarkMode = watermarkMode,
        watermarkOpacity = watermarkOpacity
    )

    companion object {
        fun fromEditorState(id: String, name: String, state: ClipEditorState): BrandPreset = BrandPreset(
            id = id,
            name = name,
            logoUriString = state.brandLogoUriString,
            logoShape = state.brandLogoShape,
            logoCorner = state.brandLogoCorner,
            logoScale = state.brandLogoScale,
            logoOpacity = state.brandLogoOpacity,
            brandText = state.brandText,
            brandTextColorHex = state.brandTextColorHex,
            brandTextPosY = state.brandTextPosY,
            watermarkText = state.watermarkText,
            watermarkMode = state.watermarkMode,
            watermarkOpacity = state.watermarkOpacity,
            isBuiltIn = false
        )
    }
}

object BrandKitSerializer {
    fun toJson(presets: List<BrandPreset>): String {
        val arr = JSONArray()
        presets.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("logoUriString", p.logoUriString)
                put("logoShape", p.logoShape.name)
                put("logoCorner", p.logoCorner.name)
                put("logoScale", p.logoScale.toDouble())
                put("logoOpacity", p.logoOpacity.toDouble())
                put("brandText", p.brandText)
                put("brandTextColorHex", p.brandTextColorHex)
                put("brandTextPosY", p.brandTextPosY.toDouble())
                put("watermarkText", p.watermarkText)
                put("watermarkMode", p.watermarkMode.name)
                put("watermarkOpacity", p.watermarkOpacity.toDouble())
            })
        }
        return arr.toString()
    }

    fun fromJson(raw: String): List<BrandPreset> {
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                BrandPreset(
                    id = o.optString("id", "preset_$i"),
                    name = o.optString("name", "Custom Brand"),
                    logoUriString = o.optString("logoUriString", ""),
                    logoShape = runCatching { BrandLogoShape.valueOf(o.optString("logoShape", "SQUARE")) }.getOrDefault(BrandLogoShape.SQUARE),
                    logoCorner = runCatching { FacecamCorner.valueOf(o.optString("logoCorner")) }.getOrDefault(FacecamCorner.TOP_LEFT),
                    logoScale = o.optDouble("logoScale", 1.0).toFloat().coerceIn(0.4f, 2.0f),
                    logoOpacity = o.optDouble("logoOpacity", 0.92).toFloat().coerceIn(0.1f, 1.0f),
                    brandText = o.optString("brandText", ""),
                    brandTextColorHex = o.optLong("brandTextColorHex", 0xFFFFFFFF),
                    brandTextPosY = o.optDouble("brandTextPosY", 0.90).toFloat().coerceIn(0.08f, 0.94f),
                    watermarkText = o.optString("watermarkText", ""),
                    watermarkMode = runCatching { WatermarkMode.valueOf(o.optString("watermarkMode")) }.getOrDefault(WatermarkMode.NONE),
                    watermarkOpacity = o.optDouble("watermarkOpacity", 0.22).toFloat().coerceIn(0.05f, 0.7f),
                    isBuiltIn = false
                )
            }
        }.getOrDefault(emptyList())
    }
}

class BrandKitRepository(context: Context) {
    private val prefs = context.getSharedPreferences("digiclips_brand_kit", Context.MODE_PRIVATE)

    val builtInPresets: List<BrandPreset> = listOf(
        BrandPreset(
            id = "builtin_creator_clean",
            name = "Creator Clean",
            brandText = "@yourchannel",
            brandTextColorHex = 0xFFFFFFFF,
            brandTextPosY = 0.91f,
            watermarkText = "@yourchannel",
            watermarkMode = WatermarkMode.CORNER,
            watermarkOpacity = 0.28f,
            isBuiltIn = true
        ),
        BrandPreset(
            id = "builtin_neon_gold",
            name = "Gold Viral",
            brandText = "FOLLOW FOR MORE",
            brandTextColorHex = 0xFFFACC15,
            brandTextPosY = 0.89f,
            watermarkText = "DIGICLIPS",
            watermarkMode = WatermarkMode.TILED,
            watermarkOpacity = 0.14f,
            isBuiltIn = true
        ),
        BrandPreset(
            id = "builtin_minimal",
            name = "No Brand",
            isBuiltIn = true
        )
    )

    fun loadAllPresets(): List<BrandPreset> {
        val custom = BrandKitSerializer.fromJson(prefs.getString("custom_presets", "") ?: "")
        return custom + builtInPresets
    }

    fun getActivePreset(): BrandPreset {
        val all = loadAllPresets()
        val activeId = prefs.getString("active_preset_id", null)
        return all.firstOrNull { it.id == activeId } ?: builtInPresets.last()
    }

    fun setActivePresetId(id: String) {
        prefs.edit().putString("active_preset_id", id).apply()
    }

    fun saveCustomPreset(preset: BrandPreset) {
        val existing = BrandKitSerializer.fromJson(prefs.getString("custom_presets", "") ?: "")
            .filterNot { it.id == preset.id }
        val updated = listOf(preset.copy(isBuiltIn = false)) + existing
        prefs.edit()
            .putString("custom_presets", BrandKitSerializer.toJson(updated.take(15)))
            .putString("active_preset_id", preset.id)
            .apply()
    }

    fun deleteCustomPreset(id: String) {
        val existing = BrandKitSerializer.fromJson(prefs.getString("custom_presets", "") ?: "")
            .filterNot { it.id == id }
        prefs.edit().putString("custom_presets", BrandKitSerializer.toJson(existing)).apply()
    }
}
