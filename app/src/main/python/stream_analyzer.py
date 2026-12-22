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


def _download_with_format_fallback(url, out_path, info, base_opts):
    """Download a single-file A/V stream using progressively broader selectors.

    Avoids hard-coding MP4-only format filters: some videos expose only WebM or
    another muxed format, and format IDs can change between metadata probes.
    A fresh metadata extraction is performed for each retry after a stale-info
    or unavailable-format failure.
    """
    selectors = (
        "best[height<=720]/best",
        "best[ext=mp4]/best",
        "best",
    )
    last_error = None
    current_info = info
    for attempt, selector in enumerate(selectors):
        opts = dict(base_opts)
        opts["format"] = selector
        opts["overwrites"] = True
        opts["continuedl"] = False
        try:
            # First try the already-probed info object to avoid another request.
            # On retry, refresh metadata because the previous format list may be stale.
            with yt_dlp.YoutubeDL(opts) as ydl:
                if attempt > 0 or current_info is None:
                    current_info = ydl.extract_info(url, download=False)
                if hasattr(ydl, "process_ie_result") and current_info is not None:
                    result = ydl.process_ie_result(current_info, download=True)
                else:
                    result = ydl.extract_info(url, download=True)
            if os.path.isfile(out_path) and os.path.getsize(out_path) > 100000:
                return result or current_info
            raise RuntimeError("YouTube returned an empty or incomplete video file")
        except Exception as exc:
            last_error = exc
            # Remove incomplete output and yt-dlp partial files before retrying.
            for candidate in (out_path, out_path + ".part", out_path + ".ytdl"):
                try:
                    if os.path.isfile(candidate):
                        os.remove(candidate)
                except OSError:
                    pass
            current_info = None
    message = str(last_error or "Unknown download error")
    lower = message.lower()
    if "requested format is not available" in lower or "no video formats found" in lower:
        reason = "YouTube did not expose a compatible downloadable format for this video."
    elif any(token in lower for token in ("sign in", "age-restricted", "private video", "members-only")):
        reason = "This video requires access or sign-in that DigiClips cannot provide automatically."
    elif any(token in lower for token in ("timed out", "network", "connection", "http error")):
        reason = "The YouTube connection failed. Check your network and retry."
    else:
        reason = "YouTube download failed after trying compatible format fallbacks."
    raise RuntimeError("%s Details: %s" % (reason, message[:240]))


def download_youtube_video(url: str, output_dir: str, target_clip_sec: int = 30, num_clips: int = 2) -> str:
    os.makedirs(output_dir, exist_ok=True)
    out_path = os.path.join(output_dir, "yt_source.mp4")
    manifest_path = out_path + ".meta.json"

    ydl_opts = {
        "quiet": True,
        "no_warnings": True,
        "force_ipv4": True,
        "socket_timeout": 25,
        "retries": 3,
        "fragment_retries": 3,
        "extractor_retries": 2,
        "outtmpl": out_path,
        # Do not force ext=mp4 or a fixed height: many YouTube uploads do not
        # provide that exact muxed format. The fallback helper broadens safely.
        "format": "best[height<=720]/best",
        "extractor_args": {"youtube": {"player_client": ["android", "ios", "web"]}},
    }
    info = None
    source_reused = False
    # The Android source router already probes metadata to distinguish live/VOD.
    # Reuse that exact yt-dlp info object instead of making another network probe.
    try:
        from foundation.live_stream_engine import consume_checked_info
        info = consume_checked_info(url)
    except Exception:
        info = None
    # Reuse an existing source only after a fresh metadata probe confirms the
    # same video ID, duration and upload date.
    if info is None and os.path.isfile(out_path) and os.path.getsize(out_path) > 100000 and os.path.isfile(manifest_path):
        try:
            with yt_dlp.YoutubeDL(ydl_opts) as ydl:
                probe = ydl.extract_info(url, download=False)
            with open(manifest_path, "r", encoding="utf-8") as fh:
                cached_meta = json.load(fh)
            same_video = (
                str(probe.get("id") or "") == str(cached_meta.get("id") or "")
                and abs(float(probe.get("duration") or 0) - float(cached_meta.get("duration") or 0)) <= 1.0
                and str(probe.get("upload_date") or "") == str(cached_meta.get("upload_date") or "")
            )
            if same_video:
                info = probe
                source_reused = True
        except Exception:
            info = None

    if info is None and not source_reused:
        # Metadata probe itself is retried with a broad format-independent query.
        probe_opts = dict(ydl_opts)
        probe_opts.pop("format", None)
        with yt_dlp.YoutubeDL(probe_opts) as ydl:
            info = ydl.extract_info(url, download=False)
    elif os.path.isfile(out_path) and os.path.getsize(out_path) > 100000 and os.path.isfile(manifest_path):
        try:
            with open(manifest_path, "r", encoding="utf-8") as fh:
                cached_meta = json.load(fh)
            source_reused = (
                str(info.get("id") or "") == str(cached_meta.get("id") or "")
                and abs(float(info.get("duration") or 0) - float(cached_meta.get("duration") or 0)) <= 1.0
                and str(info.get("upload_date") or "") == str(cached_meta.get("upload_date") or "")
            )
        except Exception:
            source_reused = False
    if not source_reused:
        info = _download_with_format_fallback(url, out_path, info, ydl_opts)
        try:
            with open(manifest_path, "w", encoding="utf-8") as fh:
                json.dump({
                    "id": str(info.get("id") or ""),
                    "duration": float(info.get("duration") or 0),
                    "upload_date": str(info.get("upload_date") or ""),
                    "title": str(info.get("title") or ""),
                    "format_id": str(info.get("format_id") or ""),
                    "ext": str(info.get("ext") or ""),
                }, fh)
        except Exception:
            pass

    # Keep the same yt-dlp metadata/formats object for the recovered selective-window
    # downloader later in the Android pipeline; this avoids a second metadata probe.
    try:
        from foundation_adapter import cache_extracted_info
        cache_extracted_info(url, info)
    except Exception:
        pass

    duration = max(1, int(info.get("duration") or 60))
    captions = _fetch_caption_data(info)
    heatmap_peaks = _normalize_heatmap(info, duration)
    chapters = _normalize_chapters(info, duration)

    # Reuse the same yt-dlp info + timed captions with the recovered DigiClips
    # scoring engine. No second metadata probe and no second ASR pass.
    foundation_analysis = {"status": "skipped", "clips": []}
    try:
        from foundation_adapter import analyze_extracted_info
        foundation_analysis = analyze_extracted_info(
            info, captions.get("events", []), num_clips, target_clip_sec
        )
    except Exception as foundation_error:
        foundation_analysis = {
            "status": "error", "clips": [],
            "message": str(foundation_error)[:240]
        }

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
        "source_reused": source_reused,
        "transcript_script": captions["text"],
        "caption_events": captions["events"],
        "captions_available": captions["available"],
        "heatmap_available": bool(heatmap_peaks),
        "heatmap_peaks": heatmap_peaks,
        "chapters": chapters,
        "candidates": rough_candidates,
        "foundation_engine": foundation_analysis.get("engine", "recovered_clip_scoring"),
        "foundation_status": foundation_analysis.get("status", "skipped"),
        "foundation_caption_cue_count": foundation_analysis.get("caption_cue_count", 0),
        "foundation_clips": foundation_analysis.get("clips", []),
        "foundation_error": foundation_analysis.get("message", ""),
        "foundation_engine_used": foundation_analysis.get("engine", ""),
        "foundation_candidate_count": len(foundation_analysis.get("clips", []) or []),
        "is_live": bool(info.get("is_live") or info.get("live_status") == "is_live"),
    })
