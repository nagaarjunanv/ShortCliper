# DigiClips Pro 21.5.2 — gaming preview and workflow UX repair

## Changes

- Gaming preview and export-confirmation preview now inflate the existing TextureView-backed PlayerView layout before applying crop transforms. The previous default PlayerView used a SurfaceView, which does not reliably follow parent Compose graphics transforms; this explains why crop adjustments could appear unchanged in the preview.
- Crop drag and resize now share one gesture recognizer. Touches near an edge/corner resize that edge; touches inside the box move it. This avoids competing parent/child drag recognizers.
- Eight resize handles remain visible, with minimum-size and frame-boundary protection.
- Crop geometry is normalized before preview and export, protecting against invalid or stale history values, inverted edges, NaN and out-of-range coordinates.
- Pipeline progress is presented as three user-facing stages: Prepare footage; Find the best moments; Create your clips. Internal import/transcription steps are grouped into stage one. The distracting tap mini-game was removed.
- Stage timers follow the grouped user-facing stage, so internal stage transitions do not appear as skipped user steps.
- Added deterministic Kotlin geometry smoke tests covering all eight handles, frame boundaries, minimum crop dimensions, invalid persisted values and non-finite drag deltas.
- Added an open-source reuse/licensing review. MIT project OpenCut is documented as an architecture reference only; no external source code was copied in this patch. GPL/AGPL projects are not imported without a licensing decision.

## Version

- applicationId: `com.digiclips.pro` (unchanged)
- versionName: `21.5.2`
- versionCode: `35`

## Important limits

- This patch addresses the gaming crop interaction/preview surface issue and progress-screen presentation. It does not prove final export parity on a physical Android device.
- The screenshot's 226-second transcription time remains a measured performance concern. This patch does not claim to reduce ASR compute time; a safe optimization needs profiling on the target phone and real footage.
- Local AI selection still uses the recovered APK transcript-moment scorer as primary when valid moments exist, with Pro signal fusion and fallback. It is not a byte-for-byte reconstruction of compiled Kotlin from the original APK.
- No Android APK was built in this environment because the project still lacks the Gradle wrapper JAR and `app/libs/sherpa-onnx-2.0.3.aar`; no device/emulator was available.
