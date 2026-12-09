"""Safe entry points for the recovered DigiClips 1.0.15 Python foundation.

These functions remain separate from v21's full-source local-analysis flow. The
metadata analyzer clears its output folder, so all entry points isolate their files.
"""
import os
from foundation import clipper_engine, live_stream_engine


def analyze_metadata(url, output_dir, num_clips=2, clip_duration_sec=30, exclude_timestamps=""):
    safe_dir = os.path.join(output_dir, "foundation_metadata")
    os.makedirs(safe_dir, exist_ok=True)
    return clipper_engine.analyze_video_metadata(
        url, safe_dir, "", num_clips, exclude_timestamps, clip_duration_sec
    )


def download_selected_windows(url, output_dir, moments_json, clip_duration_sec=30,
                              target_height=1080, audio_lang="original"):
    safe_dir = os.path.join(output_dir, "foundation_selected_windows")
    os.makedirs(safe_dir, exist_ok=True)
    return clipper_engine.download_clips_for_moments(
        url, safe_dir, moments_json, clip_duration_sec, target_height, audio_lang
    )


def check_live_stream(url):
    return live_stream_engine.check_live_stream(url)


def fetch_live_preview(url, output_dir):
    safe_dir = os.path.join(output_dir, "foundation_live_preview")
    os.makedirs(safe_dir, exist_ok=True)
    return live_stream_engine.fetch_live_preview(url, safe_dir)
