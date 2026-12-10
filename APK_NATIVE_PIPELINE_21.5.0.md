# Active pipeline map — 21.5.0

## Source router
`MainActivity.HomeScreen` exposes `SourceMode.LOCAL`, `SourceMode.YOUTUBE_VOD`, and `SourceMode.LIVE_STREAM`. The selected mode is stored in `PersistedPipelineJob.sourceModeName` so Android service restarts preserve the requested source.

`ClipPipelineService.runPersistedJob()` routes YouTube VOD and Live into dedicated APK-native branches and returns before the former Pro Qwen candidate-ranking path. Local files continue through the local on-device ASR/visual/Qwen pipeline.

## VOD
`runRecoveredVodJob()` performs two explicit stages:
- Metadata-only stage: `foundation_adapter.analyze_metadata` -> `clipper_engine.analyze_video_metadata`.
- Selected media stage: `foundation_adapter.download_selected_windows` -> `clipper_engine.download_clips_for_moments` -> HLS segment or DASH sidx/range downloader.

The selected-window downloader is attempted for every video duration. Unsupported manifests/format combinations can still require a guarded full-source fallback; no universal selective-download guarantee is made.

After download, Kotlin builds one render source per selected moment, muxes split tracks where supported, optionally transcribes only those local windows, and renders with Media3 plus the existing Brand Studio settings.

## Live
`runRecoveredLiveJob()` calls `check_live_stream`, `start_live_monitoring`, polls `poll_live_chat` every four seconds for up to five minutes, and calls `capture_live_clip` only after `is_spike` is true. It calls `stop_live_monitoring` in a `finally` block. A stream with disabled chat or no spike will not produce a clip.

## LLM
The recovered `llm_analyzer.py` transcript NLP fallback is invoked only after native transcript scoring and only accepts grounded reaction cues. Its GGUF inference branch requires `llama_cpp`, which is not part of this Android Chaquopy build. The compiled APK's separate Kotlin neural runtime cannot be recovered from DEX string listings alone.
