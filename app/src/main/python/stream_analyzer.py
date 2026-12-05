import json
import yt_dlp

def analyze_youtube_url(url: str, target_clip_sec: int = 30, num_clips: int = 2) -> str:
    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "force_ipv4": True,
        "socket_timeout": 20,
        "format": "b/bv*+ba/best",
        "extractor_args": {"youtube": {"player_client": ["android", "web"]}},
    }
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=False)

    duration = info.get("duration") or 60
    stream_url = info.get("url") or ""
    if not stream_url:
        # Pick best progressive mp4/http format so ExoPlayer & Media3 can stream directly
        formats = info.get("formats") or []
        progressive = [
            fmt for fmt in formats
            if fmt.get("url") and fmt.get("vcodec") != "none" and fmt.get("acodec") != "none"
        ]
        if progressive:
            progressive.sort(key=lambda x: x.get("height") or 0, reverse=True)
            stream_url = progressive[0]["url"]
        elif formats:
            stream_url = formats[-1].get("url", "")

    heatmap = info.get("heatmap") or []
    candidates = []

    if heatmap:
        sorted_peaks = sorted(heatmap, key=lambda x: x.get("value", 0), reverse=True)
        for peak in sorted_peaks[:num_clips]:
            mid = (peak["start_time"] + peak["end_time"]) / 2.0
            start = max(0, int(mid - target_clip_sec * 0.4))
            end = min(int(duration), start + target_clip_sec)
            candidates.append({
                "start_ms": start * 1000,
                "end_ms": end * 1000,
                "heatmap_score": round(peak.get("value", 0), 3),
            })
    else:
        step = max(target_clip_sec, int(duration // max(1, num_clips + 1)))
        for i in range(num_clips):
            t = min(max(0, int(duration) - target_clip_sec), i * step)
            candidates.append({
                "start_ms": t * 1000,
                "end_ms": min(int(duration), t + target_clip_sec) * 1000,
                "heatmap_score": 0.75,
            })

    return json.dumps({
        "title": info.get("title", "Video"),
        "duration_sec": duration,
        "stream_url": stream_url,
        "candidates": candidates[:num_clips],
    })
