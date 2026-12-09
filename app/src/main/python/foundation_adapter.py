"""Safe bridge from DigiClips Pro to the recovered DigiClips 1.0.15 engines.

The active VOD path fuses metadata-derived moment scores into Pro's local pipeline.
The optional fragment downloader and live-stream helpers remain isolated because
the current Media3 editor expects original-source timestamps and a VOD source URI.
"""
import os
from foundation import clipper_engine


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
