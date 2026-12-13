# DigiClips Pro 21.5.6 — option functionality audit

This is a source inspection and static-contract audit. It is not a runtime pass report.

| Option family | Available choices / conditions | Source wiring | Current verification status |
|---|---|---|---|
| Source input | Local file, YouTube VOD, Live Stream | Separate route selection and pipeline paths | Static wiring only; real providers/streams not verified |
| Generation | 1–5 clips; 20/30/40/60 s; 9:16 or 16:9; 480p/720p/1080p | Config and editor/export state | Static wiring; no real export validation |
| Trim & speed | In/out range, playback speed | Editor state, preview transport, Media3 clipping/speed | Static wiring; edge and A/V sync tests blocked |
| Layout | Blur BG, Fill Color, Full Crop, Gaming Split, Face Track, Dual PiP, Cinema Fit | Live preview and Media3 renderer branches; confirmation preview now branches for all seven | Static wiring only; pixel parity/device testing open |
| Gaming crop | Human/game crop rectangles, 8 handles, order, split ratio | Gesture editor, persisted state, Media3 crop | 23/23 source contracts; no device gesture test |
| Dual PiP | Corner and size | Main and confirmation preview; Media3 composition | Uses the same source twice; independent second source is not available |
| Hook | Enable, text, six varieties, background toggle/color, position, scale, font | Editor controls, live preview, confirmation preview, export overlay | Static wiring; no visual screenshot comparison |
| Captions | Enable, language, uppercase, background, color, position, size, font, six animation choices, cue editing | ASR/editor, live preview and export overlay | Static wiring; animation-specific visual QA remains |
| Brand | Logo file, square/circle, corner, scale, opacity; brand text/color/position | Editor, live/confirmation preview, export overlay | Static wiring; URI persistence and export need device test |
| Watermark | Off, corner, tiled; opacity | Editor, live/confirmation preview, export overlay | Static wiring; visual QA open |
| Badge | Enable, text, color, position, scale | Editor, live preview and export overlay | Confirmation preview shows badge but position/scale are approximate |
| Filters & FX | Six filter presets; motion keyframes (zoom, punch-in, zoom-out, shake) | Editor/live preview and Media3 effects | Static wiring; visual/audio render tests open |
| Results | Save to Gallery, Edit in Studio, YouTube, Instagram, More Share Options | Actions and icon labels present | Static wiring; actual installed-app/share URI/gallery tests open |
| Subtitle file export | `.srt` | Removed from Results UI and callback | Static source check passes; input subtitle parsing deliberately retained |
| History | Compact history, select/delete confirmations, saved clip retention | Repository and UI | Static checks; history persistence fix source contracts pass |
| Model manager | Model catalogue/download/selection | Model manager and storage classes | Static wiring; model digest/integrity verification remains open |

## Release blockers / open verification
- Gradle wrapper JAR missing; Gradle 8.11.1 not installed, so Android build and unit tests cannot run.
- Android SDK and Sherpa ONNX AAR are absent in the current workspace.
- No emulator or physical device is available for runtime tests, screenshot goldens, gesture tests, playback, export, share or gallery validation.
- Pipeline recovery still lacks persisted stage artifacts/checkpoints for true resume.
- Exact-duration policy is not consistently guaranteed when source windows are insufficient.
- Model SHA-256 verification and comprehensive post-export validation are not established.
- YouTube/Live capture and local AI quality need real-source and representative-footage tests.
