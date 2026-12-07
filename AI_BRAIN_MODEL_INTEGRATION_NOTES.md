# DigiClips Pro — AI Brain Model Integration Notes (20.1.6)

## Current reality

- Qwen 3 in this app is the text reasoning model loaded through LiteRT-LM.
- It is not Qwen-VL and does not inspect video frames.
- Phi-3.5-Vision, MobileSAM, and emotion2vec are not installed or invoked by this release.
- The new provider interfaces are deliberate extension points, not claims of working inference.

## Why not blindly swap Qwen for Phi-3.5-Vision?

A vision-language model has different input preprocessing, image-token handling, memory requirements, and runtime compatibility from a text-only LLM. A model file that downloads successfully is not proof that the existing LiteRT-LM Engine can execute it. Benchmark and validate a supported Android export/runtime first. Keep the text LLM for transcript/story reasoning unless a replacement demonstrates equivalent structured-output reliability.

## MobileSAM requirements

A production text-behind effect needs more than one segmentation call:

1. Select a frame and generate a prompt box/point for the intended subject.
2. Run segmentation and validate confidence and mask geometry.
3. Track or regenerate the mask over subsequent frames.
4. Smooth temporal jitter and refine edges/hair where possible.
5. Disable the effect for any interval where the mask is unreliable.
6. Verify preview/export parity and keep the subject's face unobstructed.

## emotion2vec requirements

Run only on VAD speech windows. Preserve timestamps and confidence. Use a neutral style when confidence is low. Emotion labels are vocal-acoustic predictions and must not be presented as certain psychological states. Do not change transcript words based on the emotion model.

## Candidate discovery rules

- YouTube: use replay heatmap only if returned; add chapters and timestamped subtitles when available.
- Gallery: use local audio-energy bins and VAD speech intervals. Add audio-event detection only when a real model is available.
- Create up to 10 windows; semantic LLM ranking decides which are actual highlights.
- Sentence boundaries and complete payoff take precedence over raw peak locations.
- The hook timestamp is a marker, not the trim start. The user retains access to the full source range.


## 20.1.7 latency and output-contract update

- The active pipeline now ranks only the top three cheap-signal candidate windows in a single LLM request, then generates hook options separately for selected clips. The previous chunk-by-chunk LLM scan is no longer on the active path.
- LiteRT-LM thinking is explicitly disabled and generation output is bounded. CPU thread count is four; no unsupported GPU backend is forced.
- VAD speech segments are allowed to grow to 25 seconds and silence merge is 0.45 seconds before Whisper decode. Whisper uses greedy decoding. This reduces short repeated decoder calls but requires device benchmarking.
- Exact requested duration is enforced by fixed candidate source windows; LLM output cannot shorten the clip. Editor trim handles remain within the candidate window.
- Hook options are a separate pass and are validated against transcript words and a maximum line length.
- Motion keyframes currently use punctuation plus coarse one-second audio energy as weak cues. This is not actual emotion recognition or scene-change detection.
