package com.digiclips.pro

import com.digiclips.pro.editor.BrandKitSerializer
import com.digiclips.pro.editor.BrandLogoShape
import com.digiclips.pro.editor.BrandPreset
import com.digiclips.pro.editor.ClipEditorState
import com.digiclips.pro.editor.FacecamCorner
import com.digiclips.pro.editor.WatermarkMode
import org.junit.Assert.assertEquals
import org.junit.Test

class BrandKitSerializationTest {
    @Test
    fun roundTripsBrandPresetsAndAppliesToEditorState() {
        val preset = BrandPreset(
            id = "machi_kit",
            name = "Machi_Factu",
            logoUriString = "content://media/logo/12",
            logoShape = BrandLogoShape.CIRCLE,
            logoCorner = FacecamCorner.TOP_RIGHT,
            logoScale = 1.25f,
            logoOpacity = 0.85f,
            brandText = "@Machi_Factu",
            brandTextColorHex = 0xFFFACC15L,
            brandTextPosY = 0.88f,
            watermarkText = "Machi_Factu",
            watermarkMode = WatermarkMode.TILED,
            watermarkOpacity = 0.18f
        )
        val json = BrandKitSerializer.toJson(listOf(preset))
        val parsed = BrandKitSerializer.fromJson(json)
        assertEquals(1, parsed.size)
        val restored = parsed.first()
        assertEquals(preset.name, restored.name)
        assertEquals(BrandLogoShape.CIRCLE, restored.logoShape)
        assertEquals(FacecamCorner.TOP_RIGHT, restored.logoCorner)
        assertEquals(WatermarkMode.TILED, restored.watermarkMode)

        val applied = restored.applyTo(ClipEditorState())
        assertEquals("@Machi_Factu", applied.brandText)
        assertEquals("content://media/logo/12", applied.brandLogoUriString)
        assertEquals(BrandLogoShape.CIRCLE, applied.brandLogoShape)
        assertEquals(WatermarkMode.TILED, applied.watermarkMode)
    }
}
