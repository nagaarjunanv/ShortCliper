# Build status — DigiClips Pro 21.5.1

- Source version: 21.5.1 (versionCode 34)
- Application ID: `com.digiclips.pro`
- minSdk: 26; targetSdk: 35
- Python compileall: PASS
- Offline VOD metadata-first contract test: PASS
- Offline unified pipeline test: PASS (APK recovered transcript moments are primary when available; Qwen is fallback)
- Offline foundation bridge/cache test: PASS
- Offline selective-window mock test: PASS
- Offline APK metadata-first test: PASS
- Static source contracts: 26/26 PASS
- Gaming editor static contracts: 15/15 PASS
- Pure Kotlin crop geometry smoke test: PASS
- Android Gradle build: NOT RUN — `gradle/wrapper/gradle-wrapper.jar` and `app/libs/sherpa-onnx-2.0.3.aar` are absent; Gradle/Android SDK unavailable.
- Android device/emulator tests: NOT RUN.
- APK artifact: NOT BUILT.

This is an Android Studio source archive. Passing offline/static checks does not prove Android compilation, actual Media3 rendering, real YouTube downloads, or real live capture.
