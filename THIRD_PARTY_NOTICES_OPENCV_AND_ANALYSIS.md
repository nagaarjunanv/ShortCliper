# Third-party notices — DigiClips Pro 21.6.0

## OpenCV for Android
- Artifact: org.opencv:opencv:4.10.0 (Maven Central AAR)
- Project: https://opencv.org/
- License: Apache License 2.0
- Usage: low-resolution Farneback optical-flow visual activity analysis.
- Motion samples are taken alongside the scene detector at approximately 0.5-second intervals (PySceneDetect path) or 0.48-second intervals (TransNetV2 path).
- Optical flow measures frame-to-frame movement. It does not classify semantic actions, emotions, laughter or events.
- If OpenCV native initialization fails, scene-boundary and face signals remain available; the app continues without optical-flow signals.

## YAMNet ONNX audio-event model
- Model: Google YAMNet, converted to ONNX by Rostrum Studios.
- Pinned URL: https://huggingface.co/rostrumstudios/yamnet/resolve/8a60ee8/yamnet.onnx
- Size: 16,093,603 bytes
- SHA-256: 1510041dce24a2e9e84ec546807ac408ae496da6d1ed41bc3ccba649623f8e19
- Model/code/weights license: Apache License 2.0.
- Usage: optional on-device audio-event classification for laughter, applause, cheering and vocal reactions. The model is downloaded on first use, integrity-checked, stored in app-private storage and reused offline.
- AudioSet class names and indices originate from Google's AudioSet ontology, licensed CC BY-SA 4.0. Attribution: Google AudioSet / TensorFlow Models, YAMNet class map. The class map itself is not redistributed by this app.
- YAMNet scores are not calibrated probabilities. The current event thresholds are conservative starting values and require tuning against labelled DigiClips videos before claiming measured accuracy.

## TransNetV2
- Model: TransNetV2 ONNX
- Model URL: https://github.com/compilons/videosteno-models/releases/download/transnetv2-v1/transnetv2.onnx
- SHA-256: 43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436
- See THIRD_PARTY_NOTICES_SCENE_DETECTION.md for provenance and license notes.

## Accuracy scope
- Generic RMS peaks are never presented as laughter detection.
- Face presence and smile changes are weak visual context cues, not proof of emotion.
- OpenCV optical flow is not semantic action recognition. A separate temporal action model is still required for reliable labels such as jumping, falling, dancing or scoring.
