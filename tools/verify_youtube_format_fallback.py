"""Offline regression tests for YouTube format-selection fallback."""
import os
import sys
import tempfile
import types

stub = types.ModuleType("yt_dlp")
stub.YoutubeDL = object
sys.modules["yt_dlp"] = stub
sys.path.insert(0, os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "python"))
import stream_analyzer


class FakeYDL:
    selectors = []
    fail_first = True

    def __init__(self, options):
        self.options = options
        type(self).selectors.append(options.get("format"))

    def __enter__(self):
        return self

    def __exit__(self, *args):
        return False

    def extract_info(self, url, download=False):
        return {"id": "abcdefghijk", "duration": 90, "title": "fallback fixture"}

    def process_ie_result(self, info, download=True):
        if type(self).fail_first:
            type(self).fail_first = False
            raise RuntimeError("Requested format is not available")
        with open(self.options["outtmpl"], "wb") as fh:
            fh.write(b"x" * 150_000)
        return dict(info, format_id="muxed-best", ext="mp4")


stub.YoutubeDL = FakeYDL
with tempfile.TemporaryDirectory() as td:
    target = os.path.join(td, "yt_source.mp4")
    result = stream_analyzer._download_with_format_fallback(
        "https://youtu.be/abcdefghijk", target,
        {"id": "abcdefghijk", "duration": 90},
        {"quiet": True, "outtmpl": target},
    )
    assert os.path.getsize(target) == 150_000
    assert result["format_id"] == "muxed-best"
    assert FakeYDL.selectors[:2] == ["best[height<=720]/best", "best[ext=mp4]/best"]

class AlwaysFailYDL(FakeYDL):
    def process_ie_result(self, info, download=True):
        raise RuntimeError("Requested format is not available")

stub.YoutubeDL = AlwaysFailYDL
try:
    with tempfile.TemporaryDirectory() as td:
        target = os.path.join(td, "yt_source.mp4")
        try:
            stream_analyzer._download_with_format_fallback(
                "https://youtu.be/abcdefghijk", target, {"id": "abcdefghijk"},
                {"quiet": True, "outtmpl": target},
            )
            raise AssertionError("Expected a clear final failure")
        except RuntimeError as exc:
            assert "did not expose a compatible downloadable format" in str(exc)
        assert not os.path.exists(target), "partial output must be removed"
finally:
    print("PASS: unavailable requested format retries broader selectors")
    print("PASS: failed partial downloads are cleaned up")
    print("PASS: exhausted retries return a user-readable error")
