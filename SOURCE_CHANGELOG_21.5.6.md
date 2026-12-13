# DigiClips Pro 21.5.6 — editor preview and Results actions

## Changes in this source candidate
- Updated the editor's Export Preview to branch across all seven canvas layout modes rather than rendering only Gaming Split or a generic player.
- Added preview rendering for Dual PiP, blur/fill/cinema backgrounds, filters, hook background/color/position/scale/font, caption visibility/background/position/font/scale, brand logo, brand text, badge and watermark overlays.
- Made the editor preview frame follow portrait versus landscape output orientation.
- Applied the Face Track horizontal center setting to both live and confirmation preview surfaces.
- Added Save and Edit icons to the Results actions.
- Removed the `.srt` export action and callback from Results. Caption cues and in-video caption rendering remain; `.srt`/`.vtt` source subtitle parsing remains for input compatibility.
- Version: 21.5.6 (versionCode 39); application ID unchanged.

## Important limitations
- Preview parity is still not proven by Android screenshot/instrumented tests. Preview and Media3 export are separate rendering implementations.
- Dual PiP currently uses two views of the same selected source video; there is no independent second-camera/media-source selector in the current editor model.
- Gaming Split also uses two crops of the same selected source recording, as designed for recordings that already contain gameplay and facecam in one frame.
- Badge position/scale and some animation timing are not pixel-identical in the confirmation preview. The confirmation view is an approximation, not a rendered export frame.
- No claim is made that every feature is production-verified. External-source, export, gallery/share, lifecycle and device-specific conditions remain open until exercised on Android hardware.
