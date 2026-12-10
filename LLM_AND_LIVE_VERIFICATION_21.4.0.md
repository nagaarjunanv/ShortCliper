# LLM and Live Verification Notes — 21.4.0

## Is recovered llm_analyzer.py required?
No, not as a second neural LLM. The original APK's file supports optional llama-cpp GGUF inference and a transcript NLP fallback. DigiClips Pro already uses Qwen LiteRT as its neural ranking model. This release calls the recovered module with an empty model path, which explicitly selects its NLP fallback and does not import/load `llama_cpp`.

## Live verification status
The deterministic offline harness stubs the live preflight, chat poll and HLS capture functions. It verifies the orchestration contract: no capture until a chat spike, successful capture path validation, trigger metadata propagation, and monitor shutdown. It does not prove that YouTube currently exposes chat/HLS to this device, nor that a real broadcast can be captured. Real verification requires a currently-live public YouTube URL, working network access, Android device execution and review of the resulting MP4.

## Selective VOD status
The service now calls the recovered selective-window downloader for final selected moments, then muxes each window for Media3. The existing full-source scan is still retained for accurate audio/visual analysis; true metadata-first selective-only import remains a follow-up, not a claimed feature of this release.
