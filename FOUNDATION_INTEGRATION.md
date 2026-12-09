# DigiClips Pro 21.1.0 — APK foundation integration notes

## Inputs

- Working APK bundle: DigiClips 1.0.15 (`com.digirg.digiclips`, versionCode 16).
- DigiClips Pro source baseline: v21 (`com.digiclips.pro`, versionCode 28).

The package IDs are intentionally not changed. The resulting DigiClips Pro app remains `com.digiclips.pro`; it is not an update-compatible replacement for the separately packaged `com.digirg.digiclips` APK.

## Recovered foundation code added

The four recoverable Python modules from the APK's Chaquopy `app.imy` archive are included under `app/src/main/python/foundation/`:

- `clipper_engine.py`: URL normalization, metadata/subtitle discovery, transcript candidate scoring, HLS/DASH window downloading.
- `live_stream_engine.py`: live-stream validation, live-chat monitoring and native HLS fragment capture.
- `llm_analyzer.py`: optional GGUF/llama.cpp transcript reasoning.
- `transcription_helper.py`: PCM and subtitle helper functions.

`app/src/main/python/foundation_adapter.py` exposes isolated entry points for metadata analysis, selected-window download and live preview. It creates dedicated subdirectories because the recovered metadata analyzer clears its own output directory.

## What is active in the current app

The existing v21 `ClipPipelineService` continues to use `stream_analyzer.download_youtube_video` for full-source acquisition, followed by the v21 on-device audio transcription, visual-signal extraction, AI ranking and Media3 rendering. This is deliberate: the current local pipeline needs the complete source timeline for its audio/visual analysis and editor source mapping.

The recovered metadata-first/window-download API is packaged and callable, but it is not silently substituted into the current full-source pipeline. A correct switch requires a timeline-aware multi-window source model and a renderer that maps every downloaded window back to its original source timestamps.

The recovered `llm_analyzer.py` expects `llama_cpp`, which is not installed by the current Chaquopy requirements. It is preserved as reference/optional code and is not represented as the active LLM runtime. DigiClips Pro's existing Kotlin LiteRT LLM path remains the active AI Brain integration.

## DigiClips Pro fixes included in this update

1. Brand preset round-tripping now preserves `logoShape`, applies it to the editor state and restores it from JSON.
2. The video picker now uses the Storage Access Framework `OpenDocument` contract and attempts to persist read permission for the selected source URI.
3. Cache export now cancels the Media3 Transformer when the coroutine is cancelled and validates that the produced MP4 exists, is non-trivial and has a readable duration before returning it.
4. History now persists/restores key editor and brand fields that were previously omitted, including layout, resolution, caption settings, playback speed, logo shape and watermark settings.
5. Model downloads now check available storage, reject incomplete/suspiciously small downloads, use atomic replacement when possible and remove partial files after failure.
6. App version is advanced to 21.1.0 / versionCode 29.

## Known limitations / build gate

- The supplied source archive does not include `gradle-wrapper.jar` or `app/libs/sherpa-onnx-2.0.3.aar`. CI downloads and verifies the AAR; a local Android build cannot be claimed without restoring these prerequisites and running Gradle.
- No Android device/emulator export test was performed in this environment.
- No model SHA-256 manifest has been invented. Downloads are size/length checked, but cryptographic pinning remains a release requirement.
- The current full-source YouTube import and recovered metadata-first window download are separate strategies; they are not combined into a false single pipeline.
- Campaign Studio remains deferred. The initial product structure remains AI Brain, Editing Studio and Brand Studio.
