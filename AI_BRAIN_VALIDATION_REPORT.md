# DigiClips Pro 20.1.7 AI Brain validation report

## Source changes inspected and applied

- Replaced per-transcript-chunk LLM generation in the active service pipeline with cheap full-video candidate discovery, one LLM ranking pass over at most three candidates, and a separate hook-options pass.
- Configured LiteRT-LM conversation thinking off and bounded output token budgets. The configured backend remains CPU with four threads; no unbenchmarked GPU path is forced.
- Increased Silero VAD maximum speech duration from 5s to 25s and minimum silence duration from 0.18s to 0.45s, set Whisper greedy decoding explicitly, and reused a 512-sample PCM frame buffer.
- Changed RMS analysis bins to one-second resolution and added transcript emphasis punctuation as a low-confidence discovery cue.
- Enforced requested output duration in candidate selection; the LLM can rank a candidate but cannot rewrite its boundaries. The trim editor is constrained to the selected candidate range.
- Added separate hook option generation, transcript-word overlap validation, short-line constraints, and transcript-grounded fallback.
- Added transcript-emphasis / speech-aligned-energy motion keyframes and Media3 MatrixTransformation export effects; history persistence includes the keyframes.
- Added elapsed-time fields to audio/transcription, AI, and render stage logs.

## Validation performed in this environment

- Pure Kotlin compilation and smoke execution passed for `ClipBoundarySelector`, `HighlightDiscovery`, `HookOptionSelector`, `MotionKeyframePlanner`, and the editor models using minimal stubs for Android-owned VAD/WordCue data classes.
- Smoke assertions passed for two distinct exact 30-second windows, VAD start snapping without changing duration, transcript-grounded hook selection, keyframe generation, and multi-signal candidate discovery.
- `python -m py_compile app/src/main/python/stream_analyzer.py` passed.
- Static source assertions passed for removal of the active chunk-by-chunk LLM loop, top-three candidate ranking, separate hook generation, exact duration selection, candidate-bounded trim controls, thinking/output caps, longer VAD windows, Whisper decode metrics, Media3 motion effects, and history persistence.
- The modified Qwen brain and Sherpa transcriber sources compiled against API-shaped local stubs; this checks Kotlin syntax and the used method shapes but is not a substitute for compiling against the actual Android AAR/dependencies.
- Final ZIP integrity check passed after packaging.

## Source/API research used

- LiteRT-LM Android documentation confirms `ConversationConfig`, `ThinkingConfig`, `maxOutputToken`, and `Backend.CPU(threadCount)` configuration. The project dependency is LiteRT-LM Android 0.18.1 and the root Kotlin plugin is 2.3.21.
- Android Media3 documentation confirms `MatrixTransformation` is a supported timestamp-dependent video effect for Transformer export.
- Sherpa-ONNX Kotlin API documents `OfflineRecognizerConfig.decodingMethod = "greedy_search"`; Whisper supports greedy search.
- Architecture patterns reviewed (not copied wholesale): AutoClip's staged local-first workflow and word-index-based timing separation; PromptCut's Android Media3 edit-plan validation and story-based cut planning; VideoHighlighter's transparent multi-signal scoring/reporting approach.

## Not verified

- No Android Gradle build, Android Lint, unit-test suite, APK/AAB build, Media3 Transformer export, or physical-device playback was possible in this environment.
- The source ZIP omits `gradle-wrapper.jar` and the Sherpa AAR. The checked-in GitHub Actions workflow downloads the Sherpa 2.0.3 AAR and verifies its SHA-256, but this environment has no system Gradle executable to run the workflow locally.
- No 4-minute video timing benchmark was run. Fewer LLM calls and fewer short VAD segments are architectural improvements, not measured speed claims.
- No device benchmark validates CPU thread count, thermal behaviour, model memory, or a GPU/NPU backend.
- Motion keyframes are heuristic punctuation/energy cues. Actual visual scene-cut detection, Phi-3.5-Vision, MobileSAM tracking, emotion2vec, and live preview parity remain unimplemented.

## Release status

Source-level implementation with targeted pure-Kotlin smoke validation only. **Not certified build-clean, device-tested, or production-ready.** Run CI and the physical-device acceptance plan before distributing an APK.
