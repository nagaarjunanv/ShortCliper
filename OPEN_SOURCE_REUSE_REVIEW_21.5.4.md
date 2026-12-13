# Open-source reference review — 21.5.4

The user requested a cleaner History/Results experience and a more polished editor. Public repository documentation and surfaced licence files were reviewed for applicable patterns.

| Project | Licence | Relevant reference | Use in this update |
|---|---|---|---|
| OpenCut Android (`zaitxcode/opencut`) | MIT | Project-first flow, compact tool navigation, local-first model, a shared preview/export composition path | UI and architecture reference only; no source files copied |
| LibreCuts (`tharunbirla/LibreCuts`) | MIT | Mobile-first editor workflow, crop/overlay/caption controls, preview and export behavior, project persistence | UX and feature reference only; no source files copied |
| TheCut (`AntonioPennino/TheCut`) | MIT | Creator-oriented editing controls and export flow | Reference only; no source files copied |
| Videomator | AGPL-3.0-only | Multi-track editing and preview/export parity | Not copied; separate licence review required before reuse |
| Open Video Editor | GPL-3.0-or-later | Media3 + Compose editing patterns | Not copied; separate licence review required before reuse |

## Scope and licensing
- This is a selective design/architecture reference, not a claim that every line of every public repository was audited.
- MIT licence notices must be retained if source code is copied in a future release.
- GPL/AGPL source is not imported into this project by this patch.
- The update contains DigiClips-native Compose UI changes only.
