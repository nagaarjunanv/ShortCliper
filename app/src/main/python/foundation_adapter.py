"""Safe bridge from DigiClips Pro to the recovered DigiClips 1.0.15 engines.

The active VOD path fuses metadata-derived moment scores into Pro's local pipeline.
The optional fragment downloader and live-stream helpers remain isolated because
the current Media3 editor expects original-source timestamps and a VOD source URI.
"""
import os
from foundation import clipper_engine



def cache_extracted_info(url, info):
    """Share Pro's already-extracted yt-dlp info with the recovered selective downloader."""
    import time
    try:
        clean_url = clipper_engine._normalize_url(url)
        if not clean_url or not isinstance(info, dict):
            return False
        clipper_engine._MEM_INFO_CACHE[clean_url] = {
            "ts": time.time(),
            "info": info,
            "title": str(info.get("title") or "Video"),
            "channel": str(info.get("channel") or info.get("uploader") or "Creator"),
            "duration": float(info.get("duration") or 0.0),
            "detected_language": str(info.get("language") or ""),
            "cues": [],
        }
        return True
    except Exception:
        return False


def analyze_and_download_snippet(url, output_dir, num_clips=2, clip_duration_sec=30, target_height=1080):
    """Run the recovered APK's complete metadata -> transcript -> scoring -> selected-window workflow."""
    return clipper_engine.analyze_and_download_snippet(
        url, output_dir, "", num_clips, "", clip_duration_sec, target_height
    )

def analyze_metadata(url, output_dir, num_clips=2, clip_duration_sec=30, exclude_timestamps=""):
    safe_dir = os.path.join(output_dir, "foundation_metadata")
    os.makedirs(safe_dir, exist_ok=True)
    return clipper_engine.analyze_video_metadata(
        url, safe_dir, "", num_clips, exclude_timestamps, clip_duration_sec
    )


def download_selected_windows(url, output_dir, moments_json, clip_duration_sec=30,
                              target_height=1080, audio_lang="original"):
    import hashlib
    # Isolate each candidate batch so stale fragments from an earlier job cannot
    # be mistaken for current clip windows and parallel jobs cannot overwrite files.
    batch_key = hashlib.sha1((str(url) + "|" + str(moments_json)).encode("utf-8")).hexdigest()[:12]
    safe_dir = os.path.join(output_dir, "foundation_selected_windows", batch_key)
    os.makedirs(safe_dir, exist_ok=True)
    return clipper_engine.download_clips_for_moments(
        url, safe_dir, moments_json, clip_duration_sec, target_height, audio_lang
    )


def check_live_stream(url):
    from foundation import live_stream_engine
    return live_stream_engine.check_live_stream(url)


def fetch_live_preview(url, output_dir):
    from foundation import live_stream_engine
    safe_dir = os.path.join(output_dir, "foundation_live_preview")
    os.makedirs(safe_dir, exist_ok=True)
    return live_stream_engine.fetch_live_preview(url, safe_dir)


def analyze_extracted_info(info, caption_events, num_clips=2, clip_duration_sec=30):
    """Run the recovered moment scorer against metadata already extracted by Pro.

    This avoids a second yt-dlp metadata request and reuses Pro's timed captions.
    It deliberately does not download media or invoke the legacy llama.cpp runtime.
    """
    try:
        duration = float((info or {}).get("duration") or 0.0)
        title = str((info or {}).get("title") or "Video")
        cues = []
        for event in (caption_events or []):
            try:
                start_ms = max(0, int(event.get("start_ms", 0)))
                end_ms = max(start_ms + 1, int(event.get("end_ms", start_ms + 1)))
                text = str(event.get("text") or "").strip()
                if text:
                    cues.append({"start": start_ms / 1000.0, "end": end_ms / 1000.0, "text": text})
            except Exception:
                continue
        heatmap = list((info or {}).get("heatmap") or [])
        chapters = list((info or {}).get("chapters") or [])
        comments = list((info or {}).get("comments") or [])
        moments = []
        if cues and duration > 0:
            moments = clipper_engine._content_moments(
                cues, duration, max(8.0, float(clip_duration_sec)),
                heatmap, comments, chapters, title, max(1, min(int(num_clips), 5)), []
            )
        return {
            "status": "success",
            "engine": "recovered_clip_scoring",
            "title": title,
            "duration_sec": duration,
            "caption_cue_count": len(cues),
            "clips": moments,
        }
    except Exception as exc:
        return {"status": "error", "engine": "recovered_clip_scoring", "message": str(exc), "clips": []}


def start_live_monitoring(url):
    from foundation import live_stream_engine
    return live_stream_engine.start_monitoring(url)


def poll_live_chat():
    from foundation import live_stream_engine
    return live_stream_engine.poll_chat()


def stop_live_monitoring():
    from foundation import live_stream_engine
    return live_stream_engine.stop_monitoring()


def capture_live_clip(url, output_dir, duration_sec=20):
    from foundation import live_stream_engine
    safe_dir = os.path.join(output_dir, "foundation_live_capture")
    os.makedirs(safe_dir, exist_ok=True)
    return live_stream_engine.download_live_clip(url, safe_dir, duration_sec)


def analyze_transcript_cues(cues_json, duration_sec, num_clips=2, clip_duration_sec=30, heatmap_json="[]"):
    """Run the recovered APK's content-moment scorer on Pro's own ASR transcript.

    Word-level cues are grouped into phrase-level timed cues before scoring. This
    makes the recovered scoring engine useful for local files even without YouTube
    subtitles, and avoids a second transcription pass.
    """
    import json
    try:
        raw = json.loads(cues_json) if isinstance(cues_json, str) else (cues_json or [])
        heatmap = json.loads(heatmap_json) if isinstance(heatmap_json, str) else (heatmap_json or [])
        grouped = []
        current = None
        for item in raw:
            try:
                start = max(0.0, float(item.get("start_sec", 0.0)))
                end = max(start + 0.02, float(item.get("end_sec", start + 0.08)))
                word = str(item.get("word", "")).strip()
                if not word:
                    continue
                gap = start - current["end"] if current else 999.0
                if current is None or gap > 1.15 or start - current["start"] > 7.0 or current["text"].endswith((".", "!", "?")):
                    if current:
                        grouped.append(current)
                    current = {"start": start, "end": end, "text": word}
                else:
                    current["end"] = end
                    current["text"] += " " + word
            except Exception:
                continue
        if current:
            grouped.append(current)
        duration = max(0.0, float(duration_sec or 0))
        moments = []
        if grouped and duration > 0:
            moments = clipper_engine._content_moments(
                grouped, duration, max(8.0, float(clip_duration_sec)),
                heatmap, [], [], "Local video", max(1, min(int(num_clips), 5)), []
            )
            # The recovered llm_analyzer.py has a useful transcript-only NLP fallback.
            # Run it only as a cheap fallback/second opinion; never load llama.cpp here.
            # Pro's Qwen LiteRT model remains the only neural LLM used in the active app.
            try:
                from foundation import llm_analyzer
                transcript = "\n".join(
                    "[%s] %s" % (clipper_engine._fmt_ts(c["start"]), c["text"]) for c in grouped
                )[:12000]
                nlp_result = json.loads(llm_analyzer.find_viral_moments(
                    transcript, duration, "", count=max(1, min(int(num_clips), 5)),
                    clip_duration_sec=int(clip_duration_sec), candidates=moments[:6]
                ))
                nlp_moments = nlp_result.get("moments", []) if nlp_result.get("status") == "success" else []
                for item in nlp_moments:
                    # Reject ratio-based placeholder windows: only accept moments tied
                    # to a real timestamped transcript line from the source.
                    if not str(item.get("reason", "")).startswith("Peak audience reaction at "):
                        continue
                    st = int(float(item.get("start_sec", -1)))
                    if st < 0 or any(abs(st - int(float(existing.get("start_sec", 0)))) < max(12, int(clip_duration_sec * 0.6)) for existing in moments):
                        continue
                    moments.append({
                        "index": len(moments) + 1,
                        "start_sec": st,
                        "end_sec": min(duration, st + max(8, int(clip_duration_sec))),
                        "offset_in_snippet": max(0.0, st - 0.15),
                        "hook_title": item.get("hook_title", ""),
                        "reason": item.get("reason", "Transcript NLP fallback"),
                        "summary": item.get("summary", ""),
                        "why_viral": item.get("why_viral", ""),
                        "viral_score": int(item.get("viral_score", 0)),
                        "transcript_text": item.get("summary", ""),
                        "signals": {"nlp_fallback": True},
                    })
                moments.sort(key=lambda m: int(m.get("viral_score", 0)), reverse=True)
                moments = moments[:max(1, min(int(num_clips), 5))]
            except Exception:
                pass
        return json.dumps({"status": "success", "engine": "recovered_content_moment_scorer+nlp_fallback",
                           "input_words": len(raw), "grouped_cues": len(grouped), "clips": moments})
    except Exception as exc:
        return json.dumps({"status": "error", "engine": "recovered_content_moment_scorer",
                           "message": str(exc)[:300], "clips": []})


def capture_live_on_hype(url, output_dir, duration_sec=20, max_wait_sec=180, poll_interval_sec=4):
    """Wait for a real chat spike, then capture the current HLS window.

    Returns a JSON result. It never pretends a capture happened when chat is
    unavailable or no spike occurred before the bounded timeout.
    """
    import json, os, time
    from foundation import live_stream_engine
    os.makedirs(output_dir, exist_ok=True)
    check = json.loads(live_stream_engine.check_live_stream(url))
    if check.get("status") != "success" or not check.get("is_live"):
        return json.dumps({"status": "error", "stage": "live_preflight",
                           "message": check.get("message", "This URL is not currently live.")})
    started = json.loads(live_stream_engine.start_monitoring(url))
    if started.get("status") != "success":
        return json.dumps({"status": "error", "stage": "chat_monitor",
                           "message": started.get("message", "Live chat monitoring unavailable.")})
    deadline = time.time() + max(15, int(max_wait_sec))
    last = {}
    try:
        while time.time() < deadline:
            last = json.loads(live_stream_engine.poll_chat())
            if last.get("status") == "success" and last.get("is_spike"):
                capture = json.loads(live_stream_engine.download_live_clip(
                    url, os.path.join(output_dir, "live_capture"), int(duration_sec)))
                if capture.get("status") == "success" and os.path.isfile(capture.get("raw_snippet_path", "")):
                    capture["trigger"] = "live_chat_hype_spike"
                    capture["hype_level"] = last.get("hype_level", 0)
                    capture["comments_in_window"] = last.get("comments_in_window", 0)
                    return json.dumps(capture)
                return json.dumps({"status": "error", "stage": "hls_capture",
                                   "message": capture.get("message", "HLS capture failed after spike."),
                                   "hype": last})
            time.sleep(max(1, int(poll_interval_sec)))
        return json.dumps({"status": "timeout", "stage": "chat_monitor",
                           "message": "No chat hype spike detected before timeout; no clip was fabricated.",
                           "last_hype": last})
    finally:
        live_stream_engine.stop_monitoring()
