"""Offline synthetic smoke test for the recovered-engine -> Pro import bridge."""
import json
import os
import sys
import tempfile
import types

# Chaquopy installs yt-dlp; this test supplies a deterministic fake for offline CI.
yt_dlp = types.ModuleType("yt_dlp")
class FakeYoutubeDL:
    calls = 0
    download_calls = 0
    def __init__(self, options):
        self.options = options
    def __enter__(self):
        return self
    def __exit__(self, *args):
        return False
    def extract_info(self, url, download=False):
        type(self).calls += 1
        if download:
            type(self).download_calls += 1
            with open(self.options["outtmpl"], "wb") as output:
                output.write(b"x" * 150_000)
        return self._fixture()
    def process_ie_result(self, info, download=True):
        type(self).download_calls += 1
        with open(self.options["outtmpl"], "wb") as output:
            output.write(b"x" * 150_000)
        return info
    def _fixture(self):
        return {
            "title": "Synthetic DigiClips integration fixture",
            "duration": 180,
            "heatmap": [{"start_time": 40, "end_time": 55, "value": 0.95}],
            "chapters": [{"start_time": 0, "end_time": 60, "title": "Setup"}],
            "is_live": False,
        }
yt_dlp.YoutubeDL = FakeYoutubeDL
sys.modules["yt_dlp"] = yt_dlp

sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))
import stream_analyzer
stream_analyzer._fetch_caption_data = lambda _info: {
    "text": "[00:40] Semma comedy! Wait for it!",
    "events": [
        {"start_ms": 40_000, "end_ms": 42_000, "text": "Semma comedy!"},
        {"start_ms": 43_000, "end_ms": 45_000, "text": "Wait for it!"},
        {"start_ms": 46_000, "end_ms": 48_000, "text": "What a twist!"},
    ],
    "available": True,
}

with tempfile.TemporaryDirectory() as output_dir:
    result = json.loads(stream_analyzer.download_youtube_video(
        "https://youtu.be/abcdefghijk", output_dir, 30, 2
    ))
    assert result["foundation_status"] == "success", result
    assert result["foundation_engine"] == "recovered_clip_scoring"
    assert result["foundation_caption_cue_count"] == 3
    assert len(result["foundation_clips"]) >= 1
    assert os.path.isfile(result["local_path"])
    assert result["is_live"] is False
    assert result["source_reused"] is False
    assert FakeYoutubeDL.calls == 1, "first import should use one metadata extraction"
    assert FakeYoutubeDL.download_calls == 1, "download should reuse the extracted metadata object"
    first_mtime = os.path.getmtime(result["local_path"])
    second = json.loads(stream_analyzer.download_youtube_video(
        "https://youtu.be/abcdefghijk", output_dir, 30, 2
    ))
    assert second["source_reused"] is True
    assert FakeYoutubeDL.download_calls == 1, "repeat import must not download the source again"
    assert os.path.getmtime(second["local_path"]) == first_mtime
    assert second["foundation_status"] == "success" and len(second["foundation_clips"]) >= 1
    print("PASS: Pro YouTube import reuses metadata/captions and returns recovered moment scores")
    print("PASS: recovered bridge uses the same yt-dlp extraction; no second metadata probe for scoring")
    print("PASS: repeat import validates source metadata and reuses the cached video instead of downloading again")
