# DigiClips Pro 20.1.5 — Release Audit and Integrated Roadmap

## Scope of this patch

This archive is based on the supplied 20.1.4 source ZIP. It is a source hotfix, not a claim that every planned premium feature is complete or that a signed production APK has passed device QA.

### Implemented in 20.1.5

1. **Blur BG / Gameplay preview audio isolation**
   - `blurBgPlayer` is a duplicate visual layer and is now muted (`volume = 0f`) before playback.
   - The mute invariant is reasserted when playback speed/layout state is applied.
   - `exoPlayer` remains the single audible source in the editor preview.
   - In Gameplay Split, the duplicate facecam panel is silent and the main gameplay player retains audio.
2. **Blur BG export audio routing**
   - The existing blurred background `EditedMediaItem` has `setRemoveAudio(true)`.
   - The sharp foreground item remains the only audio-bearing sequence. This is preserved.
3. **Results integrity**
   - Results no longer silently previews the original input when the rendered output path is absent/empty.
   - A missing render is shown as unavailable and must be re-exported.
4. **Build metadata**
   - Version `20.1.5-hotfix`, versionCode `26`.

## Source-audited current limitations (not represented as completed)

These are confirmed from the 20.1.4 source baseline and remain separate implementation work:

- The AI brain reasons over timestamped transcript chunks. It does not yet fuse a complete visual scene timeline, face/reaction events, laughter/music events, or replay/comment engagement evidence into one synchronized hype timeline.
- `QwenViralBrain` currently instructs the model to prioritize story coherence and permit shorter/longer outputs. `ClipBoundarySelector` does not enforce an exact requested duration. A request for 2 x 30-second clips can therefore return shorter clips.
- The generated candidate stores one continuous `startMs/endMs` interval. There is no multi-segment timeline model for stitching separate high-peak moments with source-to-output timestamp mapping.
- AI candidate boundaries are also used as `windowMinMs/windowMaxMs` in the generated editor state. The full source range, AI hook timestamp, suggested trim range, and user-selected export range are not yet independent values.
- `FACE_TRACK` currently shares the centre-crop render branch with `FULL_CROP`; the ML Kit dependency exists but a complete face-detection/tracking/crop-trajectory renderer is not present in this code path.
- Gameplay Split has a top/bottom ratio and corner presets, but not independent draggable/resizable normalized gameplay and facecam regions.
- Preview blur uses Android `RenderEffect` only on API 31+; a true equivalent preview fallback for API 26–30 is not implemented. Media3 export blur is separate.
- Model downloads use HTTPS and a `.part` temporary file, but the model catalog has no pinned SHA-256 manifest and the installer does not verify cryptographic hashes before activation. Do not call the model acquisition path fully integrity-secure until that is implemented with verified upstream hashes.
- `PipelineJobStore` persists job parameters/status/stage, but not the full transcript, timeline, candidate plan, per-stage artifacts, or render checkpoints required for complete resume without repeating work.
- The pipeline progress UI contains locally timed stage presentation; it is not yet a complete persisted event log of every real operation and measured progress.
- The renderer does not yet run a comprehensive post-export validation pass for decodability, actual duration, A/V sync, audio peak, expected dimensions, and preview/export visual parity before marking an output successful.

## Required integrated architecture (future implementation plan)

### Phase A — Stable project and security foundation

- Add typed project/job settings with explicit `DurationPolicy` (`EXACT`, `UP_TO`, `AUTO_STORY`) and output-count policy.
- Add model manifest fields: source URL, exact byte size, verified SHA-256, license, model/runtime compatibility, and supported languages. Populate hashes only from trusted upstream artifacts and verify before atomic activation.
- Download to `.part`, verify expected byte count and SHA-256, fsync, atomically rename, and preserve the previous working model if verification fails.
- Validate source URI permissions, storage availability, duration, codecs, and decoder support before starting a job.
- Replace status-only job persistence with durable stage checkpoints and artifact references; use atomic writes and schema-versioned migrations.

### Phase B — Unified source evidence timeline

- Extract bounded audio chunks and timestamped transcription without loading the full source into RAM.
- Detect scene cuts and sample representative frames at adaptive intervals.
- Run face detection/tracking and derive subject visibility/reaction changes.
- Detect audio peaks, laughter/shouts, speech rate, silence, music transitions, and speaker turns where supported.
- Store every observation with source timestamp, confidence, model identifier, and provenance.
- Build a synchronized `VideoTimeline`; do not claim that text-only Qwen directly sees video or hears audio.

### Phase C — Hype / hook / story intelligence

- Generate multiple candidate hooks from speech, scene changes, visual reactions, and audio events.
- Score hook strength, context dependency, novelty, payoff, emotional change, and ending completeness separately.
- Keep the hook's source timestamp distinct from the start of the full editable source window.
- Build story graphs: hook -> minimum context -> main moment -> payoff/reaction.
- Permit non-contiguous source segments only when the jump remains understandable; preserve transition intent and source-to-output mapping.
- Validate all model timestamps against source duration and actual speech/scene evidence; reject hallucinated or malformed proposals.
- Replay/comment engagement signals are optional external evidence only when the user supplies authorized analytics. They cannot be inferred from a raw video file.

### Phase D — Exact duration and trim semantics

- `EXACT`: produce exactly the requested output duration (within container frame rounding); use coherent multi-segment assembly if one interval cannot satisfy both duration and story constraints. If source material is insufficient, report failure rather than silently returning a shorter clip.
- `UP_TO`: never exceed requested duration; shorter complete stories are allowed and labelled with actual duration.
- `AUTO_STORY`: choose duration based on complete narrative boundaries.
- Store separately: original source range, AI hook marker, AI suggested trim range, user trim range, and final segment list.
- The trim editor defaults its playhead/start marker to the AI hook while retaining access to the full source. The user can restore the full source or select another range.
- Add source-time <-> output-time mapping so captions, audio, zooms, crops, overlays, and SFX remain synchronized across montage segments.

### Phase E — One editing timeline for preview and export

- Use one declarative edit decision list for preview and Media3 export.
- Implement normalized independent crop rectangles for gameplay and facecam, including drag/resize and saved presets.
- Implement face tracking as a real time-varying crop trajectory with smoothing and safe-zone constraints.
- Match Blur BG preview on API 26+ using a supported GPU/effect fallback; keep the duplicate background layer permanently muted.
- Keep only the intended primary audio track audible; explicitly define audio ownership for every composition mode.
- Ensure caption timing, full-word highlighting, safe zones, hook banner wrapping, overlays, and effects use output timestamps after segment mapping.

### Phase F — Export validation and reliability

- Render to a temporary file; validate file exists, non-zero size, decodable video/audio tracks, expected dimensions, expected duration, frame rate, audio sync, loudness/true peak, and no unintended blank/blurred frames.
- Only after validation atomically publish the render and enable Gallery/share actions.
- Save the exact validated MP4 to Gallery; never re-render during save.
- Persist stage artifacts and checkpoints; support cancellation, process death, low storage, thermal throttling, and safe resume.
- Clean temporary files and pending MediaStore rows on every failure path.

## Release verification gates

The following must be completed on CI and physical Android devices before calling a release production-ready:

- `./gradlew clean testDebugUnitTest lintDebug assembleDebug bundleRelease` (plus dependency verification and release signing checks).
- Instrumented tests for API 26, API 30, API 31+, and current Android.
- Blur BG test: one audible foreground track only; background track silent; no echo in preview or export.
- Gameplay test: facecam/background panel audio ownership, independent crop bounds, and preview/export parity.
- Caption tests: speech start/end, pauses, clip edges, playback speed, word timestamps, and multi-segment remapping.
- Duration tests for EXACT / UP_TO / AUTO_STORY, including 2 x 30 seconds and insufficient source footage.
- Story tests for hook-first, context preservation, meaningful ending, non-contiguous montage, and no arbitrary mid-word/mid-action cuts.
- Model integrity tests: wrong hash, truncated download, redirect failure, cancellation, disk-full, and rollback.
- Process-death/resume tests after every persisted stage.
- Real-device export playback, A/V sync, Gallery save, share URI, and memory/thermal tests.

## Validation performed for this archive

- Source-level checks for the secondary preview player mute and existing export background `setRemoveAudio(true)`.
- Pure Kotlin smoke tests for caption pause grouping and clip boundary selection.
- ZIP integrity check.

## Validation not performed

- Full Android Gradle build or Android Lint: this environment has no installed Gradle executable and the archive does not include `gradle-wrapper.jar`.
- Instrumented tests, actual Media3 rendering, API 26–30 preview blur, and physical-device audio tests.
- Signed APK/AAB generation.

This archive must therefore be described as a source hotfix with explicit outstanding release gates, not as an error-free or production-certified APK.

## 20.1.6 AI Brain implementation update

### Implemented in source

1. Added cheap multi-signal candidate discovery before semantic ranking. Candidate seeds come from normalized replay peaks when available, local audio-energy peaks, speech intervals, and chapter context. It emits up to 10 candidate windows and avoids using loudness as a standalone viral score.
2. YouTube extraction now returns timestamped caption events, normalized heatmap peaks, chapter boundaries, and explicit availability flags. The pipeline forwards caption context and signal evidence into the on-device LLM prompt.
3. Replaced the generic transcript-only prompt with an evidence-aware highlight-reasoning prompt: story/payoff, hook, dialogue, context, optional signals, boundary integrity, and valid JSON output.
4. Added a source-time hook marker separate from the selected trim range. The editor's source bounds now cover the full source, while the AI recommendation remains the initial trim selection.
5. Added stable provider contracts and confidence policies for optional visual analysis, subject masks, and vocal-tone classification.

### Not implemented / must not be represented as active

- The current Qwen 3 model integration is a text LLM. There was no Qwen-VL runtime in the baseline. Phi-3.5-Vision is not integrated by this patch.
- MobileSAM inference, prompt selection, mask tracking/refinement, and text-behind compositing are not implemented.
- emotion2vec inference and emotion-conditioned caption styling are not implemented.
- Visual observations are not yet sampled from Media3 frames and fused into candidate scores.

### Recommended integration order

1. Establish a model adapter/benchmark harness on the target Android devices (RAM, load time, per-frame latency, thermal throttling, ABI, model format, license).
2. Add a small visual frame sampler and integrate the chosen vision model only on candidate windows, not every frame.
3. Add segmentation with mask-confidence gating, temporal smoothing, and automatic disable-on-failure.
4. Add emotion2vec on VAD speech windows with confidence thresholds; use labels only as optional caption styling cues, never as claims about a speaker's internal state.
5. Add one shared edit-decision timeline consumed by preview and export, then run physical-device acceptance tests.
6. Added YouTube subtitle fallback cues with estimated word timing when local speech recognition is unavailable. Sherpa's actual token timestamps remain preferred whenever present.
7. Adjusted final heuristic weighting so semantic AI story/hook reasoning dominates available scores and raw loudness contributes only 10% when all signals are present.


## 20.1.7 implementation update — exact duration, reduced reasoning calls, motion cues

### Implemented

- **Exact output window policy:** candidate discovery uses the requested duration; LLM ranks fixed candidate IDs and only returns a score, hook timestamp and reasoning. `ClipBoundarySelector` creates an exact target-length interval around each candidate (clamped to the source duration) and preserves that duration when snapping to a nearby VAD start.
- **Editor range restriction:** `windowMinMs` and `windowMaxMs` now equal the selected candidate range. This intentionally removes the previous full-source trim expansion that allowed a 30-second candidate to be dragged into unrelated source footage.
- **LLM call reduction:** the active service no longer calls the model on every overlapping transcript chunk. It ranks up to three candidates in one request and uses a second bounded request for hooks. The old chunker/helper remains in the codebase but is no longer used by the active highlight-selection path.
- **LiteRT-LM settings:** thinking is explicitly disabled with a zero thinking-token budget; ranking and hook calls have output-token caps. CPU backend is configured for four threads. GPU/NPU remains a benchmarked future option, not a forced runtime path.
- **Whisper/VAD efficiency:** VAD now merges longer speech runs (max 25s, min silence 0.45s) before offline Whisper decode; greedy search is explicit; frame arrays are reused. RMS bins are one second instead of five seconds.
- **Cheap candidate scoring:** local audio average and peak, speech density, replay heatmap, chapter context and transcript punctuation emphasis are considered before the LLM. Punctuation is not emotion detection.
- **Hook generation:** a separate five-option hook pass follows candidate ranking. Options are constrained to six words / 24 characters and must overlap actual transcript words; unsupported generic hooks are rejected.
- **Motion:** clip states carry relative-time punch-in/shake keyframes. A punctuation cue creates a conservative punch-in; a coincident high one-second RMS bin can choose a short shake. Media3 Transformer applies a timestamp-driven `MatrixTransformation`; keyframes are stored in history.
- **Stage profiling:** audio/transcription, AI, and rendering elapsed milliseconds are recorded in stage details.

### Still not implemented

- Real frame-based scene-cut detection and scene-aware crop trajectories.
- Emotion2Vec inference; current motion cues do not identify the speaker's actual emotional state.
- Phi-3.5-Vision visual reasoning and MobileSAM subject masks/tracking.
- Live ExoPlayer preview parity for the new export motion effects.
- Post-render exact-duration / decodability / A/V sync validation.
- Device-specific GPU/NPU benchmarking and adaptive backend selection.

### Research references reviewed

- AutoClip (local-first stages, transcript-based candidate selection, speaker-tracked reframe): https://github.com/artbyjazi/autoclip
- PromptCut (Android/Kotlin + Media3, structured edit plan, story-based cuts, validation before render): https://github.com/codejawk/promptCut
- VideoHighlighter (multi-signal discovery and transparent scoring evidence): https://github.com/Aseiel/VideoHighlighter
- LiteRT-LM Android configuration and thinking controls: https://developers.google.com/edge/litert-lm/android
- Media3 Transformer custom timestamp-dependent MatrixTransformation: https://developer.android.com/media/implement/editing-app
- Sherpa-ONNX offline recognizer / Whisper greedy decoding: https://github.com/k2-fsa/sherpa-onnx

These repositories were reviewed for architecture patterns. No third-party source files were copied into DigiClips Pro. Check their current licenses before any future direct code reuse.
