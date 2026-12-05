package com.digiclips.pro.editor

enum class CanvasLayoutMode(val label: String) {
    BLUR_BG("Blur BG"),
    FILL_BG("Fill Color"),
    FULL_CROP("Full Crop"),
    GAMING_SPLIT("Gaming Layout"),
    FACE_TRACK("Face Track")
}

enum class FacecamCorner(val label: String) {
    TOP_LEFT("Top-Left"),
    TOP_RIGHT("Top-Right"),
    BOTTOM_LEFT("Bottom-Left"),
    BOTTOM_RIGHT("Bottom-Right")
}

enum class ExportResolution(val label: String, val width: Int, val height: Int) {
    SD_480("480p (SD)", 480, 854),
    HD_720("720p (HD)", 720, 1280),
    FHD_1080("1080p (Full HD)", 1080, 1920)
}

enum class CaptionLanguage(val label: String, val whisperCode: String) {
    TANGLISH("Tanglish (Roman Tamil)", "ta"),
    TAMIL("Tamil (Native)", "ta"),
    HINGLISH("Roman English (Hinglish)", "hi"),
    ENGLISH("English (Clean)", "en")
}

enum class CaptionFont(val label: String, val assetFile: String) {
    INTER_BLACK("Inter Black (Viral Bold)", "fonts/Inter-Black.otf"),
    INTER_EXTRABOLD("Inter ExtraBold (Clean)", "fonts/Inter-ExtraBold.otf"),
    NOTO_SANS("Noto Sans Bold", "fonts/NotoSans-Bold.ttf"),
    NOTO_TAMIL("Noto Sans Tamil Bold", "fonts/NotoSansTamil-Bold.ttf"),
    NOTO_DEVANAGARI("Noto Sans Hindi/Devanagari", "fonts/NotoSansDevanagari-Bold.ttf")
}

enum class CaptionAnimation(val label: String, val subtitle: String) {
    POP_BOUNCE("Pop & Bounce", "Active word springs up 1.18x as spoken"),
    ONE_BY_ONE("One-By-One", "Ultra-punchy single word pop at center"),
    WORD_BUILD_UP("Word Build-Up", "Words appear sequentially in place")
}

data class ClipEditorState(
    val sourceUriString: String = "",
    val clipTitle: String = "Viral Clip #1",
    val totalDurationMs: Long = 30_000L,
    val startMs: Long = 0L,
    val endMs: Long = 30_000L,
    val playbackSpeed: Float = 1.0f,
    val isVertical916: Boolean = true,
    val layoutMode: CanvasLayoutMode = CanvasLayoutMode.BLUR_BG,
    val blurRadius: Float = 16f,
    val fillBgColorHex: Long = 0xFF000000,
    val facecamCorner: FacecamCorner = FacecamCorner.TOP_LEFT,
    val resolution: ExportResolution = ExportResolution.FHD_1080,
    val hookBannerEnabled: Boolean = true,
    val hookText: String = "WAIT FOR THE END! 😱🔥",
    val hookBgColorHex: Long = 0xFF141414,
    val hookTextColorHex: Long = 0xFFFACC15,
    val captionsEnabled: Boolean = true,
    val captionLanguage: CaptionLanguage = CaptionLanguage.TANGLISH,
    val captionFont: CaptionFont = CaptionFont.INTER_BLACK,
    val captionAnimation: CaptionAnimation = CaptionAnimation.POP_BOUNCE,
    val activeWordColorHex: Long = 0xFFFACC15,
    val inactiveWordColorHex: Long = 0xFFFFFFFF,
    val captionBgColorHex: Long = 0xCC000000
)
