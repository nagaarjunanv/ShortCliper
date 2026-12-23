# Scene detection third-party notices

## TransNetV2 ONNX model
- Upstream project: https://github.com/soCzech/TransNetV2
- ONNX model card/conversion metadata: https://github.com/compilons/videosteno-models
- Upstream model weights license: MIT (Tomáš Souček, 2020)
- SHA-256: 43d4e5c404c8ae06f8cb5a196c13bebf739381d432ddb6bd2d9d3a488e77b436
- Expected size: 31,254,511 bytes
- Input: float32 [1,100,27,48,3] RGB, channel values in the 0–255 range; output: single_frame_predictions probabilities in [0,1] (no extra sigmoid).
- Model is downloaded on demand and verified in app-private storage; it is not bundled in the APK.

## PySceneDetect
The PySceneDetect mode is an independently written native implementation of the published HSV adjacent-frame ContentDetector algorithm, not the Python package. PySceneDetect is BSD-3-Clause licensed.
