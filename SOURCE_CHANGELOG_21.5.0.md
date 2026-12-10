# DigiClips Pro 21.5.0 — APK-native VOD and Live routing

## Intent
This release changes the active YouTube VOD and Live execution paths to use the recovered DigiClips 1.0.15 Python engines as the primary source-selection and clip-discovery workflow. The prior Pro Qwen candidate-ranking path remains only for local-file jobs; it no longer decides YouTube VOD or Live clips.

## User-visible changes
- Home now has explicit **Local**, **YouTube VOD**, and **Live Stream** source modes.
- Live mode has its own URL field and **Start Live Monitoring** action; it is not inferred from a generic URL submission.
- VOD/Live jobs no longer require the Pro Qwen model before starting. Selected-clip transcription/captions run when local Whisper/Sherpa model files are present; otherwise video rendering continues without captions.

## YouTube VOD active path
1. `foundation_adapter.analyze_metadata()` calls the recovered APK `clipper_engine.analyze_video_metadata()` first. This stage extracts metadata, subtitles, chapters, heatmap and available comments without downloading video bytes.
2. Recovered APK content-moment scoring (and strictly timestamp-grounded transcript NLP fallback) produces candidate moments.
3. `foundation_adapter.download_selected_windows()` passes those exact moments to the recovered APK HLS/DASH downloader. It attempts selected windows for all durations and preserves the downloader's guarded fallback when the remote format does not support selective extraction.
4. Kotlin muxes selected video/audio fragments where possible, transcribes only the selected clip windows when local speech models exist, and renders those windows through the existing Media3 editor/Brand Studio.
5. If selective extraction cannot produce usable local windows, a logged full-source fallback is used rather than silently claiming selective download.

## Live active path
1. Explicit Live mode runs APK `check_live_stream()` and rejects VOD/offline URLs.
2. APK live-chat monitoring is started and polled by the Android service. The foreground notification is updated with current chat count and hype score.
3. On a detected spike, APK native HLS capture is invoked; the chat monitor is stopped in `finally` on success, timeout, cancellation or error.
4. A real captured file is validated before Media3 rendering. Five-minute timeout produces an explicit no-spike error; no synthetic clip is created.

## LLM / hook scope
- `llm_analyzer.py` is used as the APK's transcript-only NLP fallback when no compatible GGUF runtime/model is available. The fallback is heuristic NLP, not neural LLM inference; it is accepted only when its timestamp is grounded in the timed transcript and its reason identifies a reaction cue.
- The original APK's compiled Kotlin neural runtime is not reconstructed from DEX strings. This source release does not claim that the APK's Qwen/GGUF neural runtime has been fully recovered.
- Hook text is taken from the recovered moment analyzer and remains transcript-derived. The renderer does not invent a hook timestamp when the analyzer does not supply one.

## Persistence and compatibility
- `sourceModeName` is persisted in the job record (schema v3). Existing queued jobs without this field are interpreted as YouTube VOD when they contain a YouTube URL, otherwise Local.
- Package ID remains `com.digiclips.pro`; minSdk 26 and targetSdk 35 remain unchanged.
- Version: 21.5.0 / versionCode 33.

## Verification
Passed in the available source environment:
- Python `compileall` for app Python and tools.
- Offline unified pipeline, foundation fusion and selective-window mock tests.
- Static source contracts for explicit source selection, APK-native VOD routing, APK live chat/HLS routing and persisted source mode.

Not verified:
- Android Gradle build, because `gradle/wrapper/gradle-wrapper.jar` is absent and Gradle is not installed in the environment.
- Android runtime/device behavior, MediaExtractor/MediaMuxer compatibility with real YouTube HLS/DASH fragments, actual YouTube selective download, or a real live broadcast.
- The original APK's compiled Kotlin neural LLM runtime.

This is a source update, not a verified installable APK. Do not label it production/device-validated until a complete Android build and real-device VOD/Live tests pass.
