# DigiClips Pro 21.5.5 — Release audit fixes

## Fixed
- History persistence now writes a synced temporary snapshot and replaces the primary file atomically when supported.
- A last-known-good backup is retained only when the current primary history file parses successfully.
- If the primary history file is missing, truncated, or malformed, the repository attempts to recover from the backup and restore the primary file.
- Failed writes clean up temporary files and do not intentionally replace the last valid primary snapshot.
- Version updated to 21.5.5 (versionCode 38).

## Retested
- All existing Python and source-contract verification scripts.
- New history-integrity source contracts: 7/7.
- Kotlin parser check for the changed HistoryRepository source found no syntax diagnostics; full type resolution was unavailable because Android/project dependencies are not present.
- ZIP integrity.

## Known release blockers
- Android Gradle build/unit tests cannot run: `gradle/wrapper/gradle-wrapper.jar` is missing and Gradle 8.11.1 is not installed.
- Android SDK is not configured and `app/libs/sherpa-onnx-2.0.3.aar` is absent.
- No emulator or physical Android device is available for UI, playback, export, permissions, share-intent, or lifecycle tests.
- Pipeline job persistence stores job parameters/status/stage but not completed artifacts/checkpoints. A redelivered job can restart work rather than resume from the last completed artifact.
- Local AI quality, real YouTube selected-window extraction, real live capture, and preview/export visual parity remain unverified on device.

This is an audited source update, not a verified APK or production release approval.
