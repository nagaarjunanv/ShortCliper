# DigiClips Pro 21.5.6 — source candidate review

## User-requested changes applied
- Expanded the export-confirmation preview to handle all seven layout modes, including Dual PiP and blur/fill/cinema backgrounds.
- Added hook background, filter, caption, brand, badge and watermark overlay previews; added portrait/landscape preview sizing and Face Track center translation.
- Added Edit and Save icons to Results actions.
- Removed the `.srt` export UI/action/callback. In-video captions and source subtitle ingestion remain intact.
- Bumped version to 21.5.6 / versionCode 39.

## Validation
- Python compileall passed.
- Static verification suite passed (see `BUILD_STATUS.md`).
- ZIP integrity will be checked after packaging.
- Android build/unit tests could not run because the wrapper JAR and Gradle 8.11.1 are unavailable. Android SDK and Sherpa AAR are also missing.
- No device/emulator validation was possible.

## Important unresolved issues
- The confirmation preview remains a Compose/Media3 approximation, not a frame captured from the actual export renderer. Badge position/scale and caption animation timing are not fully identical. Runtime screenshot comparisons are required before claiming preview parity.
- Dual PiP displays two views of the same source; the editor does not currently offer a second independent source picker.
- Gaming Split is based on two crop regions from the same source recording.
- Other previously identified issues remain in the release audit until independently verified: true pipeline artifact recovery, exact-duration guarantees, model digest integrity, post-export validation, real YouTube/Live capture, on-device AI quality, and share/gallery behavior.
- The option-by-option source audit is in `OPTION_FUNCTIONALITY_AUDIT_21.5.6.md`.

## Approval
**Not production approved.** This archive is a source candidate for review. It must not be described as a tested APK or as having all issues fixed. Full Android compilation, runtime preview comparisons, export validation and device/network testing are required before final delivery.
