# Feature audit — DigiClips Pro 21.5.2

## Screenshot-derived findings

- The previous screen showed four implementation substeps and a mini-game. The UI now groups those substeps into three user-facing stages.
- The screenshot showed 226 seconds spent in transcription and 29 seconds in rendering, while AI selection showed 0 seconds. This is consistent with the AI selection pass completing quickly after the expensive transcription stage; the new display groups import/audio/transcription so the user is not shown a misleading standalone stage sequence. The 226-second ASR cost is not fixed by a UI change and remains a device profiling item.

## Gaming layout root-cause repair

- The gaming preview transformed a default `PlayerView`. That view uses a `SurfaceView` by default. Applying Compose `graphicsLayer` transforms to a `SurfaceView` hosted by `AndroidView` is not reliable because the video surface is separately composed.
- The project already includes `player_view_texture.xml` with `surface_type="texture_view"`. The transformed gaming preview now uses that layout, so crop scale and translation are applied to a transformable texture surface.
- Crop movement and resizing previously used nested drag detectors (one on the crop rectangle and another on each handle). They now use one pointer stream and classify the initial touch as move/edge/corner resize.
- Geometry is normalized before editing, preview and export; invalid legacy state cannot produce inverted or non-finite crop bounds.

## Validation

- Positive geometry: all eight resize handles preserve a valid rectangle.
- Boundary geometry: attempts to drag beyond all four frame edges clamp to the frame.
- Minimum dimensions: width and height never fall below 8% of source frame.
- Invalid history values: NaN, infinity, inverted and undersized rectangles normalize to valid coordinates.
- Invalid gesture deltas: non-finite deltas are treated as zero.
- Preview contract: both gaming tracks use their own crop rectangles; order and split ratio remain state-driven; preview uses TextureView-backed PlayerView.
- Export contract: both crop rectangles are normalized and applied to their respective Media3 tracks.
- Workflow UX: exactly three user-facing stages; internal stages 1 and 2 map to preparation; mini-game removed.

## Not verified

- Android Gradle build, APK install, physical-device crop touch behaviour and final MP4 pixel parity were not run.
- No real footage was available for objective local-hook accuracy scoring.
- No end-to-end benchmark was run on the user's phone. The 226-second transcription stage remains open for profiling.

## Release decision

Source-level patch and offline checks pass. This is **not an Android-device-approved release** until a successful build, cropper touch test and rendered MP4 comparison are completed on a device.
