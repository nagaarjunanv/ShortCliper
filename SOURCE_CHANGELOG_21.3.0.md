# DigiClips Pro 21.3.0

- Added Android source routing so active YouTube Live URLs cannot be sent to the VOD full-download function.
- Connected recovered live chat spike monitoring and HLS fragment capture to the existing Pro analysis/render pipeline.
- Connected recovered APK content-moment scoring to Pro's local ASR word cues, avoiding a duplicate transcription pass.
- Reused the live preflight yt-dlp info object for VOD import to avoid duplicate metadata extraction; preserved validated source-file reuse.
- Corrected active-live detection so `was_live` archived streams are not treated as currently live.
- Added offline synthetic tests for local transcript scoring and live chat spike -> HLS capture routing.
- Bumped Android version to 21.3.0 (versionCode 31).
- Documented unimplemented selected-window-to-Media3 timeline integration and build/device verification blockers.
