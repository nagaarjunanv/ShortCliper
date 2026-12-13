# Open-source and reference review — 21.5.2

## User-provided reference

- `DIGICLIPS 1.0.15.apk+` was inspected as the user's supplied functional reference bundle.
- The recovered Python modules already present in this source tree are the only APK code reused in this update. Compiled Kotlin/Dex behaviour is not represented as source and is not claimed to have been reconstructed from class-name strings.
- No proprietary third-party APK assets or decompiled Kotlin implementation were copied into this patch.

## Public projects reviewed

| Project | License surfaced by project listing/repository | Useful reference | Reuse decision |
|---|---|---|---|
| [OpenCut Android](https://github.com/zaitxcode/opencut) | MIT | Layered preview renderer and exporter share a rendering model; crop, transform and keyframe concepts | Suitable for selective reuse after downloading and reviewing exact source files and preserving MIT notices. This patch uses it as an architecture reference only; no source files were copied. |
| [Videomator](https://f-droid.org/packages/org.videomator/) | AGPL-3.0-only | Multi-track preview/export, touch trim/crop, autosave and platform-codec workflow | Not copied. AGPL obligations need an explicit product/licensing decision before integration. |
| [Open Video Editor](https://f-droid.org/en/packages/io.github.devhyper.openvideoeditor/) | GPL-3.0-or-later | Media3 + Compose editor patterns and trim/crop/rotate flows | Not copied. GPL obligations need an explicit product/licensing decision before integration. |
| [LibreCuts](https://github.com/tharunbirla/LibreCuts) | Reported MIT by its project overview | Local-first clip editing, masks, captions and export | Architecture candidate only; exact source and license file were not fetched into this workspace, so no code was copied. |

## Integration rule

Prefer MIT/BSD/Apache-2.0 components where the exact repository revision, license file, notices, dependencies and Android compatibility can be inspected. Do not paste code from GPL/AGPL projects into this app without an explicit decision to satisfy the corresponding source-distribution obligations. The user-provided APK is a behavioural reference, not proof of ownership of every embedded dependency or asset.

## External references

- Android Media3 editing guide: https://developer.android.com/media/implement/editing-app
- OpenCut repository: https://github.com/zaitxcode/opencut
- Videomator listing and AGPL-3.0-only license: https://f-droid.org/packages/org.videomator/
- Open Video Editor listing: https://f-droid.org/en/packages/io.github.devhyper.openvideoeditor/
