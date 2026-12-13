> **21.5.2 source update:** Gaming preview now uses a transformable texture-backed player, crop move/resize uses one gesture stream, and crop geometry is normalized before preview/export. The processing screen now presents three clear stages and removes the mini-game. See `SOURCE_CHANGELOG_21.5.2.md`, `FEATURE_AUDIT_21.5.2.md`, and `OPEN_SOURCE_REUSE_REVIEW_21.5.2.md`.

# DigiClips Pro — 100% On-Device AI Video Editor

> **21.5.1 source update:** YouTube VOD and Live now have explicit source modes and use the recovered DigiClips 1.0.15 Python engines as the primary discovery/capture pipeline. VOD runs metadata/subtitle/engagement analysis before selected HLS/DASH window downloads. Live mode polls actual chat activity and captures HLS only after a detected spike. See `APK_NATIVE_PIPELINE_21.5.0.md`, `SOURCE_CHANGELOG_21.5.0.md`, and `SOURCE_CHANGELOG_21.5.1.md`.
>
> **Important boundaries:** Android Gradle build and real-device tests have not been run in this environment. This is a source ZIP, not an APK. The recovered APK's compiled Kotlin neural runtime is not reconstructed from DEX strings. Local-file processing still uses the existing Pro local pipeline because the APK's local Kotlin implementation is compiled and its source was not available; local ASR moments now use the recovered APK content-moment scorer as the primary selection source when available, with Qwen retained as a no-transcript/no-moment fallback. See `FEATURE_AUDIT_21.5.1.md` for remaining release blockers and gaming-preview repairs.

Free, ad-free, watermark-free Android AI video clipper and studio editor.

## Privacy & Offline Architecture
- **100% Local Processing:** All audio decoding (`MediaExtractor`/`MediaCodec`), VAD (`Silero VAD`), transcription (`Whisper INT8` via `Sherpa-ONNX`), highlight selection (`Qwen 3` via `LiteRT-LM`), and 9:16 GPU rendering (`AndroidX Media3`) run locally on your device.
- **Zero Ads / Zero Telemetry:** No AdMob, no tracking SDKs, no cloud AI uploads.
- **Internet Usage:** Used ONLY when you explicitly tap Download in **AI Model Manager** or paste a YouTube link (`yt-dlp`). Once models are downloaded, local video editing works 100% offline.

## Model & Library Licenses
- **Qwen 3 (0.6B / 1.7B / 4B)** — Apache License 2.0
- **Whisper (Tiny / Base / Small INT8)** — MIT License
- **Silero VAD** — MIT License
- **Sherpa-ONNX** — Apache License 2.0
- **AndroidX Media3 / ExoPlayer & LiteRT-LM** — Apache License 2.0
- **yt-dlp** — The Unlicense
- **Inter & Noto Sans Fonts** — SIL Open Font License (OFL 1.1)

## Build APK via GitHub Actions
Push this repository to GitHub and run **Build DigiClips Pro APK** under **Actions** (`gradle assembleRelease --no-daemon`) to download the signed `arm64-v8a` APK from **Artifacts**.

## Previous source baseline: 21.1.0-ai-fast-exact

- Candidate discovery now scores replay peaks, one-second local audio energy peaks, VAD speech density, creator chapters, and transcript emphasis punctuation before involving the LLM.
- The LLM no longer scans every overlapping transcript chunk. It ranks only the top three candidate windows in one compact pass; a second bounded pass generates five hook options for the selected candidates. LiteRT-LM thinking is explicitly disabled and output tokens are capped.
- Whisper/Sherpa VAD now emits longer speech regions (up to 25 seconds, with a longer silence merge threshold) to reduce repeated short-segment decoder invocations. Greedy decoding is explicit and audio energy is measured in one-second bins.
- A requested clip duration is now treated as a hard duration contract when the source has enough footage. AI ranking cannot change the source window length. The editor trim handles are confined to the selected candidate window, so they cannot extend into unrelated parts of the source.
- Hook text is generated separately, limited to six words / 24 characters, checked against actual transcript words, and falls back to a transcript phrase rather than generic clickbait.
- Export motion keyframes add conservative punch-in or short shake effects around emphatic transcript cues. Shake additionally requires a speech-time audio-energy outlier. These are heuristic emphasis cues, not verified emotion recognition or visual scene detection; motion is applied on export, not the live source preview.
- Per-stage elapsed time is recorded so future performance claims can be based on actual device measurements.
- The existing 100% on-device processing design is retained. CPU execution is used for the text model as the safe default; GPU/NPU is not forced without model/device compatibility benchmarks.

See `AI_BRAIN_VALIDATION_REPORT.md`, `AI_BRAIN_MODEL_INTEGRATION_NOTES.md`, and `RELEASE_AUDIT_AND_ROADMAP.md` for implemented scope and limitations. This is a source-level upgrade, not a production-certified APK. Full Gradle/CI, Media3 export, and physical-device performance tests are still required.


## APK foundation merge (21.2.0)

See [FOUNDATION_INTEGRATION.md](FOUNDATION_INTEGRATION.md) for the recovered 1.0.15 Python modules, active-vs-reference integration boundaries, and build/test limitations.


## 21.2.0 update
See `SOURCE_CHANGELOG_21.2.0.md` and `FOUNDATION_INTEGRATION.md` for recovered engine fusion, persistent audio analysis caching, background job state hardening, and verification boundaries. The source ZIP is not a verified APK; build and device validation still require the Gradle wrapper JAR, Sherpa AAR, Android SDK/Gradle dependencies and a test device or emulator.


## Verification report
See `VERIFICATION_REPORT_21.2.0.md` for exact checks run, their results, and the remaining Android build/device-test blockers.
