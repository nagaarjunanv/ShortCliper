import json
import os
import re
import urllib.request
import yt_dlp


def _caption_tracks(info):
    subs = info.get("subtitles") or {}
    auto_subs = info.get("automatic_captions") or {}
    # Prefer Tamil/English manual captions, then auto captions.
    for lang in ("ta", "en", "en-US", "ta-IN"):
        if subs.get(lang):
            yield subs[lang]
        if auto_subs.get(lang):
            yield auto_subs[lang]


def _fetch_caption_data(info: dict, max_events: int = 500):
    json3_url = None
    for track_list in _caption_tracks(info):
        for item in track_list:
            if item.get("ext") == "json3" and item.get("url"):
                json3_url = item["url"]
                break
        if json3_url:
            break

    if not json3_url:
        return {"text": "", "events": [], "available": False}

    try:
        req = urllib.request.Request(json3_url, headers={"User-Agent": "DigiClipsPro/20"})
        with urllib.request.urlopen(req, timeout=12) as resp:
            data = json.loads(resp.read().decode("utf-8", errors="ignore"))
        events = []
        for ev in data.get("events", [])[:max_events]:
            start_ms = max(0, int(ev.get("tStartMs", 0)))
            duration_ms = max(0, int(ev.get("dDurationMs", 0)))
            segs = ev.get("segs") or []
            txt = "".join(s.get("utf8", "") for s in segs).replace("\n", " ").strip()
            txt = re.sub(r"\s+", " ", txt)
            if txt:
                events.append({"start_ms": start_ms, "end_ms": start_ms + duration_ms, "text": txt})
        lines = ["[%ss] %s" % (e["start_ms"] // 1000, e["text"]) for e in events]
        return {"text": "\n".join(lines), "events": events, "available": bool(events)}
    except Exception:
        return {"text": "", "events": [], "available": False}


def _normalize_heatmap(info: dict, duration_sec: int, limit: int = 30):
    raw = info.get("heatmap") or []
    peaks = []
    for item in raw:
        try:
            start = float(item.get("start_time"))
            end = float(item.get("end_time"))
            value = float(item.get("value"))
            if end <= start or start < 0 or start >= duration_sec:
                continue
            peaks.append({
                "start_sec": round(start, 3),
                "end_sec": round(min(end, duration_sec), 3),
                "value": max(0.0, min(1.0, value)),
            })
        except (TypeError, ValueError):
            continue
    return sorted(peaks, key=lambda x: x["value"], reverse=True)[:limit]


def _normalize_chapters(info: dict, duration_sec: int):
    chapters = []
    for item in info.get("chapters") or []:
        try:
            start = max(0.0, float(item.get("start_time", 0)))
            end = min(float(duration_sec), float(item.get("end_time", duration_sec)))
            if end > start:
                chapters.append({
                    "start_sec": round(start, 3),
                    "end_sec": round(end, 3),
                    "title": str(item.get("title") or "").strip()[:160],
                })
        except (TypeError, ValueError):
            continue
    return sorted(chapters, key=lambda x: x["start_sec"])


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

    duration = max(1, int(info.get("duration") or 60))
    captions = _fetch_caption_data(info)
    heatmap_peaks = _normalize_heatmap(info, duration)
    chapters = _normalize_chapters(info, duration)

    # Compatibility field: initial rough windows, not final clip decisions.
    rough_candidates = []
    for peak in heatmap_peaks:
        midpoint = (peak["start_sec"] + peak["end_sec"]) / 2.0
        start = max(0, int(midpoint - target_clip_sec * 0.5))
        end = min(duration, start + target_clip_sec)
        if end > start and all(abs(c["start_ms"] - start * 1000) >= target_clip_sec * 500 for c in rough_candidates):
            rough_candidates.append({
                "start_ms": start * 1000,
                "end_ms": end * 1000,
                "heat": peak["value"],
            })
        if len(rough_candidates) >= max(5, min(10, num_clips * 5)):
            break

    return json.dumps({
        "title": info.get("title", "YouTube Video"),
        "duration_sec": duration,
        "local_path": out_path if os.path.exists(out_path) else "",
        "transcript_script": captions["text"],
        "caption_events": captions["events"],
        "captions_available": captions["available"],
        "heatmap_available": bool(heatmap_peaks),
        "heatmap_peaks": heatmap_peaks,
        "chapters": chapters,
        "candidates": rough_candidates,
    })
