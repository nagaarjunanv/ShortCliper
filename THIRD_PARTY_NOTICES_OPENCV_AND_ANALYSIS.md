# Third-party notices — DigiClips Pro 21.6.0

## OpenCV for Android
- Artifact: org.opencv:opencv:4.10.0 (Maven Central AAR)
- Project: https://opencv.org/
- License: Apache License 2.0
- Usage: low-resolution Farneback optical-flow visual activity analysis.
- The app retains a lightweight bitmap-difference fallback if OpenCV cannot initialize.
- Optical flow measures frame-to-frame motion. It does not classify semantic actions, emotions, laughter or events.

## TransNetV2
- Model: TransNetV2 ONNX
- Model URL: https://github.com/compilons/videosteno-models/releases/download/transnetv2-v1/transnetv2.onnx
- SHA-256: 43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436
- See THIRD_PARTY_NOTICES_SCENE_DETECTION.md for provenance and license notes.

Event-specific highlight scores are emitted only by a corresponding classifier. Generic RMS peaks are never presented as laughter detection.
