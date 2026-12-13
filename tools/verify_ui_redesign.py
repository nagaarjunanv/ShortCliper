"""Regression contracts for the 21.5.3 creator-workspace UI."""
from pathlib import Path
root = Path(__file__).resolve().parents[1]
main = (root / 'app/src/main/java/com/digiclips/pro/ui/MainActivity.kt').read_text()
theme = (root / 'app/src/main/java/com/digiclips/pro/ui/StudioTheme.kt').read_text()
pipeline = (root / 'app/src/main/java/com/digiclips/pro/ui/PipelineScreen.kt').read_text()
checks = {
    'new creator workspace header': 'CREATOR WORKSPACE' in main and 'Make your next\\nstandout moment.' in main,
    'three source modes remain visible': all(x in main for x in ['SourceMode.LOCAL', 'SourceMode.YOUTUBE_VOD', 'SourceMode.LIVE_STREAM']),
    'local picker uses document picker': 'ActivityResultContracts.OpenDocument()' in main and 'videoPicker.launch(arrayOf("video/*"))' in main,
    'URI permission is persisted defensively': 'takePersistableUriPermission' in main and 'runCatching' in main,
    'metadata retriever released on success and failure': 'finally {' in main and 'retriever.release()' in main,
    'clip count choices 1 through 5 retained': '(1..5).forEach' in main,
    'clip duration presets retained': 'listOf(20, 30, 40, 60)' in main,
    'portrait and landscape output retained': 'config.isVertical916' in main and '9:16 Shorts' in main and '16:9 Wide' in main,
    'all export resolutions remain selectable': 'ExportResolution.entries.forEach' in main,
    'caption toggle and language choices retained': 'config.captionsEnabled' in main and 'CaptionLanguage.entries.forEach' in main,
    'hook toggle and custom hook retained': 'config.hookEnabled' in main and 'config.customHookText' in main,
    'five highlight colours retained': all(x in main for x in ['Yellow', 'Cyan', 'White', 'Lime', 'Amber']),
    'AI Brain and Brand Studio shortcuts retained': 'onOpenModels' in main and 'onOpenBrandStudio' in main,
    'history/projects shortcut retained': 'onOpenHistory' in main and 'Projects' in main,
    'dark and light theme toggle retained': 'onToggleTheme' in main and 'isDarkStudio' in main,
    'creative controls can be expanded/collapsed': 'showCreativeSettings' in main and 'Customize' in main,
    'primary action blocks blank remote URL': 'enabled = sourceMode == SourceMode.LOCAL || videoUrl.isNotBlank()' in main,
    'error state remains visible': 'if (errorText.isNotBlank())' in main,
    'three-stage progress screen remains': all(x in pipeline for x in ['Prepare footage', 'Find the best moments', 'Create your clips']),
    'premium graphite and blue theme updated': '0xFF0B0E13' in theme and '0xFF8AA8FF' in theme,
}
for name, ok in checks.items():
    print(('PASS' if ok else 'FAIL') + ': ' + name)
print(f'UI REDESIGN CONTRACTS: {sum(checks.values())}/{len(checks)} PASS')
raise SystemExit(0 if all(checks.values()) else 1)
