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
