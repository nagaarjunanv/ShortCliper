# DigiClips Pro 21.1.0 — source changes

## Foundation brought forward from DigiClips 1.0.15

- Added recovered `clipper_engine.py`, `live_stream_engine.py`, `llm_analyzer.py` and `transcription_helper.py` under `app/src/main/python/foundation/`.
- Added `foundation_adapter.py` for metadata-only discovery, selected-window downloads and live preview/validation.
- Kept the v21 full-source pipeline as the active default because it needs the original full timeline for local audio/visual analysis and editor source mapping. The windowed downloader is exposed as a separate callable path rather than silently changing that contract.

## Reliability fixes

- Brand preset `logoShape` is now serialized, restored, applied to `ClipEditorState`, and covered by the round-trip unit test.
- Local video import now uses `OpenDocument` and attempts to retain the source URI read permission.
- Cache rendering now cancels Media3 Transformer on coroutine cancellation and validates the resulting MP4 before reporting success.
- History now saves/restores key editing, caption and brand settings previously omitted.
- Model downloads now check free space, remove failed `.part` files, validate byte counts and replace files atomically when supported.

## Product scope retained

Initial product studios: AI Brain, Editing Studio and Brand Studio. Campaign Studio remains deferred.
