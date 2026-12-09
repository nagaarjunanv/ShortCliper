# DigiClips Pro 21.2.0 — Verification Report

## Checks completed

| Check | Result | Evidence / scope |
|---|---|---|
| Python syntax compilation | PASS | `python -m compileall` over all packaged Python modules and verification scripts. |
| Recovered engine moment-scoring adapter | PASS | Synthetic timed-caption fixture returned scored `foundation_clips` using the recovered `_content_moments` implementation. |
| Active Pro YouTube import bridge | PASS | Fake yt-dlp integration fixture confirmed Pro returns recovered moment scores from the same extracted metadata/captions. |
| No duplicate metadata probe for recovered scoring | PASS | The scoring adapter receives the already-extracted `info` object; no second metadata request is made for the recovered score. |
| Repeat YouTube source reuse | PASS | A second import revalidated ID/duration/upload date and reused the existing source file without downloading its bytes again. |
| Static integration contracts | PASS | 12/12 checks: package/version, Python bridge, Kotlin consumption, fusion signal, cache, atomic job state, ASR selection, live API exposure and test presence. |
| Recovered-signal discovery behavior | PASS | Compiled and ran isolated Kotlin `HighlightDiscovery` test with a synthetic `foundation_moment`; expected candidate evidence was produced. |
| Duration-aware ASR selector | PASS | Compiled and ran isolated Kotlin selector tests for short/long source model choices. |
| Cache/job persistence Kotlin core type check | PASS (limited) | `AudioAnalysisCache`, `PipelineJobStore` and `AsrModelSelector` type-checked against minimal API stubs. This is not a substitute for Android Gradle compilation. |

## Not verified — release blockers

- Full Android Gradle build and JUnit suite could not run. The supplied project has no `gradle/wrapper/gradle-wrapper.jar`, no system Gradle is installed, and outbound DNS/network access is unavailable to retrieve Gradle 8.11.1.
- `app/libs/sherpa-onnx-2.0.3.aar` is absent. The existing GitHub Actions workflow downloads it and checks its SHA-256.
- No installable APK was produced.
- No emulator or physical-device install, model inference, long-video processing benchmark, Media3 export, audio/video sync or cancellation test was performed.
- No real YouTube account/network request was performed; YouTube integration checks use deterministic fake yt-dlp metadata and caption fixtures.

## Runtime boundaries

- The recovered transcript/audience scoring is fused into the active Pro candidate discovery path. It is a supporting signal, not the final authority; Pro's Qwen/LiteRT brain and local signals remain in the ranking path.
- The recovered `llm_analyzer.py` is preserved but not activated because its `llama_cpp` dependency is not present in the Android Chaquopy build.
- The recovered live-stream APIs are exposed through the Python adapter, but the current VOD UI is not a complete live capture workflow.
- The selected-window downloader is preserved but not substituted into the current original-source Media3 renderer because source-time mapping for downloaded fragments is not implemented.

**Release decision:** source integration and offline synthetic checks passed; this is not yet a build-verified or device-verified APK release.
