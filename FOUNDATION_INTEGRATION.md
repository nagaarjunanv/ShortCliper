# DigiClips Pro — APK foundation integration notes (current: 21.4.0)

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


## 21.2.0 active integration update

The recovered `clipper_engine.py` is now called through `foundation_adapter.analyze_extracted_info()` from the existing `stream_analyzer.download_youtube_video()` path. It consumes the same yt-dlp `info` object and timed caption events already retrieved by Pro; it does not issue a second metadata probe, run a second ASR pass, or download selected fragments. Its ranked moment windows, transcript summaries, hook suggestions and signal metrics are returned as `foundation_clips` and fused into `HighlightDiscovery` as a separate, confidence-weighted `foundation_moment` signal. Pro's Qwen/LiteRT brain remains the active reasoning model and verifies the candidate context; the recovered scoring output is evidence, not ground truth.

The local-file path remains Pro-native. ASR selection is duration-aware (Base/Tiny preferred for long sources, Small for short sources when installed): streamed audio decode, Sherpa/Whisper, Silero VAD, visual sampling, candidate ranking, timestamp refinement and Media3 rendering. Repeated YouTube imports now validate ID/duration/upload date and reuse the existing source file when unchanged. A durable audio-analysis cache now reuses RMS bins, word cues, VAD intervals and transcription timing when the same source URI, source size/modified revision (or local-file size/mtime), duration, language and installed model-file signature are unchanged. Job-state writes use an atomic replace and the service avoids re-running already completed/cancelled jobs after redelivery.

### Recovered modules and runtime boundaries

- `clipper_engine.py`: active moment scoring is integrated via existing extracted metadata; its selected-window downloader remains callable but is intentionally not used by the current Media3 source-timeline renderer. Wiring fragment files directly into the current editor would require a source-time-to-fragment-time mapping contract first.
- `live_stream_engine.py`: retained and exposed through `foundation_adapter` for live detection, preview, chat monitoring, polling, stop and HLS clip capture. The current VOD generation UI is not yet a live capture UI; this module is not advertised as an active live clipping workflow.
- `llm_analyzer.py`: preserved as recovered source, but its `llama_cpp` runtime is not included in the Android Chaquopy dependency set. Pro uses its existing Qwen LiteRT brain instead; no unsupported llama.cpp inference is claimed.
- `transcription_helper.py`: preserved as a legacy Vosk/PCM/subtitle helper. Pro's native Sherpa/Whisper streaming ASR is the active transcriber to avoid duplicate audio decoding and lower latency.

The recovered engine's comment-based signal is only present when the existing yt-dlp metadata response contains comments; Pro does not make a second comments request solely to populate it. Missing replay/comment data is reported as unavailable, never fabricated.


## 21.4.0 active integration updates

- The active Android pipeline now requests selected VOD windows for the final ranked candidates through `foundation_adapter.download_selected_windows`. The recovered downloader attempts HLS segment windows and DASH sidx byte-range windows for every VOD duration, then uses the existing fallback behavior when the source format cannot support selective extraction.
- Per-candidate selected fragments are muxed with Android `MediaExtractor`/`MediaMuxer` and passed to Media3 using clip-local trim times. Caption cues are still sliced from the original source timeline and translated to clip-relative timestamps.
- The current analysis stage still uses the full VOD source for ASR/audio/visual analysis. Therefore this is selective **render-source** downloading, not yet metadata-first selective-only importing; it does not claim to eliminate full-source download time.
- `llm_analyzer.py` transcript NLP fallback is now called from the recovered transcript adapter. The GGUF/llama.cpp neural branch remains inactive; Pro Qwen LiteRT is the primary neural LLM.
- Pro's existing yt-dlp `info`/formats object is handed to the recovered downloader cache so the selected-window stage can reuse the same metadata result instead of probing the YouTube URL again.

## 21.5.0 active-route replacement

The 21.5.0 release supersedes the earlier partial-fusion description for YouTube sources. `MainActivity` now exposes explicit Local / YouTube VOD / Live Stream modes. VOD uses the recovered APK metadata-only `analyze_video_metadata` stage followed by `download_clips_for_moments` selected HLS/DASH windows; the previous Pro Qwen candidate-ranking branch is bypassed for that mode. Live uses the recovered APK live preflight, chat monitor, spike detector and HLS capture, polled by the Android foreground service. See `APK_NATIVE_PIPELINE_21.5.0.md` for the exact active route and limitations.

Local-file processing still uses the existing Pro local pipeline because the corresponding original APK Kotlin implementation is compiled into DEX and its source implementation is not available in the recovered assets. The APK's compiled Kotlin neural runtime is likewise not reconstructed from DEX strings. Do not interpret this Python-engine recovery as a full source-level decompilation of every original APK component.
