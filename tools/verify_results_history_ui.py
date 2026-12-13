from pathlib import Path
root = Path(__file__).resolve().parents[1]
history = (root / 'app/src/main/java/com/digiclips/pro/ui/HistoryScreen.kt').read_text()
results = (root / 'app/src/main/java/com/digiclips/pro/ui/ResultsScreen.kt').read_text()
checks = {
    'history default is compact': 'Text("Run checks"' in history and 'Text(if (expanded) "Less" else "Details")' in history,
    'history shows concise clip count': '"${run.clips.size} clip' in history,
    'history does not show full stage details by default': 'AnimatedVisibility(visible = expanded)' in history,
    'delete all requires confirmation': 'showDeleteAllConfirm' in history and 'Delete all history?' in history,
    'single delete requires confirmation': 'pendingDeleteIds' in history and 'Delete selected history?' in history,
    'history selection pruned after records change': 'selectedIds = selectedIds.intersect(validIds)' in history,
    'history preserves exported videos on deletion': 'Exported videos are not deleted' in history,
    'results uses compact clip notes': 'CLIP NOTES' in results and 'View AI analysis' in results,
    'AI detail is optional': 'AnimatedVisibility(visible = showAiNotes)' in results,
    'YouTube brand mark is drawn': 'SharePlatform.YOUTUBE' in results and 'PlatformMark' in results,
    'Instagram brand mark is drawn': 'SharePlatform.INSTAGRAM' in results and 'drawCircle(Color.White' in results,
    'share target fallback remains': 'intent.setPackage(null)' in results,
    'missing rendered file is handled': 'Rendered clip is missing or empty' in results,
    'gallery save remains and SRT export is removed': 'onSaveToGallery(active)' in results and 'onExportSrt' not in results and 'Export .SRT' not in results,
    'studio edit remains available': 'onEditInStudio(active)' in results,
}
for label, ok in checks.items(): print(('PASS' if ok else 'FAIL') + ': ' + label)
print(f'HISTORY + RESULTS UI: {sum(checks.values())}/{len(checks)} PASS')
raise SystemExit(0 if all(checks.values()) else 1)
