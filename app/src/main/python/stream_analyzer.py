import json
import os
import yt_dlp

def download_youtube_video(url: str, output_dir: str, target_clip_sec: int = 30, num_clips: int = 2) -> str:
    os.makedirs(output_dir, exist_ok=True)
    out_path = os.path.join(output_dir, "yt_source.mp4")
    if os.path.exists(out_path):
        os.remove(out_path)

    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "force_ipv4": True,
        "socket_timeout": 25,
        "outtmpl": out_path,
        # Progressive MP4 <=720p requires no ffmpeg merge inside Python
        "format": "best[ext=mp4][height<=720]/best[ext=mp4]/b",
        "extractor_args": {"youtube": {"player_client": ["android", "ios", "web"]}},
    }
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=True)

    duration = info.get("duration") or 60
    heatmap = info.get("heatmap") or []
    candidates = []
    if heatmap:
        sorted_peaks = sorted(heatmap, key=lambda x: x.get("value", 0), reverse=True)
        for peak in sorted_peaks[:num_clips]:
            mid = (peak["start_time"] + peak["end_time"]) / 2.0
            start = max(0, int(mid - target_clip_sec * 0.4))
            end = min(int(duration), start + target_clip_sec)
            candidates.append({"start_ms": start * 1000, "end_ms": end * 1000})

    return json.dumps({
        "title": info.get("title", "YouTube Video"),
        "duration_sec": duration,
        "local_path": out_path if os.path.exists(out_path) else "",
        "candidates": candidates,
    })
