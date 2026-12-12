from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ui = (ROOT / "app/src/main/java/com/digiclips/pro/ui/ClipStudioEditorScreen.kt").read_text()
history = (ROOT / "app/src/main/java/com/digiclips/pro/history/HistoryRepository.kt").read_text()
models = (ROOT / "app/src/main/java/com/digiclips/pro/editor/CropRectEditor.kt").read_text()
editor_models = (ROOT / "app/src/main/java/com/digiclips/pro/editor/EditorModels.kt").read_text()
clipper = (ROOT / "app/src/main/java/com/digiclips/pro/video/Media3Clipper.kt").read_text()
checks = {
    "main preview applies human crop": "GamingCropPreviewPlayer(blurBgPlayer, state.gamingHumanRect" in ui,
    "main preview applies game crop": "GamingCropPreviewPlayer(exoPlayer, state.gamingGameRect" in ui,
    "top/bottom order is honored": "if (state.gamingHumanOnTop)" in ui,
    "split ratio controls preview height": "gamingTopSplitRatio.coerceIn(0.25f, 0.60f)" in ui,
    "export confirmation previews gaming layout": "if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT)" in ui,
    "preview uses source video dimensions": "player.videoSize" in ui,
    "all eight resize handles exist": all(f"CropResizeHandle.{name}" in ui for name in ["TOP_LEFT", "TOP", "TOP_RIGHT", "LEFT", "RIGHT", "BOTTOM_LEFT", "BOTTOM", "BOTTOM_RIGHT"]),
    "crop movement clamps": "fun move(" in models and "coerceIn(0f, 1f - width)" in models,
    "crop resizing clamps": "fun resize(" in models and "MIN_WIDTH" in models and "MIN_HEIGHT" in models,
    "gaming crop is persisted": 'put("gamingHumanRect"' in history and 'put("gamingGameRect"' in history,
    "gaming crop is restored": 'co.optJSONObject("gamingHumanRect")' in history and 'co.optJSONObject("gamingGameRect")' in history,
    "split orientation is persisted": 'put("gamingHumanOnTop"' in history and 'co.optBoolean("gamingHumanOnTop"' in history,
    "all layout mode crop inputs reach export": "toMedia3Crop(state.gamingGameRect)" in clipper and "toMedia3Crop(state.gamingHumanRect)" in clipper,
    "motion keyframes applied to both gaming tracks": clipper.count("buildMotionEffect(state.motionKeyframes)") >= 2,
    "every ClipEditorState field is included in history serialization": all(field in history for field in __import__("re").findall(r"^\s*val\s+(\w+)\s*:", editor_models[editor_models.index("data class ClipEditorState"):editor_models.index("data class GeneratedClipCandidate")], __import__("re").M)),
}
for label, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + label)
print(f"GAMING EDITOR CHECKS: {sum(checks.values())}/{len(checks)} PASS")
raise SystemExit(0 if all(checks.values()) else 1)
