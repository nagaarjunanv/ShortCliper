# DigiClips Pro 21.5.7 — YouTube download recovery

## Changes
- Replaced the fixed MP4/720p-only YouTube format selector with a progressive fallback sequence: `best[height<=720]/best`, `best[ext=mp4]/best`, then `best`.
- Reuses the first metadata result when possible; refreshes metadata after a failed format attempt to avoid stale format IDs.
- Adds bounded socket, extractor, fragment and general retry settings.
- Removes partial `.part`/`.ytdl` output between attempts.
- Validates that the resulting file exists and is larger than 100 KB before accepting it.
- Returns a clearer final error for unavailable formats, access restrictions and network failures.
- Adds an offline regression test for fallback, cleanup and user-readable failure.

## Scene detection decision
The 21.5.6 source does not contain an operational PySceneDetect integration, a TransNetV2 ONNX runtime, or TransNetV2 model weights. Adding a selector now would create a UI control that cannot actually run both detectors. The A/B switch is therefore not falsely presented as complete in this patch. The next implementation needs a supported Android inference/runtime path and a licensed, versioned model asset before enabling the TransNetV2 choice.
