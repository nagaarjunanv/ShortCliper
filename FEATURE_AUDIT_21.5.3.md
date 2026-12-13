# Feature and QA audit — 21.5.3

## UI option coverage (static contracts)
- [x] Local / YouTube VOD / Live Stream source selectors remain visible.
- [x] Local OpenDocument video picker retained; URI grant persistence guarded.
- [x] Local metadata retriever released in success and failure paths.
- [x] Clip count 1–5.
- [x] Clip duration presets 20 / 30 / 40 / 60 seconds.
- [x] 9:16 / 16:9.
- [x] All ExportResolution entries remain selectable.
- [x] Caption enable/disable and language choices.
- [x] Hook enable/disable and custom hook.
- [x] Five active-word highlight colours.
- [x] AI Brain, Brand Studio, Projects/History and theme controls.
- [x] Remote URL blank-state disables the primary action.
- [x] Error message remains visible.
- [x] Three-stage progress view retained.

## Existing engine/editor regression checks
The existing 21.5.2 source test scripts were rerun against this source tree. They check APK-native VOD ordering, metadata reuse, selected-window adapter contracts, local recovered moment selection, live chat/capture orchestration, crop geometry integration, gaming preview/export contracts and persisted editor fields. Passing these checks is not proof of Android runtime success.

## Failure, boundary and resilience checks
- [x] MediaMetadataRetriever release is protected by `finally`.
- [x] URI permission persistence is guarded against provider exceptions.
- [x] Blank remote URL cannot trigger the remote primary action.
- [x] Crop geometry smoke test covers all eight handles, edge clamps, minimum size, invalid persisted coordinates, NaN/infinite deltas and 5,000 randomized cases.
- [ ] Full Compose compile and Android lint — blocked by missing wrapper JAR / Android SDK / dependency AAR.
- [ ] Runtime tap/scroll/keyboard/insets/accessibility checks on Android devices — not run.
- [ ] Real media picker/provider permission revocation tests — not run.
- [ ] Real YouTube VOD / live stream / local footage end-to-end tests — not run.
- [ ] Device memory pressure, rotation, process death, storage-full and export-cancel integration tests — not run.

## Release gate
Do not label this source package as a verified APK. Build in Android Studio, then run the uncompleted device tests above before release approval.
