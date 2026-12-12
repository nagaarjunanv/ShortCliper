"""Static integration contract checks for DigiClips Pro 21.5.1."""
from pathlib import Path

root = Path(__file__).resolve().parents[1]
read = lambda p: (root / p).read_text(encoding="utf-8")
checks = {
    "package ID preserved": 'applicationId = "com.digiclips.pro"' in read("app/build.gradle.kts"),
    "version 21.5.1 / code 34": 'versionCode = 34' in read("app/build.gradle.kts") and 'versionName = "21.5.1"' in read("app/build.gradle.kts"),
    "recovered scorer connected to Pro importer": "analyze_extracted_info" in read("app/src/main/python/stream_analyzer.py"),
    "recovered clips returned in import contract": '"foundation_clips"' in read("app/src/main/python/stream_analyzer.py"),
    "Kotlin pipeline consumes recovered clips": 'optJSONArray("foundation_clips")' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "discovery fuses recovered moment evidence": 'kind == "foundation_moment"' in read("app/src/main/java/com/digiclips/pro/ai/HighlightDiscovery.kt"),
    "audio analysis cache is active": "AudioAnalysisCache" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "job state uses atomic move": "StandardCopyOption.ATOMIC_MOVE" in read("app/src/main/java/com/digiclips/pro/service/PipelineJobStore.kt"),
    "ASR profile selection is duration-aware": "AsrModelSelector.choose" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "recovered live capture APIs exposed": "capture_live_clip" in read("app/src/main/python/foundation_adapter.py"),
    "live chat is polled in Android service and captured on spike": all(x in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt") for x in ["start_live_monitoring", "poll_live_chat", "capture_live_clip", "stop_live_monitoring"]),
    "local route uses APK recovered moments as primary when available": "if (useRecoveredLocalPrimary)" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt") and "APK-local-primary=" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "local Qwen ranker is fallback only when APK local moments are unavailable": "else if (llmModel != null && candidateIds.isNotEmpty() && allCues.isNotEmpty())" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "APK VOD selected windows requested after metadata-only analysis": 'callAttr("analyze_metadata"' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt") and 'callAttr("download_selected_windows"' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "selected VOD windows muxed for Media3": "SelectiveWindowMuxer.mux" in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "recovered transcript NLP fallback active without llama.cpp": "llm_analyzer.find_viral_moments" in read("app/src/main/python/foundation_adapter.py"),
    "VOD metadata preflight reused to avoid duplicate extraction": "consume_checked_info" in read("app/src/main/python/stream_analyzer.py"),
    "VOD format metadata shared with selective downloader": "cache_extracted_info(url, info)" in read("app/src/main/python/stream_analyzer.py"),
    "cache tests included": (root / "app/src/test/java/com/digiclips/pro/AudioAnalysisCacheTest.kt").exists(),
    "foundation fusion tests included": "recoveredFoundationMoment" in read("app/src/test/java/com/digiclips/pro/HighlightDiscoveryTest.kt"),
    "visible Local VOD Live source selector": all(x in read("app/src/main/java/com/digiclips/pro/ui/MainActivity.kt") for x in ["SourceMode.LOCAL", "SourceMode.YOUTUBE_VOD", "SourceMode.LIVE_STREAM"]),
    "VOD route uses APK-native pipeline before Pro ranking": '"YOUTUBE_VOD" -> { runRecoveredVodJob(job, jobStore); return }' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "VOD metadata analysis precedes selected-window download": read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt").find('callAttr("analyze_metadata"') < read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt").find('callAttr("download_selected_windows"'),
    "Live route uses APK-native capture path": '"LIVE_STREAM" -> { runRecoveredLiveJob(job, jobStore); return }' in read("app/src/main/java/com/digiclips/pro/service/ClipPipelineService.kt"),
    "APK native downloader attempts selected windows for every duration": 'force_windowed=True' in read("app/src/main/python/foundation/clipper_engine.py"),
    "source mode persists across service restart": 'sourceModeName = o.optString("sourceModeName"' in read("app/src/main/java/com/digiclips/pro/service/PipelineJobStore.kt"),
}
for label, ok in checks.items():
    print(("PASS" if ok else "FAIL") + ": " + label)
if not all(checks.values()):
    raise SystemExit(1)
print(f"STATIC CONTRACT CHECKS: {len(checks)}/{len(checks)} PASS")
