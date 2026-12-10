# DigiClips Pro 21.4.0 — Selective VOD export windows and recovered NLP fallback

## Added
- YouTube VOD final candidates are passed to the recovered `download_clips_for_moments` path.
- The recovered downloader now attempts HLS segment windows and DASH sidx byte ranges for every VOD duration, not only videos longer than 90 seconds. If window extraction is unsupported, it retains the existing full-source fallback for videos where that fallback is allowed.
- Selected video/audio window fragments are muxed into a local MP4 with Android `MediaExtractor`/`MediaMuxer` before Media3 export.
- ClipEditorState points to the per-clip selected window source and uses the window-local trim range. Caption cues remain derived from original source timestamps and are converted to clip-relative timestamps.
- `llm_analyzer.py` transcript-only NLP fallback is now called by the recovered transcript adapter. It does not attempt to load llama.cpp.

## LLM design decision
- Pro's Qwen LiteRT model remains the primary neural LLM for candidate ranking/storyboard generation.
- The recovered `llm_analyzer.py` is not required as a second neural model. Its optional GGUF/llama.cpp branch is not activated because `llama_cpp` is not part of the Android Chaquopy runtime and running a second CPU LLM would duplicate inference, memory and battery cost.
- Only its cheap transcript NLP fallback is used as a second-opinion signal when transcript cues exist. It is not represented as neural LLM inference.

## Important limitation
- This version still downloads/uses the full VOD source for the existing full-source audio/visual analysis stage. Selective windows are fetched afterward for final clip rendering. Therefore this adds a selective export path and can reduce render input I/O, but it does **not yet eliminate full-source VOD download time**. A metadata-first/subtitle-first VOD branch with selective candidate-frame analysis is the next architecture change required for true end-to-end download-time reduction.
- If YouTube does not expose usable HLS/DASH window formats, the downloader may fall back to the existing full-source route. Remote HTTP-range specs are not yet consumed by Media3.
- Live-stream tests in this package are offline synthetic tests. A real broadcast/chat/HLS verification was not possible without a currently-live public URL and network/device execution.

## Validation performed
- Python syntax compilation.
- Offline local transcript -> recovered content scorer + NLP fallback test.
- Offline YouTube import/cache reuse test.
- Offline selective VOD adapter contract test with mocked HLS/DASH window results.
- Offline live chat spike -> HLS capture orchestration test with mocked network/capture responses.
- Static source contract checks.
- ZIP integrity check after packaging.

## Not verified
- Android Gradle compile/unit tests, APK assembly, physical-device MediaExtractor/MediaMuxer playback, real YouTube VOD HLS/DASH downloads, or a real live broadcast.

- Pro's already-extracted yt-dlp metadata/formats object is now shared with the recovered downloader cache, avoiding a redundant metadata extraction before selected-window downloads.
