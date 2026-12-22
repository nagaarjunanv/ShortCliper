# DigiClips Pro 21.5.7 — release audit

## Delivered in this source update
- YouTube VOD download format fallback and bounded retries.
- Stale metadata refresh after format-selection failures.
- Partial-download cleanup and minimum file-size validation.
- User-readable terminal download diagnostics.
- Offline regression coverage for format fallback.

## Not delivered / not claimed
- The PySceneDetect vs TransNetV2 A/B switch is not yet wired. The baseline source has neither an Android-ready PySceneDetect backend nor TransNetV2 ONNX runtime/model assets. Showing a working selector without those dependencies would be misleading.
- This change does not bypass private, age-gated, members-only, region-restricted or other access controls.
- A format fallback cannot guarantee downloads when YouTube requires a token, authentication or a newer extractor.

## Verification
- ZIP integrity: checked after packaging.
- Python compileall and static/offline tests: recorded in `BUILD_STATUS.md`.
- Real YouTube network tests: not run in this environment.
- Android build/device tests: not run; baseline release audit lists missing Gradle wrapper JAR, Gradle 8.11.1, Android SDK and Sherpa AAR.

**Status: source candidate, not a production APK.**
