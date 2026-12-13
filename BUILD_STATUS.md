# Build status — DigiClips Pro 21.5.2

- Source version: 21.5.2 (versionCode 35)
- Application ID: `com.digiclips.pro`
- minSdk: 26; targetSdk: 35
- Python compileall: PASS
- Offline unified pipeline test: PASS
- Foundation fusion/cache test: PASS
- Selective-window mock test: PASS
- APK metadata-first test: PASS
- Static source contracts: 26/26 PASS
- Gaming + UX contracts: 23/23 PASS
- Kotlin crop geometry smoke test: PASS (all handles, edge clamps, min dimensions, invalid persisted values, non-finite deltas, 5,000 randomized resize cases)
- ZIP integrity: PASS
- Android Gradle build: NOT RUN — `gradle/wrapper/gradle-wrapper.jar` and `app/libs/sherpa-onnx-2.0.3.aar` are absent; Gradle/Android SDK unavailable.
- Android device/emulator tests: NOT RUN.
- APK artifact: NOT BUILT.

Static and offline checks do not prove Android compilation, actual touch behaviour, Media3 export parity, real YouTube downloads or live capture. The 226-second ASR time in the supplied screenshot remains a performance profiling item; this patch does not claim to have accelerated transcription.
