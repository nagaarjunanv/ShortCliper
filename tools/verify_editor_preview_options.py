"""Static regression contracts for the 21.5.6 editor preview and Results actions.
These checks verify source wiring only; they do not replace Android runtime/screenshot tests.
"""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
editor = (root / 'app/src/main/java/com/digiclips/pro/ui/ClipStudioEditorScreen.kt').read_text()
results = (root / 'app/src/main/java/com/digiclips/pro/ui/ResultsScreen.kt').read_text()
main = (root / 'app/src/main/java/com/digiclips/pro/ui/MainActivity.kt').read_text()
exporter = (root / 'app/src/main/java/com/digiclips/pro/video/Media3Clipper.kt').read_text()
checks = {
    'export preview handles every canvas layout': all(f'CanvasLayoutMode.{x}' in editor[editor.index('if (showExportPreview)'):] for x in ['BLUR_BG','FILL_BG','FULL_CROP','GAMING_SPLIT','FACE_TRACK','DUAL_PIP','CINEMA_FIT']),
    'preview follows portrait or landscape output aspect': 'if (state.isVertical916) 132.dp else 220.dp' in editor and 'if (state.isVertical916) 170.dp else 290.dp' in editor,
    'Face Track center control moves the preview crop': editor.count('state.faceTrackCenterX.coerceIn(0.15f, 0.85f)') >= 2,
    'hook position and scale are reflected in export preview': 'state.hookPosX' in editor[editor.index('if (showExportPreview)'):] and 'state.hookScale' in editor[editor.index('if (showExportPreview)'):],
    'export preview dual PiP branch exists': 'CanvasLayoutMode.DUAL_PIP ->' in editor[editor.index('if (showExportPreview)'):],
    'export preview applies hook background toggle and color': 'state.showHookBackground' in editor[editor.index('if (showExportPreview)'):] and 'state.hookBgColorHex' in editor[editor.index('if (showExportPreview)'):],
    'export preview reflects selected filter': 'modalFilterTint' in editor and 'state.filterPreset' in editor[editor.index('if (showExportPreview)'):],
    'export preview reflects captions and caption background': 'state.captionsEnabled' in editor[editor.index('if (showExportPreview)'):] and 'state.showCaptionBackground' in editor[editor.index('if (showExportPreview)'):],
    'export preview reflects brand and watermark overlays': 'state.brandLogoUriString' in editor and 'state.watermarkMode' in editor[editor.index('if (showExportPreview)'):],
    'export renderer supports all layout modes': all(f'CanvasLayoutMode.{x}' in exporter for x in ['BLUR_BG','FILL_BG','FULL_CROP','GAMING_SPLIT','FACE_TRACK','DUAL_PIP','CINEMA_FIT']),
    'save action has icon': 'Icons.Filled.SaveAlt' in results and 'Save to Gallery' in results,
    'edit action has icon': 'Icons.Filled.Edit' in results and 'Edit Clip in Studio' in results,
    'SRT export callback and UI removed': 'onExportSrt' not in results and 'Export .SRT' not in results and '.srt' not in main.lower(),
    'caption cues remain in-app after SRT removal': 'CueClipper.clipCuesToWindow' in main,
}
for label, ok in checks.items():
    print(('PASS' if ok else 'FAIL') + ': ' + label)
print(f'EDITOR PREVIEW / RESULTS CONTRACTS: {sum(checks.values())}/{len(checks)} PASS')
raise SystemExit(0 if all(checks.values()) else 1)
