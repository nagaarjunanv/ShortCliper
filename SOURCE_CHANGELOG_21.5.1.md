# DigiClips Pro 21.5.1 — Gaming layout preview and editor-state repair

## Fixed in this source update
- Gaming split preview now applies the selected human and game crop rectangles to their respective preview panels.
- Preview honors human/game top-bottom order and the split ratio.
- Export confirmation now displays the gaming crop split rather than a single uncropped source player.
- Gaming crop boxes can be moved and resized from all eight handles; normalized geometry is clamped and cannot invert or leave the source frame.
- Both gaming tracks now receive the same motion-keyframe effect in Media3 export.
- History now saves and restores every `ClipEditorState` field, including gaming crop rectangles, split ratio, crop order, layout, hook, caption, badge, filter, PiP, face-track and brand settings.
- Added crop geometry unit tests and static gaming preview/persistence contracts.
- Local ASR-derived moments from the recovered APK `_content_moments` scorer now become the primary local clip windows when available; local audio/visual signals adjust confidence, and the previous Pro Qwen candidate-ranking path is only a fallback when the recovered scorer has no usable moments.

## Explicitly not fixed / release blockers
- The original APK's compiled Kotlin local engine and native model orchestration are not byte-for-byte reconstructed. 21.5.1 uses the recovered APK transcript moment scorer as the primary local selection engine when transcript moments exist, with Pro audio/visual signals used to adjust confidence and the Pro Qwen ranker retained only as a fallback. This is an APK-derived local route, not a complete source-level recreation of every compiled APK Kotlin component.
- The export-confirmation dialog for non-gaming layouts is still not a pixel-identical Media3 render preview. Do not treat it as proof of final export parity.
- Android Gradle build and device behavior have not been verified in this environment.

## Version
- Application ID: `com.digiclips.pro`
- minSdk: 26
- targetSdk: 35
- versionName: 21.5.1
- versionCode: 34
