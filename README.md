# DigiClips Pro — 100% On-Device AI Video Editor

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

## Current source release: 20.1.5-hotfix
- The duplicate preview layer used by Blur BG / Gameplay is muted; the primary source player is the only audible preview source.
- Blur BG export keeps the background sequence silent (`setRemoveAudio(true)`) and the sharp foreground sequence audible.
- Results no longer silently plays the original source when a rendered MP4 is missing; Gallery save also rejects missing/empty render files.
- See `RELEASE_AUDIT_AND_ROADMAP.md` for source-audited limitations, the full premium architecture plan, and mandatory release verification gates.
- This ZIP is a source hotfix, not a production-certified APK. Full Gradle, Media3 device, audio-sync, API-level, and release-signing verification remains required.


## 20.1.6 AI Brain discovery update

This source revision adds multi-signal highlight candidate discovery, YouTube replay/chapters/caption metadata when available, a stronger evidence-aware story/hook reasoning prompt, and a separate hook marker versus editable source trim range. See `AI_BRAIN_MODEL_INTEGRATION_NOTES.md` and `RELEASE_AUDIT_AND_ROADMAP.md` for the exact implemented scope and model limitations. Phi-3.5-Vision, MobileSAM, and emotion2vec are not active in this revision.
