import json
import os
import re
import urllib.request
import yt_dlp

def _fetch_caption_lines(info: dict, max_lines: int = 30) -> str:
    subs = info.get("subtitles") or {}
    auto_subs = info.get("automatic_captions") or {}
    # Prefer English or Tamil captions if available
    track_list = (
        subs.get("en") or auto_subs.get("en") or
        subs.get("en-US") or auto_subs.get("en-US") or
        subs.get("ta") or auto_subs.get("ta") or []
    )
    json3_url = None
    for item in track_list:
        if item.get("ext") == "json3" and item.get("url"):
            json3_url = item["url"]
            break
    if not json3_url:
        return ""
    try:
        req = urllib.request.Request(json3_url, headers={"User-Agent": "DigiClipsPro/18"})
        with urllib.request.urlopen(req, timeout=10) as resp:
            data = json.loads(resp.read().decode("utf-8", errors="ignore"))
        buckets = {}
        for ev in data.get("events", []):
            t_ms = ev.get("tStartMs", 0)
            segs = ev.get("segs") or []
            txt = "".join(s.get("utf8", "") for s in segs).replace("\n", " ").strip()
            txt = re.sub(r"\s+", " ", txt)
            if not txt:
                continue
            sec_bucket = (t_ms // 15000) * 15
            buckets.setdefault(sec_bucket, []).append(txt)
        lines = []
        for sec in sorted(buckets.keys())[:max_lines]:
            joined = " ".join(buckets[sec])[:140]
            lines.append(f"[{sec}s-{sec+15}s] {joined}")
        return "\n".join(lines)
    except Exception:
        return ""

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
        "format": "best[ext=mp4][height<=720]/best[ext=mp4]/b",
        "extractor_args": {"youtube": {"player_client": ["android", "ios", "web"]}},
    }
    with yt_dlp.YoutubeDL(ydl_opts) as ydl:
        info = ydl.extract_info(url, download=True)

    duration = info.get("duration") or 60
    transcript_script = _fetch_caption_lines(info)
    heatmap = info.get("heatmap") or []
    candidates = []
    if heatmap:
        sorted_peaks = sorted(heatmap, key=lambda x: x.get("value", 0), reverse=True)
        for peak in sorted_peaks:
            mid = (peak["start_time"] + peak["end_time"]) / 2.0
            start = max(0, int(mid - target_clip_sec * 0.35))
            end = min(int(duration), start + target_clip_sec)
            if all(abs(c["start_ms"] - start * 1000) >= target_clip_sec * 600 for c in candidates):
                candidates.append({"start_ms": start * 1000, "end_ms": end * 1000, "heat": round(peak.get("value", 0.7), 2)})
            if len(candidates) >= num_clips:
                break

    return json.dumps({
        "title": info.get("title", "YouTube Video"),
        "duration_sec": duration,
        "local_path": out_path if os.path.exists(out_path) else "",
        "transcript_script": transcript_script,
        "candidates": candidates,
    })
