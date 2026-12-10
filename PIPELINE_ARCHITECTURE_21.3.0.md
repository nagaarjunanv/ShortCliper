# DigiClips Pro 21.3.0 — unified source and AI pipeline

## Source routing

`ClipPipelineService.runPersistedJob` now routes a URL through the recovered live preflight before it can enter the VOD importer:

- **Local file:** stays on the Pro Android path (MediaExtractor/AudioDecoder, Sherpa ASR + Silero VAD, visual scan, Qwen ranker, Media3 export). The recovered APK content scorer now receives Pro's existing timed word cues after ASR. It does not run a second ASR pass.
- **YouTube VOD:** `foundation.live_stream_engine.check_live_stream` probes metadata once and caches the extracted info for up to 180 seconds. A VOD is sent to `stream_analyzer.download_youtube_video`; it reuses the preflight info, subtitles, heatmap and chapters. The recovered `clipper_engine._content_moments` ranks the timed subtitle candidates; Pro then fuses those moments with local audio/VAD/visual evidence and Qwen ranking. A metadata-validated source file can be reused on repeat import.
- **YouTube Live:** a currently-live URL does not enter the VOD full-download path. `capture_live_on_hype` starts the recovered chat monitor, waits up to 180 seconds for a detected chat spike, captures the recent HLS window with the recovered native fragment downloader, then hands the captured TS file to the same Pro audio/visual/ASR/ranking/render path. No clip is fabricated if chat is unavailable or no spike arrives before timeout.

## Recovered APK modules

The four APK Python modules are retained under `app/src/main/python/foundation/`. Three are byte-identical to the extracted APK (`clipper_engine.py`, `llm_analyzer.py`, `transcription_helper.py`). `live_stream_engine.py` retains the APK implementation plus a small metadata cache and an active-live check correction (`was_live` archives are not treated as active streams).

- `clipper_engine.py`: transcript/caption content moments, hook/summary/reason scoring, replay/chapters/comment signals, VOD window download helpers.
- `live_stream_engine.py`: live preflight, chat velocity/hype monitor, HLS preview and fragment capture.
- `transcription_helper.py`: subtitle/PCM helper utilities. Pro's active local ASR remains Sherpa because it already returns word-level timestamps and VAD.
- `llm_analyzer.py`: preserved legacy GGUF/llama.cpp implementation. It is **not** invoked by the active Pro pipeline because the current Chaquopy runtime does not package `llama_cpp`; Pro's Qwen LiteRT brain remains the active LLM. Recovered scoring heuristics are reused without loading a second LLM.

## Latency and correctness safeguards

- No second ASR pass for the recovered scorer: it consumes Pro's already-computed word cues.
- VOD metadata preflight is reused by the importer instead of re-extracting metadata.
- Existing audio analysis cache remains active for repeat local-file analysis.
- Live capture is bounded by a 180-second spike wait and only uses 10/20/30-second supported capture windows.
- Live media duration is corrected from decoded audio duration before candidate bounds are computed.
- Existing Pro candidate boundary refinement, distinct-clip selection, Qwen reasoning, editor state and Media3 renderer remain authoritative for final exports.

## Explicit limitations

- YouTube VOD currently downloads a full local source for Pro's visual/audio scan. The recovered engine's selected-window HLS/DASH downloader remains available but is not yet the renderer's primary source because the current editor uses a single original-source timeline. Replacing the full source safely requires a per-window timeline/clip manifest and independent per-window render state; this version does not claim that optimization is active.
- Live chat/HLS requires a public stream with accessible chat and HLS formats. Private, members-only, geo-restricted, DRM-protected or chat-disabled streams can fail.
- The live branch and source integration were tested with deterministic synthetic Python fixtures, not a real YouTube stream/device in this environment.
- A full Android build/device export remains unverified because this source bundle lacks `gradle-wrapper.jar` and `app/libs/sherpa-onnx-2.0.3.aar`, and the environment has no installed Gradle/network retrieval path.
