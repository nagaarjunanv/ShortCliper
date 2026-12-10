# Selective VOD, LLM and Live Test Report — 21.4.0

## Implemented
- Active Pro service calls the recovered selected-window downloader for final YouTube VOD candidates.
- Recovered VOD downloader attempts HLS segment selection and DASH sidx byte-range selection for each candidate.
- Per-window video/audio fragments are muxed into a local MP4 with Android MediaExtractor/MediaMuxer and sent to Media3 as a clip-local source.
- Original timeline transcript cues are converted to clip-relative captions for the selected-window source.
- Recovered `llm_analyzer.py` transcript NLP fallback is active as a cheap secondary signal; Qwen LiteRT remains the only neural LLM.

## Passed offline checks
- Python compileall.
- Local ASR cue -> recovered content scorer + NLP fallback smoke test.
- YouTube metadata/caption integration and source cache reuse test.
- Selected VOD downloader adapter contract test using deterministic mocked selected-window files.
- Live chat spike -> HLS capture orchestration test using deterministic mocked preflight/chat/capture functions.
- Static source contracts: 19/19.

## Not verified
- Actual HLS/DASH byte-range downloads from YouTube.
- Android MediaExtractor/MediaMuxer handling of real downloaded fragments.
- Android Gradle compilation and unit tests.
- APK assembly/install/export on a device.
- Real live broadcast chat polling and HLS capture.

## Known architecture limitation
The current Pro VOD analysis still uses the full source for its audio/ASR/visual analysis. The selective windows are downloaded after ranking for final export. This is not yet the APK's metadata-first, selective-only download path and should not be represented as reducing total full-source download time. True end-to-end download reduction requires a subtitle-first VOD branch and candidate-local visual/audio analysis.
