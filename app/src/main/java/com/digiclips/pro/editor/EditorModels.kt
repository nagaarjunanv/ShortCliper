package com.digiclips.pro.editor

enum class CanvasLayoutMode(val label: String) {
    BLUR_BG("Blur BG"),
    FILL_BG("Fill Color"),
    FULL_CROP("Full Crop"),
    GAMING_SPLIT("Gaming Split"),
    FACE_TRACK("Face Track"),
    DUAL_PIP("Dual PiP"),
    CINEMA_FIT("Cinema 16:9 Fit")
}

enum class FacecamCorner(val label: String) {
    TOP_LEFT("Top-Left"),
    TOP_RIGHT("Top-Right"),
    BOTTOM_LEFT("Bottom-Left"),
    BOTTOM_RIGHT("Bottom-Right")
}

enum class BrandLogoShape(val label: String) {
    SQUARE("Square"),
    CIRCLE("Circle")
}

enum class WatermarkMode(val label: String) {
    NONE("Off"),
    CORNER("Corner Tag"),
    TILED("Tiled Subtle")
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
    WORD_BUILD_UP("Word Build-Up", "Words appear sequentially in place"),
    KARAOKE_GLOW("Karaoke Glow", "Active word illuminates in vivid contrast"),
    SLIDE_UP("Slide Up", "Lines glide upward with smooth fade"),
    NEON_PULSE("Neon Pulse", "Rhythmic pulse glow on every beat")
}

enum class VideoFilterPreset(val label: String) {
    NORMAL("Normal"),
    VIBRANT_POP("Vibrant Pop"),
    WARM_GOLDEN("Warm Golden"),
    COOL_CYBER("Cool Cyber"),
    DRAMATIC_BW("Dramatic B&W"),
    CRISP_BRIGHT("Crisp Bright")
}

enum class MotionKeyframeType(val label: String) {
    ZOOM_IN("Zoom In"),
    PUNCH_IN("Punch-In"),
    ZOOM_OUT("Zoom Out"),
    SHAKE("Impact Shake")
}

data class MotionKeyframe(
    /** Time relative to the start of the selected clip. */
    val timeMs: Long,
    val durationMs: Long = 650L,
    val type: MotionKeyframeType = MotionKeyframeType.PUNCH_IN,
    /** Zoom amount for PUNCH_IN/ZOOM_OUT (0.10 = 10%); normalized translation for SHAKE. */
    val strength: Float = 0.10f
)

data class ClipStoryboard(
    val hookLine: String = "",
    val hookContent: String = "",
    val mainContent: String = "",
    val ctaOrPayoff: String = "",
    val visualCue: String = ""
)

data class ClipEditorState(
    val sourceUriString: String = "",
    val clipTitle: String = "Viral Clip #1",
    val totalDurationMs: Long = 30_000L,
    val windowMinMs: Long = 0L,
    val windowMaxMs: Long = 30_000L,
    val startMs: Long = 0L,
    val endMs: Long = 30_000L,
    /** AI-recommended hook position in source time; independent from editable trim bounds. */
    val hookMarkerMs: Long? = null,
    val motionKeyframes: List<MotionKeyframe> = emptyList(),
    val playbackSpeed: Float = 1.0f,
    val isVertical916: Boolean = true,
    val layoutMode: CanvasLayoutMode = CanvasLayoutMode.BLUR_BG,
    val blurRadius: Float = 16f,
    val fillBgColorHex: Long = 0xFF000000,
    val facecamCorner: FacecamCorner = FacecamCorner.TOP_LEFT,
    val gamingTopSplitRatio: Float = 0.42f,
    val faceTrackCenterX: Float = 0.5f,
    val pipCorner: FacecamCorner = FacecamCorner.TOP_RIGHT,
    val pipScale: Float = 0.34f,
    val resolution: ExportResolution = ExportResolution.HD_720,
    val hookBannerEnabled: Boolean = true,
    val hookText: String = "WAIT FOR THE END! 😱🔥",
    val hookFont: CaptionFont = CaptionFont.INTER_BLACK,
    val hookBgColorHex: Long = 0xFF141414,
    val showHookBackground: Boolean = false,
    val hookTextColorHex: Long = 0xFFFACC15,
    val hookPosX: Float = 0.5f,
    val hookPosY: Float = 0.14f,
    val hookScale: Float = 1.0f,
    val captionsEnabled: Boolean = true,
    val forceUppercase: Boolean = true,
    val captionLanguage: CaptionLanguage = CaptionLanguage.TANGLISH,
    val captionFont: CaptionFont = CaptionFont.INTER_BLACK,
    val captionAnimation: CaptionAnimation = CaptionAnimation.POP_BOUNCE,
    val activeWordColorHex: Long = 0xFFFACC15,
    val inactiveWordColorHex: Long = 0xFFFFFFFF,
    val showCaptionBackground: Boolean = false,
    val captionBgColorHex: Long = 0x99000000,
    val captionPosY: Float = 0.76f,
    val captionScale: Float = 1.0f,
    val badgeEnabled: Boolean = false,
    val badgeText: String = "VIRAL MOMENT",
    val badgeColorHex: Long = 0xFFEF4444,
    val badgePosX: Float = 0.78f,
    val badgePosY: Float = 0.24f,
    val badgeScale: Float = 1.0f,
    val filterPreset: VideoFilterPreset = VideoFilterPreset.NORMAL,
    // Brand Studio fields
    val brandLogoUriString: String = "",
    val brandLogoShape: BrandLogoShape = BrandLogoShape.SQUARE,
    val brandLogoCorner: FacecamCorner = FacecamCorner.TOP_LEFT,
    val brandLogoScale: Float = 1.0f,
    val brandLogoOpacity: Float = 0.92f,
    val brandText: String = "",
    val brandTextColorHex: Long = 0xFFFFFFFF,
    val brandTextPosY: Float = 0.90f,
    val watermarkText: String = "",
    val watermarkMode: WatermarkMode = WatermarkMode.NONE,
    val watermarkOpacity: Float = 0.22f
)

data class GeneratedClipCandidate(
    val index: Int,
    val editorState: ClipEditorState,
    val viralScore: Int,
    val summary: String,
    val whyViral: String,
    val hashtags: String,
    val storyboard: ClipStoryboard = ClipStoryboard()
)
