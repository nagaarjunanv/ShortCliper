# Open-source reference review — 21.5.3

This release uses public projects as design and architecture references; it does not wholesale-import another editor or claim that all their features are present in DigiClips Pro.

| Project | Licence surfaced by repository/listing | Reference ideas used in review | Decision |
|---|---|---|---|
| OpenCut Android (`zaitxcode/opencut`) | MIT | Shared preview/export render model, project-first workflow, compact editing tools and local-first storage | Suitable for selective reuse after exact source-file and NOTICE review. This UI refresh uses the design principles only; no OpenCut source files copied. |
| LibreCuts (`tharunbirla/LibreCuts`) | MIT | Mobile-first home/editor workflow, local editing, overlays, captions, crop and hardware-export fallback concepts | Architecture and feature reference only; no source files copied in this release. |
| TheCut (`AntonioPennino/TheCut`) | MIT | Creator-oriented feature grouping, local hardware export, overlay and subtitle controls | Feature reference only; no source files copied in this release. |
| Open Video Editor (`io.github.devhyper.openvideoeditor`) | GPL-3.0-or-later | Media3 + Compose editing patterns and crop/rotate/trim controls | Not copied. GPL obligations require an explicit licensing decision before code integration. |
| Videomator | AGPL-3.0-only | Multi-track editing, preview/export parity and project persistence | Not copied. AGPL obligations require an explicit licensing decision before code integration. |

## Scope and honesty
- The public repository pages, feature documentation and surfaced licence information were reviewed. This is not a line-by-line audit of every file or every dependency in those repositories.
- The current patch is a DigiClips-native UI redesign. It does not contain third-party editor source copied wholesale.
- A future code-reuse proposal must pin an exact commit, inspect the exact files and complete dependency licences, preserve notices, check minSdk/API compatibility and add tests before integration.
- The user's supplied DigiClips APK is treated as a behavioural reference. Compiled DEX class names are not treated as proof of complete source implementation.
