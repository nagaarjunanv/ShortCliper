# DigiClips Pro 21.2.0 — Recovered Engine Fusion + Analysis Cache

## Integrated
- Connected recovered `clipper_engine` moment scoring to Pro's existing YouTube import result, reusing its yt-dlp metadata and timed caption response rather than issuing a second metadata request.
- Added `foundation_moment` evidence to the multi-signal candidate discovery scorer with confidence weighting.
- Passed recovered hook, summary, why-viral and score context into the existing Pro Qwen ranking prompt. Qwen remains the active on-device LLM.
- Added duration-aware ASR selection: Base is preferred for long sources, Tiny is the faster long-source fallback, and Small is preferred for short sources when installed. This avoids automatically choosing the slowest Small model for every long video.
- Added metadata-validated YouTube source reuse: repeated imports re-probe video ID/duration/upload date and reuse the existing downloaded source when it still matches, allowing the audio-analysis cache to hit instead of downloading the full video again.
- Added durable audio analysis caching for RMS bins, word cues, VAD intervals, and timing metadata. Cache invalidates when the source URI/revision, duration, language, or installed model-file signature changes.
- Added atomic file replacement for persisted job state and cached audio analysis.
- Prevented service redelivery from re-running jobs already marked completed or cancelled.
- Added unit tests for recovered-moment signal fusion, audio-cache round trip and cache invalidation.
- Preserved package ID `com.digiclips.pro`, minSdk 26, existing studios and Media3 timeline rendering.

## Deliberately not wired into the active VOD renderer
- The recovered selected-window downloader emits fragment files. The current editor expects the original full-source URI and original source timestamps. Connecting those without a fragment-to-source timeline mapping would create incorrect clip timestamps; therefore the active renderer continues using the full source.
- The recovered `llm_analyzer.py` depends on `llama_cpp`, which is not an available Android Chaquopy dependency. Pro's Qwen LiteRT engine remains active.
- The live-stream engine is retained and callable, but a full live capture workflow is not exposed by the current VOD UI.
- The legacy transcription helper is retained; Sherpa/Whisper remains the active ASR to avoid redundant decoding.

## Verification status
- Python syntax compilation: run during packaging.
- Recovered-engine synthetic metadata scoring smoke test: run during packaging.
- Full Android Gradle build and Kotlin/JUnit suite: not run in this environment because the Gradle wrapper JAR and Sherpa AAR are absent, no system Gradle is installed, and outbound network/DNS is unavailable.
- No APK or device/emulator test is claimed.
