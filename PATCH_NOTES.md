# DigiClips Pro 20.1 source hotfix notes

This patch is based on the uploaded `digiclips-pro-v20-hotfix (1).zip` source.

## Applied source changes

1. **Results clip switching:** the `PlayerView` now updates its attached ExoPlayer when the selected result changes. This addresses the stale PlayerView reference that could leave Clip 2 (or a switch back to Clip 1) showing the wrong/stopped player.
2. **Editor clip identity:** editor state is now keyed by the complete incoming `ClipEditorState`, not just the source URI. This prevents two clips cut from the same source URI from inheriting each other's trim metadata.
3. **Editor PlayerView:** the AndroidView update block reattaches the current ExoPlayer and updates fit/zoom resize mode when the layout changes.
4. **Full Crop preview:** the editor preview uses Media3 `RESIZE_MODE_ZOOM` for Full Crop / Face Track and Fit for other layouts.
5. **Hook background:** added `showHookBackground`, defaulting to off. The preview and export renderer only draw the hook pill when enabled. Added a bounded vertical-position slider; hook text is line-wrapped and constrained to a safe width during export.
6. **Caption background:** preview now honours `showCaptionBackground`, matching the export renderer's existing optional-background behavior.
7. **Caption grouping:** preview now reflects One-By-One and Word Build-Up grouping rather than always showing a fixed three-word group.
8. **Caption placement:** preview now uses `captionPosY`; added a bounded vertical-position slider.
9. **Caption animation export:** Pop/Bounce remains enlarged on the active word; Karaoke Glow and Neon Pulse now add active-word glow, Neon Pulse scales over the cue interval, and Slide Up moves the line over the active cue interval.
10. **Blur strength:** zero is now a valid setting that disables the Gaussian blur effect; the slider range is 0–25.

## Not claimed as verified/fixed

- **Blur BG layer order and full-frame blur:** the source still uses two Media3 sequences and a compositor. The correct z-order and final MP4 appearance must be verified on-device with Media3 1.11.1. The editor preview still does not render the duplicate-video blurred background behind the sharp foreground.
- **Gaming layout:** crop rectangles remain fixed/hard-coded, and the caption overlay is still attached to the facecam sequence. Independent draggable game/facecam crop rectangles and full-canvas overlays are not implemented in this patch.
- **Full Crop subject framing:** preview/export now agree on zoom-vs-fit mode, but there is no pan/zoom crop-position editor; center crop can still cut off off-centre subjects.
- **Runtime/export validation:** no Android SDK/Gradle executable or Gradle wrapper JAR was present in the supplied environment, and the Sherpa AAR is fetched by CI rather than included in the ZIP. This source patch has not been compiled or exercised on a device. Run the GitHub Actions build and test the listed scenarios before release.

## CI unit-test failure fix (20.1.2)

- Added `testImplementation("org.json:json:20240303")` so local JVM unit tests use a real `org.json.JSONObject` implementation instead of Android's mockable `android.jar` stubs.
- This addresses the reported `NullPointerException` at `PipelineJobRecoveryTest.kt:25` (`store.save(job)`), which is consistent with `JSONObject()` / `put()` being provided by Android test stubs while `unitTests.isReturnDefaultValues = true`.
- The production app continues to use the platform `org.json` implementation; this is a test-runtime dependency only.
- Not compiled in this environment; rerun `./gradlew :app:testDebugUnitTest` in CI to verify dependency resolution and test success.


## 20.1.3 hotfix — caption timing, compositor layer order, gameplay layout, hook-first selection

### Fixed
- **Blur BG compositor order:** Media3 uses sequence/input 0 as the overlay. The previous composition put the blurred background at input 0, which covered the sharp foreground and made the entire export appear blurred. The sharp FIT foreground is now input 0 and the same-clip blurred CROP background is input 1. Media3 Presentation's FIT padding is transparent where supported, so the blurred layer remains visible around the sharp original.
- **Fill BG compositor order:** applied the same foreground-first ordering so a solid background cannot cover the source video.
- **Gameplay compositor order:** facecam is now the first/foreground sequence in the upper panel; gameplay is the second/background sequence in the lower panel. Gameplay uses the full source before being cropped to its panel; the selected facecam corner crop remains separate and muted.
- **Gameplay editor preview:** added two synchronized preview panes matching the configured top/bottom split. The export crop remains the authoritative selected-corner crop.
- **Blur preview:** added a synchronized second player for the same source clip. The background player is zoom-filled and blurred on Android 12+; the sharp foreground player is FIT-scaled above it. The blur slider updates the preview layer and export GaussianBlur effect. On Android 8–11, the export blur still works but this live preview blur is not available through platform RenderEffect.
- **Caption visibility:** captions now appear only while a word cue is active; they clear before the first word, during pauses, and at/after the final word's exclusive end timestamp. Grouped captions no longer reveal future words and restart after a meaningful pause.
- **Caption word duration:** exact Whisper token timing no longer extends the final word to the entire VAD segment end. Word durations are capped to a word-length-based maximum so trailing silence does not retain the last caption.
- **Trimmed transcription timing:** editor re-transcription timestamps are shifted back to absolute source time, keeping preview, trim, and export cue windows aligned.
- **Playback-speed caption timing:** exported cue boundaries and animation progress are mapped to the speed-adjusted output timeline.
- **Story-aware selection:** Qwen prompt now explicitly prioritizes a complete hook phrase, minimum required setup, full payoff/reaction, and meaningful end boundaries. It is instructed not to invent events or cut arbitrarily to satisfy a target duration. Transcript chunks now include absolute per-word timestamps (not just 15-second bucket labels), and fractional-second Qwen boundaries are preserved when parsing JSON.
- **Boundary selection:** proposals are snapped to nearby VAD speech boundaries and short proposals are discarded instead of being padded with unrelated footage to reach an arbitrary minimum length.
- **Gallery save safety:** validates the rendered MP4 before copying and deletes a pending MediaStore row if the copy/publish operation fails. Gallery save continues to copy the exact rendered MP4, not re-render or blur it again.

### Tests added
- Caption timing tests for pre-speech, pause gaps, exclusive end boundaries, grouped phrase breaks, and playback speed.
- Transcript chunk test confirming per-word absolute timestamps are sent to the AI brain.
- Boundary-selection test confirming short highlights are not padded with unrelated footage.
- Sherpa timing test confirming the last word does not remain visible until the end of a long VAD segment.

### Validation limits
- Pure Kotlin caption/boundary helper sources and the extracted Sherpa timing helper compile with `kotlinc` in this environment.
- Full Android/Gradle build and device export test were not run here because the Gradle executable/wrapper JAR is unavailable. Please run the GitHub Actions Android build and test an actual landscape source clip on device before release.
- Non-contiguous multi-segment montage rendering is not implemented in this hotfix. The AI now chooses meaningful, non-overlapping highlight clips independently; each individual exported candidate remains one coherent continuous source interval.


## Caption grouping CI fix (20.1.4)

- Fixed `CaptionCueTiming.visibleStartIndex`: phrase grouping now scans backwards from the active spoken word, stopping at a meaningful pause or the maximum group size.
- This corrects the failing `groupedCaptionsRestartAfterMeaningfulPause` case where a pause immediately before the active word was not detected.
- Added regression coverage for maximum group size and the pause threshold.
- The `UnstableApi` message remains a warning and is unrelated to this assertion failure.
- ZIP integrity is checked; Android/Gradle tests must still be run in CI.

## 20.1.5 integrated preview-audio / result-preview hotfix

- Muted the secondary synchronized ExoPlayer (`blurBgPlayer`) at player creation and reasserted `volume = 0f` whenever editor playback configuration is applied. This player is visual-only in Blur BG and the secondary gameplay panel; the primary player remains the single audible preview source. This removes the doubled-audio/echo path in the editor preview.
- Export's Blur BG background `EditedMediaItem` already uses `setRemoveAudio(true)`; the foreground clip remains the only audio-bearing sequence. The hotfix preserves that export routing.
- Results preview no longer falls back to the original source URI when a rendered file is missing. It now shows an explicit unavailable message rather than presenting an unedited source as a successful rendered result.
- Version updated to 20.1.5-hotfix (versionCode 26).
- Static source checks and pure Kotlin smoke tests are run for this patch. A full Android Gradle build, Media3 export test, and device playback test are not available in this environment; see RELEASE_AUDIT_AND_ROADMAP.md.
- Gallery-save feedback now distinguishes a successful Movies path from an error message; missing/empty files are rejected by both save and share actions rather than being presented as valid exports.

## 20.1.6-ai-discovery — AI Brain discovery and reasoning upgrade

- Reworked the on-device text-reasoning prompt to prioritize story/payoff, hook strength, dialogue impact, context, and evidence-backed signal support. It explicitly forbids invented visual events, replay metrics, dialogue, or timestamps.
- Added `HighlightDiscovery`, a lightweight candidate-window stage that fuses available YouTube replay peaks, local RMS activity, Silero VAD speech intervals, and chapter context. It returns up to 10 candidate windows for downstream semantic ranking instead of treating the loudest window as the final highlight.
- Updated the YouTube extractor to return normalized replay heatmap peaks, creator chapters, and timestamped caption events when available. Heatmap absence is represented explicitly; no replay evidence is fabricated.
- Passed extracted YouTube caption context and candidate evidence into the language-model prompt. The local speech transcription remains the primary timestamped transcript.
- Added a separate `hookMarkerMs` field and restored the editor's source selection bounds to the full source duration. The AI hook position is no longer conflated with the selected trim interval.
- Added provider contracts and confidence gates for future visual reasoning, subject segmentation, and vocal-tone analysis. These are integration interfaces only; Phi-3.5-Vision, MobileSAM, and emotion2vec inference are NOT bundled or claimed active in this release.
- Version: `20.1.6-ai-discovery` (versionCode 27).

### Known limitations

- Current reasoning model remains the installed Qwen 3 text LLM. This project did not contain a Qwen-VL visual model to replace. Phi-3.5-Vision is not wired into LiteRT-LM by this patch.
- MobileSAM requires a compatible segmentation runtime/model, prompt generation, temporal mask tracking, and device benchmarks before text-behind effects can be enabled.
- emotion2vec requires a compatible Android inference package and audio-window adapter. Caption style remains transcript/timing-based until then.
- yt-dlp heatmap and subtitle availability varies by YouTube video and extractor response. Candidate discovery must work without them.
- Full Android Gradle build, instrumentation, device thermal/RAM benchmarking, and real-media acceptance tests remain required before production release.
- Added a YouTube subtitle-to-word-cue fallback: when local Sherpa transcription is unavailable or produces no cues, timestamped YouTube caption segments are converted to explicitly estimated word timings and speech intervals. Exact local token timestamps always take precedence.
- Changed the final heuristic blend so semantic AI story/hook reasoning carries 60% weight when available; pacing and lexical hook heuristics carry 15% each, and raw audio energy only 10%. Missing signals are reweighted rather than treated as zero.


## 20.1.7-ai-fast-exact — duration, latency, hook quality and motion keyframes

### Fixed / improved

1. **30-second clip duration:** candidate windows are created at the requested duration. LLM output now ranks candidate IDs and cannot supply replacement start/end times. The selector normalizes every selected window to the requested duration (or the complete source duration if the source itself is shorter). VAD snapping shifts the window while preserving its length.
2. **Trim range:** editor `windowMinMs/windowMaxMs` now equal the selected candidate's source range rather than the entire source. The trim controls cannot drift into unrelated source footage.
3. **LLM latency:** removed the per-transcript-chunk LLM loop from the active pipeline. It now sends only the top three cheap-signal candidates in one ranking call, then makes a separate short hook-copy call for the selected AI-ranked clips.
4. **Thinking/output limits:** LiteRT-LM `ThinkingConfig(enableThinking=false, thinkingTokenBudget=0)` is explicit, with bounded `maxOutputToken` values for ranking and hook generation. Qwen uses a four-thread CPU backend; no unsupported GPU assumption is made.
5. **Whisper/VAD efficiency:** Silero VAD `maxSpeechDuration` increased from 5 to 25 seconds and `minSilenceDuration` from 0.18 to 0.45 seconds. This should reduce very short VAD segments and repeated Whisper decoder calls; real device timing is not yet measured. Whisper greedy decoding is explicit. PCM frame copying now reuses a 512-sample buffer.
6. **Candidate signals:** RMS bins changed from five-second to one-second resolution. Cheap ranking now includes local peak energy, average energy, speech density, replay heatmap when available, chapter context, and speech punctuation emphasis.
7. **Hook quality:** separate five-option hook generation, six-word / 24-character limits, transcript-token overlap validation, and a grounded transcript fallback. Generic unsupported hooks are rejected.
8. **Motion keyframes:** generated clip state now carries time-relative motion keyframes. Emphatic speech punctuation produces a subtle punch-in; a coincident one-second RMS outlier can select a brief shake. Media3 Transformer applies these time-based MatrixTransformation effects during export. Keyframes are persisted in history.
9. **Measurement:** stage logs record audio/transcription, AI, and render elapsed milliseconds.

### Important boundaries / not claimed

- This release does **not** include actual Phi-3.5-Vision, MobileSAM, or emotion2vec inference. The current model is still Qwen 3 text-only.
- The new motion planner does not yet perform visual scene-cut detection or true emotion recognition. Punctuation and coarse audio-energy peaks are weak proxies only; the editor labels the effects as export-time keyframes.
- The live ExoPlayer editor preview does not yet reproduce the MatrixTransformation keyframes; the rendered MP4 is the effect-bearing output.
- No 4-minute device benchmark has been run. The new architecture reduces LLM calls from one per transcript chunk to one ranking pass plus one hook pass, and should reduce Whisper VAD segment count, but no percentage or 4–5 minute completion guarantee is claimed.
- No GPU backend is forced. The installed model and target GPU/NPU must be benchmarked before enabling acceleration.
- Full Android Gradle build and device export tests remain outstanding. The CI workflow downloads and SHA-256 verifies the Sherpa AAR; this local archive does not bundle that binary.
