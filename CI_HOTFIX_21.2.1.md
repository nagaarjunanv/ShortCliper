# DigiClips Pro 21.2.1 CI hotfix

## Reported failure
`:app:compileDebugUnitTestKotlin` failed at `AudioAnalysisCacheTest.kt` because Kotlin's `createTempDir()` API is deprecated.

## Change
- Replaced `createTempDir(prefix = "audio-cache-test")` with `kotlin.io.path.createTempDirectory(prefix = "audio-cache-test").toFile()`.
- Added the explicit `kotlin.io.path.createTempDirectory` import.
- Kept the existing `File`-based test setup and recursive cleanup unchanged.
- Scanned `app/src` Kotlin sources: no remaining `createTempDir(` calls found.

## Verification
- Source-level check: PASS (deprecated call absent; replacement import and call present).
- ZIP integrity: checked after packaging.
- Full Gradle/Kotlin test task: NOT RUN in this environment. This patch addresses the exact compiler diagnostic supplied, but a successful CI run is still required to verify the complete project build and tests.
