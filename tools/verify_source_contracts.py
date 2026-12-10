"""Static integration contract checks for DigiClips Pro 21.4.0."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
read = lambda p: (root / p).read_text(encoding="utf-8")
checks = {
    "package ID preserved": 'applicationId = "com.digiclips.pro"' in read("app/build.gradle.kts"),
    "version 21.4.0 / code 32": 'versionCode = 32' in read("app/build.gradle.kts") and 'versionName = "21.4.0"' in read("app/build.gradle.kts"),
    "recovered scorer connected to Pro importer": "analyze_extracted_info" in read("app/src/main/python/stream_analyzer.py"),
    "recovered clips returned in import contract": '"foundation_clips"' in read("app/src/main/python/stream_analyzer.py"),
    "Kotlin pipeline consumes recovered clips": 'optJSONArray("foundation_clips")' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "discovery fuses recovered moment evidence": 'kind == "foundation_moment"' in read("app/src/main/java/com/digiclips/pro/ai/HighlightDiscovery.kt"),
    "audio analysis cache is active": "AudioAnalysisCache" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "job state uses atomic move": "StandardCopyOption.ATOMIC_MOVE" in read("app/src/main/java/com/digiclips/pro/service/PipelineJobStore.kt"),
    "ASR profile selection is duration-aware": "AsrModelSelector.choose" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "recovered live capture APIs exposed": "capture_live_clip" in read("app/src/main/python/foundation_adapter.py"),
    "live chat spike route is wired into Android service": "capture_live_on_hype" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "local ASR transcript uses recovered scorer": "analyze_transcript_cues" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "selected VOD windows requested after final ranking": "download_selected_windows" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "selected VOD windows muxed for Media3": "SelectiveWindowMuxer.mux" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "recovered transcript NLP fallback active without llama.cpp": "llm_analyzer.find_viral_moments" in read("app/src/main/python/foundation_adapter.py"),
    "VOD metadata preflight reused to avoid duplicate extraction": "consume_checked_info" in read("app/src/main/python/stream_analyzer.py"),
    "VOD format metadata shared with selective downloader": "cache_extracted_info(url, info)" in read("app/src/main/python/stream_analyzer.py"),
    "cache tests included": (root / "app/src/test/java/com/digiclips/pro/AudioAnalysisCacheTest.kt").exists(),
    "foundation fusion tests included": "recoveredFoundationMoment" in read("app/src/test/java/com/digiclips/pro/HighlightDiscoveryTest.kt"),
}
for label, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + label)
if not all(checks.values()):
    raise SystemExit(1)
print(f"STATIC CONTRACT CHECKS: {len(checks)}/{len(checks)} PASS")
