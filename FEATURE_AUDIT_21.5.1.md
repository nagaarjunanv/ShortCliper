# Feature audit — DigiClips Pro 21.5.1

## Review passes performed
1. **Implementation review:** traced editor state -> Compose preview -> Media3 composition -> history serialization.
2. **Static contract review:** checked active route selectors, recovered VOD/Live wiring, gaming preview wiring, export crop wiring, and state persistence.
3. **Pure Kotlin geometry review:** compiled and exercised normalized crop movement and resize operations outside Android.
4. **Python workflow review:** ran existing offline tests for metadata-first VOD, selected-window adapter, transcript scoring bridge, and mocked live-chat spike orchestration.

This runtime does not provide independent autonomous subagents. These are separate review passes, not claims that hidden subagents were spawned.

## Gaming layout findings and changes
| Area | Before | 21.5.1 source status |
|---|---|---|
| Move crop | Drag handler could use stale rectangle state | Uses latest Compose state and clamped geometry |
| Resize crop | Only bottom-right handle | Eight edge/corner handles |
| Main editor preview | Two uncropped views of the same source | Applies human/game crop rectangles to split panels |
| Split order | Preview did not consistently use selected order | Human/game top-bottom order applied |
| Split ratio | Applied to panel heights | Applied to panel heights and retained in export |
| Export | Media3 already used crop rectangles | Preserved; both tracks now receive motion keyframes |
| History | Gaming settings were not serialized | All editor-state fields are serialized/restored |
| Export confirmation | Single source player for every mode | Gaming mode shows crop split; other modes remain partial preview |

## Local AI pipeline — important remaining gap
The local source route now stores the recovered APK `_content_moments` results as `RawClipProposal` windows and uses them as the primary local selection source whenever valid transcript moments exist. The Pro audio/visual discovery score is fused as a confidence adjustment; Qwen is not allowed to replace the selected windows in this case. If no usable transcript moments exist (for example, no ASR transcript), the previous Pro Qwen/multi-signal route remains a fallback. The original APK's complete local Kotlin/model orchestration is still compiled into DEX and is not fully reconstructed from source. This is a materially different APK-derived local route, but not a byte-for-byte port of every compiled APK component.

## Other preview parity gap
The export confirmation for non-gaming modes still uses a simplified source-player preview and does not reproduce every Media3 composition/effect exactly. The main editor canvas is the primary editing preview, but final output parity still needs Android-device validation.

## Verification
- Python `compileall`: run for Python sources and tools.
- Offline VOD metadata-first test: run.
- Offline selected-window test: run.
- Recovered scorer/foundation fusion test: run.
- Mocked Live chat spike/HLS orchestration test: run; not a real live broadcast test.
- Gaming layout static contract test: 15/15 checks.
- Pure Kotlin crop geometry smoke test: compile/run outside Android.
- Android Gradle build: not run; wrapper JAR and `app/libs/sherpa-onnx-2.0.3.aar` are absent, Gradle/Android SDK unavailable.
- Device/emulator tests: not run.
- Real YouTube HLS/DASH and live capture: not verified.

## Release decision
**Not approved as a complete requirement-satisfying release.** The gaming editor source defects are repaired, but the Local AI pipeline replacement and full Android build/device verification remain release blockers.
