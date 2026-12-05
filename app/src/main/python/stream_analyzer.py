import json
import yt_dlp

def analyze_youtube_url(url: str, target_clip_sec: int = 30) -> str:
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "force_ipv4": True,
        "socket_timeout": 15,
        "format": "bestvideo[height<=1080][ext=mp4]+bestaudio[ext=m4a]/best[height<=1080][ext=mp4]/best",
    }
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=False)

    duration = info.get("duration") or 0
    heatmap = info.get("heatmap") or []
    candidates = []

    if heatmap:
        sorted_peaks = sorted(heatmap, key=lambda x: x.get("value", 0), reverse=True)
        for peak in sorted_peaks[:5]:
            mid = (peak["start_time"] + peak["end_time"]) / 2.0
            start = max(0, int(mid - target_clip_sec * 0.4))
            end = min(int(duration), start + target_clip_sec)
            candidates.append({
                "start_ms": start * 1000,
                "end_ms": end * 1000,
                "heatmap_score": round(peak.get("value", 0), 3),
            })
    else:
        step = max(target_clip_sec, int(duration // 4)) if duration > 0 else target_clip_sec
        for t in range(0, max(1, int(duration) - target_clip_sec), step):
            candidates.append({
                "start_ms": t * 1000,
                "end_ms": (t + target_clip_sec) * 1000,
                "heatmap_score": 0.5,
            })

    return json.dumps({
        "title": info.get("title", "Video"),
        "duration_sec": duration,
        "stream_url": info.get("url"),
        "candidates": candidates[:5],
    })
