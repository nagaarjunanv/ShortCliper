# DigiClips Pro 21.1.0 build and verification status

## Deliverable

This archive is an updated Android Studio source project based on the supplied DigiClips Pro v21 source ZIP, with recoverable DigiClips 1.0.15 Python foundation modules and targeted reliability fixes.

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
