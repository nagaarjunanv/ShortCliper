from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
ui = (ROOT / "app/src/main/java/com/digiclips/pro/ui/ClipStudioEditorScreen.kt").read_text()
history = (ROOT / "app/src/main/java/com/digiclips/pro/history/HistoryRepository.kt").read_text()
models = (ROOT / "app/src/main/java/com/digiclips/pro/editor/CropRectEditor.kt").read_text()
editor_models = (ROOT / "app/src/main/java/com/digiclips/pro/editor/EditorModels.kt").read_text()
clipper = (ROOT / "app/src/main/java/com/digiclips/pro/video/Media3Clipper.kt").read_text()
pipeline = (ROOT / "app/src/main/java/com/digiclips/pro/ui/PipelineScreen.kt").read_text()
checks = {
    "main preview applies human crop": "GamingCropPreviewPlayer(blurBgPlayer, state.gamingHumanRect" in ui,
    "main preview applies game crop": "GamingCropPreviewPlayer(exoPlayer, state.gamingGameRect" in ui,
    "top/bottom order is honored": "if (state.gamingHumanOnTop)" in ui,
    "split ratio controls preview height": "gamingTopSplitRatio.coerceIn(0.25f, 0.60f)" in ui,
    "export confirmation previews gaming layout": "if (state.layoutMode == CanvasLayoutMode.GAMING_SPLIT)" in ui,
    "preview uses source video dimensions": "player.videoSize" in ui,
    "transformed gaming preview uses TextureView-backed PlayerView": "inflate(R.layout.player_view_texture" in ui,
    "gesture handling resolves move or resize from one pointer stream": "selectedHandle = when" in ui and "CropRectEditor.resize(latest, handle" in ui,
    "all eight resize handles exist": all(f"CropResizeHandle.{name}" in ui for name in ["TOP_LEFT", "TOP", "TOP_RIGHT", "LEFT", "RIGHT", "BOTTOM_LEFT", "BOTTOM", "BOTTOM_RIGHT"]),
    "crop normalization repairs corrupt saved rectangles": "fun normalize(" in models and "isFinite()" in models,
    "crop movement clamps": "fun move(" in models and "coerceIn(0f, 1f - width)" in models,
    "crop resizing clamps": "fun resize(" in models and "MIN_WIDTH" in models and "MIN_HEIGHT" in models,
    "gaming crop is persisted": 'put("gamingHumanRect"' in history and 'put("gamingGameRect"' in history,
    "gaming crop is restored": 'co.optJSONObject("gamingHumanRect")' in history and 'co.optJSONObject("gamingGameRect")' in history,
    "split orientation is persisted": 'put("gamingHumanOnTop"' in history and 'co.optBoolean("gamingHumanOnTop"' in history,
    "all crop inputs reach export": "toMedia3Crop(state.gamingGameRect)" in clipper and "toMedia3Crop(state.gamingHumanRect)" in clipper,
    "export normalizes legacy or invalid crop data": "val safe = CropRectEditor.normalize(r)" in clipper,
    "preview normalizes the same crop data": "val safeCrop = CropRectEditor.normalize(crop)" in ui,
    "motion keyframes applied to both gaming tracks": clipper.count("buildMotionEffect(state.motionKeyframes)") >= 2,
    "pipeline presents exactly three stages": pipeline.count('"Prepare footage"') == 1 and pipeline.count('"Find the best moments"') == 1 and pipeline.count('"Create your clips"') == 1,
    "internal stages 1 and 2 map to preparation": "1, 2 -> 1" in pipeline,
    "pipeline mini-game removed": "Pass The Time" not in pipeline and "miniGameScore" not in pipeline,
    "all ClipEditorState fields remain serialized": all(field in history for field in __import__("re").findall(r"^\s*val\s+(\w+)\s*:", editor_models[editor_models.index("data class ClipEditorState"):editor_models.index("data class GeneratedClipCandidate")], __import__("re").M)),
}
for label, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + label)
print(f"GAMING + UX CHECKS: {sum(checks.values())}/{len(checks)} PASS")
raise SystemExit(0 if all(checks.values()) else 1)
