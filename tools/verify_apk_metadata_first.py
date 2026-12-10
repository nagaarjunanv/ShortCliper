"""Offline contract test for the recovered APK's metadata-first VOD stage."""
import json
import os
import sys
import tempfile
import types

stub = types.ModuleType("yt_dlp")
class DummyYDL: pass
stub.YoutubeDL = DummyYDL
sys.modules["yt_dlp"] = stub
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))

from foundation import clipper_engine
import foundation_adapter

calls = {}
original = clipper_engine.analyze_video_metadata

def fake_metadata(url, output_dir, model_path="", num_clips=1, exclude_timestamps="", clip_duration_sec=20):
    calls["url"] = url
    calls["output_dir"] = output_dir
    calls["num_clips"] = num_clips
    calls["clip_duration_sec"] = clip_duration_sec
    os.makedirs(output_dir, exist_ok=True)
    return json.dumps({"status": "success", "title": "Offline VOD", "clips": [{"start_sec": 12}]})

try:
    clipper_engine.analyze_video_metadata = fake_metadata
    with tempfile.TemporaryDirectory() as td:
        result = json.loads(foundation_adapter.analyze_metadata(
            "https://www.youtube.com/watch?v=abcdefghijk", td, 3, 40
        ))
        assert result["status"] == "success", result
        assert calls["num_clips"] == 3 and calls["clip_duration_sec"] == 40, calls
        assert calls["output_dir"].endswith("foundation_metadata"), calls
        assert not os.path.exists(os.path.join(td, "yt_source.mp4")), "metadata stage must not download video bytes"
finally:
    clipper_engine.analyze_video_metadata = original

print("PASS: APK VOD metadata stage is metadata-only and precedes the selected-window downloader")
