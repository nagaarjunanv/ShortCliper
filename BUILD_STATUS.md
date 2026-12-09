# DigiClips Pro 21.2.0 build and verification status

## Deliverable

This archive is the DigiClips Pro 21.2.0 Android Studio source project based on the supplied v21 source ZIP, with recovered DigiClips 1.0.15 engine fusion, analysis caching and reliability improvements.

## Verified in this environment

- Original APK+ bundle ZIP integrity: passed.
- Original DigiClips Pro v21 ZIP integrity: passed.
- Updated Python source syntax compilation: passed for all `.py` files.
- Python runtime import smoke test: blocked in this container because `yt_dlp` is not installed in the local Python environment; the Android Chaquopy configuration installs `yt-dlp` during the app build.
- Static presence checks: passed for BrandKit logo-shape persistence, Storage Access Framework picker, Media3 cancellation, expanded history serialization and recovered foundation modules.
- Updated source ZIP integrity: checked after packaging.

## Not verified

- Kotlin/Android Gradle compilation and unit-test execution were not run.
- The source archive is missing `gradle/wrapper/gradle-wrapper.jar`.
- The source archive is missing `app/libs/sherpa-onnx-2.0.3.aar`.
- No Android device/emulator installation or render/export test was run.
- No signed APK was generated. A release signing key was not supplied.

The CI workflow already downloads and SHA-256 verifies the Sherpa AAR. Restore the Gradle wrapper JAR (or use installed Gradle 8.11.1) and run `gradle testDebugUnitTest assembleDebug` before treating this as a build-verified release.


## 21.2.0 verification addendum
- Python source compilation passed.
- Duration-aware ASR selection added to reduce long-video latency when Base or Tiny is installed; no device benchmark is available.
- Recovered scoring adapter synthetic test passed with timed caption fixtures.
- Repeat-import smoke test passed: source metadata was revalidated and the video bytes were not downloaded a second time.
- Kotlin source/unit tests added for recovered-moment signal fusion and audio-cache round-trip/invalidation; they have not been executed because Gradle cannot be bootstrapped in this offline environment.
- Android build remains unverified: no `gradle-wrapper.jar`, no `app/libs/sherpa-onnx-2.0.3.aar`, no system Gradle, and DNS/network access to Gradle/GitHub is unavailable.
- No installable APK, runtime performance benchmark, or physical-device compatibility claim is made.
