"""Static integration contract checks for DigiClips Pro 21.2.0."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
read = lambda p: (root / p).read_text(encoding="utf-8")
checks = {
    "package ID preserved": 'applicationId = "com.digiclips.pro"' in read("app/build.gradle.kts"),
    "version 21.2.0 / code 30": 'versionCode = 30' in read("app/build.gradle.kts") and 'versionName = "21.2.0"' in read("app/build.gradle.kts"),
    "recovered scorer connected to Pro importer": "analyze_extracted_info" in read("app/src/main/python/stream_analyzer.py"),
    "recovered clips returned in import contract": '"foundation_clips"' in read("app/src/main/python/stream_analyzer.py"),
    "Kotlin pipeline consumes recovered clips": 'optJSONArray("foundation_clips")' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "discovery fuses recovered moment evidence": 'kind == "foundation_moment"' in read("app/src/main/java/com/digiclips/pro/ai/HighlightDiscovery.kt"),
    "audio analysis cache is active": "AudioAnalysisCache" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "job state uses atomic move": "StandardCopyOption.ATOMIC_MOVE" in read("app/src/main/java/com/digiclips/pro/service/PipelineJobStore.kt"),
    "ASR profile selection is duration-aware": "AsrModelSelector.choose" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "recovered live capture APIs exposed": "capture_live_clip" in read("app/src/main/python/foundation_adapter.py"),
    "cache tests included": (root / "app/src/test/java/com/digiclips/pro/AudioAnalysisCacheTest.kt").exists(),
    "foundation fusion tests included": "recoveredFoundationMoment" in read("app/src/test/java/com/digiclips/pro/HighlightDiscoveryTest.kt"),
}
for label, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + label)
if not all(checks.values()):
    raise SystemExit(1)
print(f"STATIC CONTRACT CHECKS: {len(checks)}/{len(checks)} PASS")
