"""
clipper_engine.py  —  Viral Clipper Android on-device engine
Runs inside Chaquopy (Python 3.9 on Android) via yt-dlp + FFmpegKit.

TESTED working player clients (yt-dlp 2025.10.14):
  - android       : WORKS for most videos [OK]
  - android_music : WORKS as fallback [OK]
  - android_creator: WORKS as fallback [OK]
  - ios           : Fails "Requested format not available" [FAIL]
  - web           : Fails "Requested format not available" [FAIL]
  - tv_embedded   : Fails "No longer supported" [FAIL]
  - mweb          : Fails "Page needs to be reloaded" [FAIL]

IMPORTANT: Python 3.9 compatible — no X | Y unions, no match statements.
"""
from __future__ import annotations

import os
import re
import struct
import threading
import time
import json
import math
import bisect
import html as html_lib
import traceback
import ssl
import random
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor
from typing import Dict, List, Optional, Tuple

_MEM_INFO_CACHE = {}  # type: Dict[str, Dict]

# ── Android SSL patch ─────────────────────────────────────────────────────────
try:
    import certifi
    _CERTIFI_PATH = certifi.where()
    _orig_ssl = ssl.create_default_context

    def _patched_ssl(purpose=ssl.Purpose.SERVER_AUTH, **kw):
        ctx = _orig_ssl(purpose, **kw)
        try:
            ctx.load_verify_locations(cafile=_CERTIFI_PATH)
        except Exception:
            pass
        return ctx

    ssl.create_default_context = _patched_ssl
except Exception:
    pass

import yt_dlp


# ─────────────────────────────────────────────────────────────────────────────
# URL normalization
# ─────────────────────────────────────────────────────────────────────────────

def _extract_url_timestamp(url):
    # type: (str) -> Optional[int]
    """Extract ?t=120 or &t=1m30s timestamp from video URL if present."""
    m = re.search(r'[?&#]t=([0-9hms]+)', url)
    if not m:
        return None
    val = m.group(1)
    if val.isdigit():
        return int(val)
    hrs = re.search(r'(\d+)h', val)
    mins = re.search(r'(\d+)m', val)
    secs = re.search(r'(\d+)s', val)
    total = 0
    if hrs: total += int(hrs.group(1)) * 3600
    if mins: total += int(mins.group(1)) * 60
    if secs: total += int(secs.group(1))
    return total if total > 0 else None


def _extract_video_id(url):
    # type: (str) -> Optional[str]
    """Return 11-char video ID from any URL variant, or None."""
    patterns = [
        r'youtu\.be/([A-Za-z0-9_-]{11})',
        r'[?&]v=([A-Za-z0-9_-]{11})',
        r'/shorts/([A-Za-z0-9_-]{11})',
        r'/embed/([A-Za-z0-9_-]{11})',
        r'/live/([A-Za-z0-9_-]{11})',
    ]
    for pat in patterns:
        m = re.search(pat, url)
        if m:
            return m.group(1)
    return None


def _normalize_url(url):
    # type: (str) -> Optional[str]
    vid = _extract_video_id(url.strip())
    return ("https://www.youtube.com/watch?v=" + vid) if vid else None


# ─────────────────────────────────────────────────────────────────────────────
# yt-dlp option builders
# ─────────────────────────────────────────────────────────────────────────────

_ANDROID_UA = (
    "com.google.android.youtube/19.09.37 (Linux; U; Android 12; GB) gzip"
)
_MOBILE_UA = (
    "Mozilla/5.0 (Linux; Android 12; Pixel 6) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/112.0.0.0 Mobile Safari/537.36"
)
_IOS_UA = (
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) "
    "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
)

# Prioritize reliable Android/VR/iOS clients; keep Dual-Stack networking open for VoWiFi/IPv6
_META_CLIENT_SEQUENCES = [
    ["android"],
    ["android_vr"],
    ["ios"],
    ["android_creator"],
    ["tv_embedded"],
    ["web_embedded"],
    ["mweb"],
    ["android_music"],
]

_DL_CLIENT_SEQUENCES = [
    ["android_vr"],
    ["ios"],
    ["android"],
    ["tv_embedded"],
    ["android_creator"],
    ["mweb"],
]


def _get_ssl_ctx():
    # type: () -> ssl.SSLContext
    try:
        import certifi
        return ssl.create_default_context(cafile=certifi.where())
    except Exception:
        ctx = ssl.create_default_context()
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        return ctx


def _find_cookie_file():
    # type: () -> Optional[str]
    candidates = [
        "youtube_cookies.txt",
        "cookies.txt",
        os.path.expanduser("~/youtube_cookies.txt"),
    ]
    for c in candidates:
        if os.path.isfile(c) and os.path.getsize(c) > 0:
            return c
    return None


def _make_opts(clients, skip_download=True, extra=None):
    # type: (List[str], bool, Optional[Dict]) -> Dict
    ua = _IOS_UA if "ios" in clients else _MOBILE_UA
    opts = {
        "quiet":              True,
        "no_warnings":        True,
        "skip_download":      skip_download,
        "nocheckcertificate": True,
        "socket_timeout":     18,
        "retries":            2,
        "extractor_retries":  2,
        "fragment_retries":   2,
        "geo_bypass":         True,
        "ignoreerrors":       False,
        "writesubtitles":     False,
        "writeautomaticsub":  False,
        "extractor_args": {
            "youtube": {
                "player_client": clients,
            }
        },
        "http_headers": {
            "User-Agent": ua,
            "Accept-Language": "en-US,en;q=0.9",
        },
    }
    cookie_file = _find_cookie_file()
    if cookie_file:
        opts["cookiefile"] = cookie_file
    if extra:
        opts.update(extra)
    return opts


def _friendly_video_error(raw_err, stage="import"):
    # type: (str, str) -> str
    """
    Convert raw extractor/network exceptions into a clean, user-friendly explanation
    plus actionable steps to resolve it. Never exposes CLI flags, client tags, or raw stack logs.
    """
    low = (raw_err or "").lower()

    if any(k in low for k in ("confirm your age", "age-restricted", "age restricted", "inappropriate for some users", "sign in to confirm your age")):
        return (
            "Age-Restricted Video (18+)\n\n"
            "This video is age-restricted by its creator and cannot be loaded without signing in.\n\n"
            "How to fix:\n"
            "• Paste another public non-age-restricted video link\n"
            "• Make sure the link plays openly in a private browser tab without login"
        )

    if any(k in low for k in ("confirm you're not a bot", "not a bot", "too many requests", "http error 429")):
        return (
            "Network Verification Triggered\n\n"
            "Your current network IP was temporarily rate-limited.\n\n"
            "How to fix:\n"
            "• Switch between Wi-Fi and Mobile Data (or toggle Airplane Mode for 5 seconds)\n"
            "• Wait 20–30 seconds and tap Retry"
        )

    if any(k in low for k in ("private video", "this video is private", "members-only", "join this channel", "video unavailable", "has been removed", "copyright")):
        return (
            "Video Unavailable or Restricted\n\n"
            "This video is private, members-only, or removed by the creator.\n\n"
            "How to fix:\n"
            "• Verify the video is set to Public (not Private or Members-Only)\n"
            "• Copy a fresh Share link and try again"
        )

    if any(k in low for k in ("live event will begin", "premieres in", "recording not available", "is_live")):
        return (
            "Broadcast Not Ready Yet\n\n"
            "This video is an upcoming premiere or an active broadcast still processing.\n\n"
            "How to fix:\n"
            "• For active streams, switch to the Live Stream tab\n"
            "• For premieres, wait until the stream ends and becomes a normal video"
        )

    if any(k in low for k in ("timed out", "timeout", "urlopen", "connection", "ssl", "getaddrinfo", "nodename", "network", "unreachable")):
        return (
            "Connection Timed Out\n\n"
            "Could not reach the video server cleanly on the current connection.\n\n"
            "How to fix:\n"
            "• Check that your Wi-Fi or 5G connection is stable\n"
            "• Turn off any VPN or private DNS / ad-blocker and tap Retry"
        )

    if stage == "preview":
        return (
            "Could Not Load Video Preview\n\n"
            "Unable to fetch a preview frame for this link right now.\n\n"
            "How to fix:\n"
            "• Check your internet connection and tap Retry Preview\n"
            "• Or paste another public video link"
        )

    return (
        "Could Not Import This Video\n\n"
        "The video source could not be loaded right now.\n\n"
        "How to fix:\n"
        "• Make sure the link opens a public video without requiring login\n"
        "• Switch between Wi-Fi and Mobile Data and tap Retry"
    )


# ─────────────────────────────────────────────────────────────────────────────
# Step 1: Metadata extraction with fallback
# ─────────────────────────────────────────────────────────────────────────────

def _caption_tracks_to_dicts(caption_tracks):
    # type: (List[Dict]) -> Tuple[Dict, Dict]
    subs = {}
    auto_subs = {}
    for tr in caption_tracks or []:
        if not isinstance(tr, dict):
            continue
        lang = str(tr.get("languageCode") or "").strip()
        base_url = str(tr.get("baseUrl") or "").strip()
        if not lang or not base_url:
            continue
        base_no_fmt = re.sub(r'&fmt=[^&]+', '', base_url)
        entries = [
            {"ext": "json3", "url": base_no_fmt + "&fmt=json3"},
            {"ext": "vtt", "url": base_no_fmt + "&fmt=vtt"},
        ]
        if str(tr.get("kind") or "").lower() == "asr":
            auto_subs[lang] = entries
        else:
            subs[lang] = entries
    return subs, auto_subs


def _direct_innertube_player(vid):
    # type: (str) -> Optional[Dict]
    """
    Lightweight, zero-key direct YouTube InnerTube player + watch-page extractor.
    Bypasses yt_dlp bottlenecks on slow VoWiFi/mobile connections and retrieves
    video details, streams, and word-timed YouTube captionTracks directly.
    """
    if not vid:
        return None
    ssl_ctx = _get_ssl_ctx()
    client_payloads = [
        (
            {
                "clientName": "ANDROID_VR",
                "clientVersion": "1.60.19",
                "androidSdkVersion": 34,
                "hl": "en",
                "gl": "US",
            },
            "com.google.android.apps.youtube.vr.oculus/1.60.19 (Linux; U; Android 14) gzip",
        ),
        (
            {
                "clientName": "IOS",
                "clientVersion": "19.29.1",
                "deviceMake": "Apple",
                "deviceModel": "iPhone16,2",
                "hl": "en",
                "gl": "US",
            },
            _IOS_UA,
        ),
        (
            {
                "clientName": "ANDROID",
                "clientVersion": "19.29.37",
                "androidSdkVersion": 34,
                "hl": "en",
                "gl": "US",
            },
            _MOBILE_UA,
        ),
    ]

    player_data = None
    for client_ctx, ua in client_payloads:
        try:
            body = json.dumps({
                "context": {"client": client_ctx},
                "videoId": vid,
                "contentCheckOk": True,
                "racyCheckOk": True,
            }).encode("utf-8")
            req = urllib.request.Request(
                "https://www.youtube.com/youtubei/v1/player?prettyPrint=false",
                data=body,
                headers={
                    "Content-Type": "application/json",
                    "User-Agent": ua,
                    "Accept-Language": "en-US,en;q=0.9",
                },
            )
            with urllib.request.urlopen(req, timeout=14, context=ssl_ctx) as resp:
                parsed = json.loads(resp.read().decode("utf-8", "ignore"))
            if isinstance(parsed, dict) and parsed.get("videoDetails"):
                player_data = parsed
                break
        except Exception:
            continue

    # Watch HTML fallback (works even if InnerTube player JSON endpoint is blocked/throttled)
    if not player_data:
        try:
            w_req = urllib.request.Request(
                "https://www.youtube.com/watch?v=%s&hl=en" % vid,
                headers={"User-Agent": _MOBILE_UA, "Accept-Language": "en-US,en;q=0.9"},
            )
            with urllib.request.urlopen(w_req, timeout=14, context=ssl_ctx) as resp:
                html_text = resp.read().decode("utf-8", "ignore")
            m = re.search(r'ytInitialPlayerResponse\s*=\s*(\{.+?\})\s*;\s*(?:var\s|window\[|<\/script>)', html_text, re.DOTALL)
            if m:
                parsed = json.loads(m.group(1))
                if isinstance(parsed, dict) and parsed.get("videoDetails"):
                    player_data = parsed
        except Exception:
            pass

    if not player_data:
        return None

    vd = player_data.get("videoDetails") or {}
    sd = player_data.get("streamingData") or {}
    cap_tracks = (
        player_data.get("captions", {})
        .get("playerCaptionsTracklistRenderer", {})
        .get("captionTracks", [])
    )
    subs, auto_subs = _caption_tracks_to_dicts(cap_tracks)

    formats = []
    for raw_f in (sd.get("formats") or []) + (sd.get("adaptiveFormats") or []):
        if not isinstance(raw_f, dict):
            continue
        f_url = raw_f.get("url")
        if not f_url:
            continue
        mime = str(raw_f.get("mimeType") or "")
        ext = "mp4" if "mp4" in mime else ("m4a" if "audio/mp4" in mime else ("webm" if "webm" in mime else "mp4"))
        is_audio_only = mime.startswith("audio/")
        audio_track = raw_f.get("audioTrack") or {}
        at_id = str(audio_track.get("id") or "")
        at_lang = at_id.split(".")[0].strip() if at_id else ""
        at_name = str(audio_track.get("displayName") or "")
        formats.append({
            "format_id": str(raw_f.get("itag") or len(formats)),
            "url": f_url,
            "ext": ext,
            "height": int(raw_f.get("height") or 0) if not is_audio_only else None,
            "width": int(raw_f.get("width") or 0) if not is_audio_only else None,
            "vcodec": "none" if is_audio_only else (mime.split("codecs=")[-1].strip('"') if "codecs=" in mime else "avc1"),
            "acodec": "none" if (not is_audio_only and raw_f.get("audioChannels") is None and "adaptiveFormats" in str(raw_f)) else "mp4a.40.2",
            "tbr": float(raw_f.get("bitrate") or 0) / 1000.0,
            "filesize": int(raw_f.get("contentLength") or 0) or None,
            "protocol": "https",
            "language": at_lang,
            "format_note": at_name,
            "language_preference": 10 if "original" in at_name.lower() else (1 if audio_track.get("audioIsDefault") else 0),
        })
    if sd.get("hlsManifestUrl"):
        formats.append({
            "format_id": "hls_manifest",
            "url": sd.get("hlsManifestUrl"),
            "ext": "mp4",
            "height": 1080,
            "vcodec": "avc1",
            "acodec": "mp4a.40.2",
            "protocol": "m3u8_native",
        })

    return {
        "id": vid,
        "title": vd.get("title") or "Video Stream",
        "channel": vd.get("author") or "Creator",
        "uploader": vd.get("author") or "Creator",
        "duration": float(vd.get("lengthSeconds") or 0),
        "description": vd.get("shortDescription") or "",
        "subtitles": subs,
        "automatic_captions": auto_subs,
        "formats": formats,
        "language": "",
        "_raw_caption_tracks": cap_tracks,
    }


def _extract_info(url):
    # type: (str) -> Tuple[Optional[Dict], str]
    """
    Try mobile/VR client sequences via yt_dlp, then fall back to direct InnerTube JSON extractor
    so VoWiFi/throttled connections never stall on "Connection Timed Out".
    """
    errors = []

    for clients in _META_CLIENT_SEQUENCES:
        opts = _make_opts(clients, skip_download=True)
        opts["ignoreerrors"] = False
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(url, download=False)
            if info and (info.get("title") or info.get("formats")):
                return info, ""
            errors.append("Client %s: returned empty" % clients)
        except Exception as e:
            err_str = str(e)
            errors.append("Client %s: %s" % (clients, err_str[:120]))
            continue

    # Direct InnerTube fallback if yt_dlp fails or times out across clients
    vid = _extract_video_id(url)
    direct_info = _direct_innertube_player(vid) if vid else None
    if direct_info:
        print("[ClipperEngine] Direct InnerTube fallback succeeded for %s" % vid)
        return direct_info, ""

    return None, " | ".join(errors)


# ─────────────────────────────────────────────────────────────────────────────
# Step 2: Viral timestamp detection
# ─────────────────────────────────────────────────────────────────────────────

_TIME_RE = re.compile(r'\b(?:(\d{1,2}):)?([0-5]?\d):([0-5]\d)\b')


def _clean_hook_title(text):
    # type: (str) -> str
    """Format a punchy 3-6 word viral hook title in UPPERCASE."""
    if not text:
        return ""
    t = re.sub(r'\b(?:(\d{1,2}):)?([0-5]?\d):([0-5]\d)\b', ' ', text)
    t = re.sub(r'https?://\S+', ' ', t)
    t = re.sub(r'[^A-Za-z0-9\s!?\'-]', ' ', t)
    words = [w.strip() for w in t.split() if w.strip()]
    if not words:
        return ""
    return " ".join(words[:5]).upper()


# ─────────────────────────────────────────────────────────────────────────────
# Content-aware transcript analysis
# ─────────────────────────────────────────────────────────────────────────────

_TIME_LINE_RE = re.compile(
    r'((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})\s*-->\s*((?:\d{1,2}:)?\d{2}:\d{2}[.,]\d{3})'
)

_EMOTION_RE = re.compile(
    r"\b(?:omg|wtf|insane|crazy|unbelievable|shocking|shocked|secret|mistake|never|"
    r"actually|literally|honestly|biggest|worst|best|free|warning|exposed|truth|"
    r"failed|failure|win|won|lost|rich|broke|danger|dangerous|illegal|arrested|"
    r"killed|died|dead|love|hate|fear|scared|angry|happy|cried|crying|surprised|"
    r"amazing|incredible|unexpected|finally|revealed|hack|proof|caught|scam|viral|"
    r"blow|mind|wild|nobody|everyone|stop|listen|look|watch)\b",
    re.IGNORECASE,
)

_HINGLISH_EMOTION_RE = re.compile(
    r"\b(?:yaar|bhai|matlab|sach|sachchi|jhoot|jhuth|paise|paisa|karod|crore|lakh|"
    r"kya|kyun|kyu|kaise|nahi|nahin|bilkul|pagal|mast|zabardast|kamaal|dhoka|"
    r"galti|asli|dekho|suno|samjho|batao|kabhi|hamesha|bahut|zyada|thoda|acha|"
    r"bura|mazaa|maza|dhamaka|toofan|jhatka|chauk|gaya|gayi|khatam|panga|scene)\b",
    re.IGNORECASE,
)

_HOOK_RE = re.compile(
    r"\b(?:how|why|what|when|where|who|which|secret|mistake|truth|reason|nobody|"
    r"everyone|stop|never|always|before|after|warning|proof|exposed|finally|"
    r"actually|literally|watch|listen|imagine|suppose|if)\b",
    re.IGNORECASE,
)

# Multi-word hype/panic/reaction phrases inspired by DIGIRG CLIP excitement scorer
_EXCITE_PHRASE_RE = re.compile(
    r"(?:oh my (?:god|gosh)|oh shit|holy (?:shit|crap|hell)|no way|what the (?:hell|heck)|"
    r"let'?s go+|watch out|behind you|clip (?:it|that)|are+ yaar|are+ bhai|kya baat|"
    r"oh teri|police wale|mar gaya|maar gaya|bhaag\w*|bachao|hat teri|bhai sahab|dhamaka)",
    re.IGNORECASE,
)

_HINGLISH_HOOK_RE = re.compile(
    r"\b(?:kaise|kyun|kyu|kya|kab|kahan|kaun|sach|raaz|galti|asal|asli|dekho|"
    r"suno|samjho|batao|agar|toh|phir|lekin|magar|kyunki)\b",
    re.IGNORECASE,
)

_NUMBER_RE = re.compile(r"(?:[$₹€£]\s?\d|\d+(?:[.,]\d+)?\s?(?:%|percent|kg|km|million|billion|lakh|crore|rupees|dollars))", re.IGNORECASE)

_FILLER_RE = re.compile(
    r"\[(?:music|applause|laughter|laughs|silence|noise|sound effect)\]|"
    r"\((?:music|applause|laughter|laughs|silence|noise)\)|>>|<[^>]+>",
    re.IGNORECASE,
)


def _fmt_ts(seconds):
    # type: (float) -> str
    try:
        total = max(0, int(float(seconds)))
    except Exception:
        total = 0
    h, rem = divmod(total, 3600)
    m, s = divmod(rem, 60)
    if h:
        return "%02d:%02d:%02d" % (h, m, s)
    return "%02d:%02d" % (m, s)


def _parse_clock(value):
    # type: (str) -> float
    value = (value or "").strip().replace(",", ".")
    if not value:
        return 0.0
    parts = value.split(":")
    try:
        if len(parts) == 3:
            return int(parts[0]) * 3600.0 + int(parts[1]) * 60.0 + float(parts[2])
        if len(parts) == 2:
            return int(parts[0]) * 60.0 + float(parts[1])
        return float(parts[0])
    except Exception:
        return 0.0


def _clean_caption_text(raw):
    # type: (str) -> str
    if not raw:
        return ""
    text = html_lib.unescape(raw)
    text = _FILLER_RE.sub(" ", text)
    text = text.replace("&nbsp;", " ").replace("\u200b", " ")
    text = re.sub(r"\s+", " ", text)
    return text.strip(" \t\r\n-–—|")


def _approximate_words(text, start, end):
    # type: (str, float, float) -> List[Dict]
    words = [w for w in re.findall(r"[^\s]+", text or "") if w]
    if not words:
        return []
    duration = max(0.25, end - start)
    per = duration / float(len(words))
    out = []
    for i, word in enumerate(words):
        out.append({
            "word": word,
            "start": start + i * per,
            "end": start + (i + 1) * per,
        })
    return out


def _parse_vtt_srt_text(raw):
    # type: (str) -> List[Dict]
    """Parse VTT/SRT into timed cues with approximate word timings."""
    cues = []
    if not raw:
        return cues
    current_start = None
    current_end = None
    current_lines = []
    last_text = ""

    def flush():
        nonlocal current_start, current_end, current_lines, last_text
        if current_start is not None and current_lines:
            text = _clean_caption_text(" ".join(current_lines))
            # Strip progressive roll-up duplicate prefix from YouTube VTT cues
            if text and last_text and text.lower().startswith(last_text.lower()):
                suffix = text[len(last_text):].strip()
                text = suffix
            if text and text.lower() != last_text.lower():
                cues.append({
                    "start": max(0.0, current_start),
                    "end": max(current_start + 0.35, current_end),
                    "text": text,
                    "words": _approximate_words(text, current_start, max(current_start + 0.35, current_end)),
                })
                last_text = text
        current_start = None
        current_end = None
        current_lines = []

    for line in raw.splitlines():
        trimmed = line.strip()
        if not trimmed:
            flush()
            continue
        m = _TIME_LINE_RE.search(trimmed)
        if m:
            flush()
            current_start = _parse_clock(m.group(1))
            current_end = _parse_clock(m.group(2))
            continue
        if trimmed.startswith("WEBVTT") or trimmed.startswith("NOTE") or trimmed.startswith("Kind:") \
                or trimmed.startswith("Language:") or trimmed.startswith("Style:") or trimmed.startswith("Region:"):
            continue
        if current_start is not None:
            clean = _clean_caption_text(trimmed)
            if clean:
                current_lines.append(clean)
    flush()
    return cues


def _parse_json3_text(raw):
    # type: (str) -> List[Dict]
    """Parse YouTube JSON3 captions, preserving true word-level timing when present."""
    cues = []
    try:
        obj = json.loads(raw)
    except Exception:
        return cues
    events = obj.get("events") or []
    last_text = ""
    for ev in events:
        if not isinstance(ev, dict):
            continue
        segs = ev.get("segs") or []
        if not segs:
            continue
        text = _clean_caption_text("".join(str(s.get("utf8", "")) for s in segs if isinstance(s, dict)))
        if not text or text.lower() == last_text.lower():
            continue
        start = max(0.0, float(ev.get("tStartMs", 0) or 0) / 1000.0)
        dur = float(ev.get("dDurationMs", 0) or 0) / 1000.0
        end = max(start + 0.35, start + dur)

        timed_tokens = []
        for seg in segs:
            if not isinstance(seg, dict):
                continue
            chunk = str(seg.get("utf8", "") or "")
            offset = seg.get("tOffsetMs")
            if offset is None:
                continue
            token_start = start + max(0.0, float(offset) / 1000.0)
            for tok in re.finditer(r"\S+", chunk):
                timed_tokens.append((tok.group(0), token_start))

        words = []
        if timed_tokens:
            for i, (word, word_start) in enumerate(timed_tokens):
                next_start = timed_tokens[i + 1][1] if i + 1 < len(timed_tokens) else end
                words.append({
                    "word": word,
                    "start": max(start, word_start),
                    "end": max(word_start + 0.08, min(end, next_start)),
                })
        else:
            words = _approximate_words(text, start, end)

        cues.append({"start": start, "end": end, "text": text, "words": words})
        last_text = text
    return cues


def _cues_from_file(path):
    # type: (str) -> List[Dict]
    try:
        raw = open(path, "rb").read().decode("utf-8", errors="replace")
    except Exception:
        return []
    low = path.lower()
    if low.endswith(".json3"):
        cues = _parse_json3_text(raw)
        if cues:
            return cues
    return _parse_vtt_srt_text(raw)


def _lang_rank(lang, original_language):
    # type: (str, str) -> int
    ll = (lang or "").lower()
    orig = (original_language or "").lower().replace("_", "-")
    if orig and (ll == orig or ll.startswith(orig + "-") or orig.startswith(ll + "-")):
        return 0
    if "orig" in ll:
        return 1
    if ll.startswith("hi"):
        return 2
    if ll == "en" or ll.startswith("en-"):
        return 3
    return 4


def _iter_subtitle_tracks(info):
    # type: (Dict) -> List[Dict]
    """
    Return downloadable subtitle tracks sorted by manual/auto, language and format quality.
    Filters out broken English auto-captions when the video itself is Hindi/Hinglish so
    the on-device neural ASR (GTCRN + Whisper Base) can transcribe real speech instead.
    """
    original_language = str(info.get("language") or "")
    title_desc = (str(info.get("title") or "") + " " + str(info.get("description") or "")[:400])
    looks_hindi_or_hinglish = (
        original_language.lower().startswith("hi")
        or bool(re.search(r"[\u0900-\u097F]", title_desc))
        or len(_HINGLISH_EMOTION_RE.findall(title_desc)) >= 1
        or len(_HINGLISH_HOOK_RE.findall(title_desc)) >= 2
    )
    tracks = []
    groups = [
        (0, info.get("subtitles") or {}),
        (1, info.get("automatic_captions") or {}),
    ]
    for source_rank, group in groups:
        if not isinstance(group, dict):
            continue
        for lang, formats in group.items():
            if not isinstance(formats, list):
                continue
            ll = str(lang or "").lower().strip()
            # Strictly allow ONLY English or Hindi/Hinglish subtitles (never Urdu, Arabic, Indonesian, etc.)
            is_allowed_lang = (
                ll == "en" or ll.startswith("en-")
                or ll == "hi" or ll.startswith("hi-")
            )
            if not is_allowed_lang:
                continue
            # Never trust YouTube auto-generated English when video speech is Hindi/Hinglish
            if source_rank == 1 and looks_hindi_or_hinglish and (ll == "en" or ll.startswith("en-")):
                continue
            for fmt in formats:
                if not isinstance(fmt, dict):
                    continue
                ext = str(fmt.get("ext") or "").lower()
                url = fmt.get("url")
                if ext not in ("json3", "vtt", "srt") or not url:
                    continue
                fmt_rank = {"json3": 0, "vtt": 1, "srt": 2}.get(ext, 3)
                tracks.append({
                    "source_rank": source_rank,
                    "lang_rank": _lang_rank(lang, original_language),
                    "fmt_rank": fmt_rank,
                    "lang": lang,
                    "ext": ext,
                    "url": url,
                })
    tracks.sort(key=lambda t: (t["source_rank"], t["lang_rank"], t["fmt_rank"]))
    return tracks


def _fetch_subtitle_file(info, output_dir):
    # type: (Dict, str) -> Tuple[str, List[Dict], str, bool]
    """
    Self-built free YouTube Transcript Engine:
    1. Pulls YouTube manual & auto word-timed JSON3/VTT tracks (plus InnerTube enrichment if missing).
    2. Strictly limits output to Hindi (for Devanagari -> Hinglish) and English.
    3. Automatically fetches a translated English track (`&tlang=en`) or Hindi track (`&tlang=hi`)
       straight from YouTube's timedtext service when the opposite language track isn't listed.
    """
    ssl_ctx = _get_ssl_ctx()
    vid = str(info.get("id") or "")
    has_sub_dict = bool((info.get("subtitles") or {}) or (info.get("automatic_captions") or {}))
    if not has_sub_dict and vid:
        direct_info = _direct_innertube_player(vid)
        if direct_info:
            if not info.get("subtitles"):
                info["subtitles"] = direct_info.get("subtitles") or {}
            if not info.get("automatic_captions"):
                info["automatic_captions"] = direct_info.get("automatic_captions") or {}

    tracks = _iter_subtitle_tracks(info)
    headers = {
        "User-Agent": _MOBILE_UA,
        "Accept-Language": "en-US,en;q=0.9",
    }
    primary_dest = ""
    primary_cues = []
    primary_lang = ""
    primary_is_manual = False
    primary_url = ""
    fetched_en = False

    def _download_track(url_str, lang_code, ext_str, is_manual_flag):
        req = urllib.request.Request(url_str, headers=headers)
        with urllib.request.urlopen(req, timeout=16, context=ssl_ctx) as resp:
            raw = resp.read(16 * 1024 * 1024 + 1)
        if not raw or len(raw) > 16 * 1024 * 1024:
            return None, []
        safe_lang = re.sub(r"[^A-Za-z0-9_-]+", "_", lang_code or "und")[:24]
        dest = os.path.join(output_dir, "captions.%s.%s" % (safe_lang, ext_str))
        with open(dest, "wb") as fh:
            fh.write(raw)
        cues = _cues_from_file(dest)
        return (dest, cues) if cues else (None, [])

    for track in tracks[:12]:
        lang_str = str(track["lang"] or "")
        is_en = (lang_str.lower() == "en" or lang_str.lower().startswith("en-"))
        if primary_dest and (fetched_en or not is_en):
            break
        if primary_dest and is_en and (primary_lang.lower() == lang_str.lower()):
            continue
        try:
            dest, cues = _download_track(track["url"], lang_str, track["ext"], track["source_rank"] == 0)
            if dest and cues:
                print("[ClipperEngine] YouTube Transcript (%s, %s, %d cues): %s" % (
                    "manual" if track["source_rank"] == 0 else "auto", lang_str, len(cues), dest
                ))
                if not primary_dest:
                    primary_dest = dest
                    primary_cues = cues
                    primary_lang = lang_str
                    primary_is_manual = (track["source_rank"] == 0)
                    primary_url = track["url"]
                if is_en:
                    fetched_en = True
        except Exception as e:
            print("[ClipperEngine] Subtitle fetch failed (%s): %s" % (track.get("ext"), str(e)[:120]))
            continue

    # If still no captions found because video only has Urdu/regional ASR track, auto-translate via YouTube timedtext -> Hindi!
    if not primary_dest:
        fallback_groups = [info.get("subtitles") or {}, info.get("automatic_captions") or {}]
        raw_base_url = ""
        for grp in fallback_groups:
            if not isinstance(grp, dict):
                continue
            for _l, fmts in grp.items():
                if not isinstance(fmts, list):
                    continue
                for fmt in fmts:
                    if isinstance(fmt, dict) and fmt.get("url") and "timedtext" in str(fmt.get("url")):
                        raw_base_url = re.sub(r'&(fmt|tlang)=[^&]+', '', str(fmt["url"]))
                        break
                if raw_base_url:
                    break
            if raw_base_url:
                break
        if raw_base_url:
            for tlang in ("hi", "en"):
                try:
                    t_url = raw_base_url + "&tlang=" + tlang + "&fmt=json3"
                    dest, cues = _download_track(t_url, tlang, "json3", False)
                    if dest and cues:
                        primary_dest = dest
                        primary_cues = cues
                        primary_lang = tlang
                        primary_url = t_url
                        if tlang == "en":
                            fetched_en = True
                        break
                except Exception:
                    continue

    # If video is Hindi and no native English track existed, fetch YouTube's free &tlang=en English translation!
    if primary_dest and not fetched_en and primary_url and "timedtext" in primary_url:
        try:
            en_base = re.sub(r'&(fmt|tlang)=[^&]+', '', primary_url)
            en_url = en_base + "&tlang=en&fmt=json3"
            en_dest, en_cues = _download_track(en_url, "en", "json3", False)
            if en_dest and en_cues:
                print("[ClipperEngine] YouTube auto-translated EN track (%d cues): %s" % (len(en_cues), en_dest))
        except Exception:
            pass

    return primary_dest, primary_cues, primary_lang, primary_is_manual


def _find_downloaded_subtitle(output_dir, prefer_lang=""):
    # type: (str, str) -> Tuple[str, List[Dict], str]
    """Find the best subtitle file already present after a video download."""
    try:
        files = [f for f in os.listdir(output_dir) if f.lower().endswith((".json3", ".vtt", ".srt"))]
    except Exception:
        return "", [], ""
    if not files:
        return "", [], ""

    def rank(name):
        low = name.lower()
        fmt = 0 if low.endswith(".json3") else (1 if low.endswith(".vtt") else 2)
        if prefer_lang == "en":
            lang = 0 if any(x in low for x in [".en-orig.", ".en-us.", ".en-gb.", ".en-ca.", ".en."]) else 2
        else:
            lang = 0 if any(x in low for x in [".hi.", ".en-orig.", ".en-us.", ".en-gb.", ".en."]) else 2
        return (lang, fmt)

    files.sort(key=rank)
    for name in files:
        path = os.path.join(output_dir, name)
        cues = _cues_from_file(path)
        if cues:
            parts = name.split(".")
            lang = parts[1] if len(parts) >= 3 else ""
            return path, cues, lang
    return "", [], ""


def _build_timed_transcript(cues, max_chars=4200):
    # type: (List[Dict], int) -> str
    if not cues:
        return ""
    lines = []
    total = 0
    last_line = ""
    for cue in cues:
        text = _clean_caption_text(cue.get("text", ""))
        if not text or text.lower() == last_line.lower():
            continue
        line = "[%s] %s" % (_fmt_ts(cue.get("start", 0)), text)
        if total + len(line) > max_chars:
            break
        lines.append(line)
        total += len(line) + 1
        last_line = text
    return "\n".join(lines)


def _cue_index(cues):
    # type: (List[Dict]) -> List[float]
    return [float(c.get("start", 0.0)) for c in cues]


def _window_cues(cues, starts, start, end):
    # type: (List[Dict], List[float], float, float) -> List[Dict]
    if not cues:
        return []
    i = max(0, bisect.bisect_left(starts, start - 1.5) - 2)
    out = []
    while i < len(cues):
        c = cues[i]
        if float(c.get("start", 0.0)) >= end:
            break
        if float(c.get("end", 0.0)) > start:
            out.append(c)
        i += 1
    return out


def _comment_signal_map(comments, duration):
    # type: (List, float) -> Tuple[Dict[int, int], List[Dict]]
    buckets = {}
    points = []
    for c in comments or []:
        if not isinstance(c, dict):
            continue
        text = c.get("text", "") or ""
        likes = int(c.get("like_count", 0) or 0)
        for hrs, mins, secs in _TIME_RE.findall(text):
            ts = int(secs) + int(mins) * 60 + (int(hrs) * 3600 if hrs else 0)
            if ts <= 0 or (duration > 0 and ts >= duration - 15):
                continue
            bucket = (ts // 10) * 10
            weight = 5 + min(likes, 500)
            buckets[bucket] = buckets.get(bucket, 0) + weight
            points.append({"ts": ts, "weight": weight, "text": text})
    return buckets, points


def _window_metrics(cues, starts, start, end, heatmap, comment_buckets, comment_points, chapters, duration=0.0):
    # type: (List[Dict], List[float], float, float, List, Dict, List, List, float) -> Dict
    window = max(1.0, end - start)
    overlapping = _window_cues(cues, starts, start, end)
    text = _clean_caption_text(" ".join(c.get("text", "") for c in overlapping))
    word_count = len(text.split())
    speech_duration = 0.0
    first_speech = None
    last_speech = None
    for c in overlapping:
        cs = max(start, float(c.get("start", 0.0)))
        ce = min(end, float(c.get("end", 0.0)))
        if ce > cs:
            speech_duration += ce - cs
        if first_speech is None:
            first_speech = float(c.get("start", 0.0))
        last_speech = float(c.get("end", 0.0))

    emotion_hits = len(_EMOTION_RE.findall(text)) + len(_HINGLISH_EMOTION_RE.findall(text)) + 2 * len(_EXCITE_PHRASE_RE.findall(text))
    hook_hits = len(_HOOK_RE.findall(text)) + len(_HINGLISH_HOOK_RE.findall(text))
    numbers = len(_NUMBER_RE.findall(text))
    exclaims = text.count("!")
    questions = text.count("?")
    density = word_count / window
    coverage = min(1.0, speech_duration / window)
    start_delay = 0.0 if first_speech is None else max(0.0, first_speech - start)
    end_gap = 0.0 if last_speech is None else max(0.0, end - last_speech)

    # Audience replay signal
    heat_score = 0.0
    heat_max = 0.0
    for h in heatmap or []:
        if not isinstance(h, dict):
            continue
        hs = float(h.get("start_time", 0) or 0)
        he = float(h.get("end_time", hs + 10) or (hs + 10))
        if he <= start or hs >= end:
            continue
        overlap = max(0.0, min(end, he) - max(start, hs))
        try:
            val = float(h.get("value", 0) or 0)
        except Exception:
            val = 0.0
        heat_score += val * overlap
        heat_max = max(heat_max, val)
    if speech_duration > 0:
        heat_score = heat_score / window
    if heat_score > 1.5:
        heat_score = heat_score / 100.0
    heat_score = max(0.0, min(1.0, heat_score))
    heat_max = max(0.0, min(1.0, heat_max))

    # Comment signal: timestamp mentions plus clustered reactions inside the window
    comment_score = 0.0
    for bucket, weight in (comment_buckets or {}).items():
        if start - 8 <= bucket <= end + 8:
            comment_score += weight
    if comment_points:
        for p in comment_points:
            if start - 4 <= p["ts"] <= end + 4:
                comment_score += p["weight"] * 0.5
    comment_score = min(1.0, comment_score / 900.0)

    chapter_bonus = 0.0
    for ch in chapters or []:
        if not isinstance(ch, dict):
            continue
        ch_start = float(ch.get("start_time", -999) or -999)
        if 0 <= start - ch_start <= 8:
            chapter_bonus = 1.0
            break

    position = 1.0
    # Penalize the first and last 6% of the source video.
    if duration > 60:
        if start < duration * 0.06:
            position = 0.35
        elif end > duration * 0.94:
            position = 0.55

    boundary_start = 0.0
    for c in overlapping:
        if abs(float(c.get("start", 0.0)) - start) <= 1.2:
            boundary_start = 1.0
            break

    # Check opening 4.5s hook strength & filter generic intro/sponsor fluff
    open_text = _clean_caption_text(" ".join(
        c.get("text", "") for c in overlapping if float(c.get("start", 0.0)) <= start + 4.5
    ))
    opening_hook = 0.0
    if open_text:
        if _HOOK_RE.search(open_text) or _HINGLISH_HOOK_RE.search(open_text) or _EMOTION_RE.search(open_text) or _EXCITE_PHRASE_RE.search(open_text) or "?" in open_text or "!" in open_text:
            opening_hook = 1.0
    low_open = (open_text or text[:160]).lower()
    is_filler_intro = any(
        fw in low_open for fw in (
            "welcome back", "swagat hai", "like and subscribe", "hit the bell", "follow me",
            "we will start soon", "give me a minute", "subscribe to",
            "use code", "sponsored by", "link in description", "hello guys", "thanks for watching"
        )
    )

    # Content quality: strong 4s opening hook, dense emotional speech, clean start, zero intro fluff.
    content = 0.0
    content += min(0.18, (coverage / 0.72) * 0.18)
    content += min(0.10, (density / 3.1) * 0.10)
    content += min(0.13, (emotion_hits / 3.0) * 0.13)
    content += min(0.10, (hook_hits / 3.0) * 0.10)
    content += min(0.05, (exclaims / 2.0) * 0.05)
    content += min(0.04, (questions / 2.0) * 0.04)
    content += min(0.04, (numbers / 2.0) * 0.04)
    content += 0.09 * opening_hook
    content += 0.08 * boundary_start
    content += 0.05 * position
    if is_filler_intro:
        content -= 0.14
    if start_delay > 2.2:
        content -= 0.09
    if end_gap > 4.0:
        content -= 0.03
    content = max(0.0, min(1.0, content))

    if word_count == 0:
        signal = heat_score * 0.55 + comment_score * 0.30 + chapter_bonus * 0.15
        # Empty windows are only useful when no transcript exists at all.
        # Inside transcript analysis they should never beat a spoken window.
        quality = 0.20 + signal * 0.35
    else:
        quality = content * 0.68 + heat_score * 0.15 + comment_score * 0.10 + chapter_bonus * 0.04 + 0.03
    quality = max(0.0, min(1.0, quality))
    viral_score = int(round(42 + quality * 57))
    viral_score = max(45, min(99, viral_score))

    return {
        "text": text,
        "word_count": word_count,
        "density": density,
        "coverage": coverage,
        "emotion_hits": emotion_hits,
        "hook_hits": hook_hits,
        "exclaims": exclaims,
        "questions": questions,
        "numbers": numbers,
        "heat_score": heat_score,
        "heat_max": heat_max,
        "comment_score": comment_score,
        "chapter_bonus": chapter_bonus,
        "boundary_start": boundary_start,
        "start_delay": start_delay,
        "end_gap": end_gap,
        "quality": quality,
        "viral_score": viral_score,
        "cues": overlapping,
    }


def _summary_from_text(text, title=""):
    # type: (str, str) -> str
    clean = _clean_caption_text(text)
    if not clean:
        if title:
            return "Highlight moment from \"%s\", picked from audience replay and engagement signals." % title[:120]
        return "Highlight moment picked from audience replay and engagement signals."

    sentences = [s.strip() for s in re.split(r'(?<=[.!?])\s+', clean) if s.strip()]
    scored = []
    for idx, sentence in enumerate(sentences):
        words = sentence.split()
        if len(words) < 4:
            continue
        score = len(words) * 0.25
        score += len(_EMOTION_RE.findall(sentence)) * 2.0
        score += len(_HINGLISH_EMOTION_RE.findall(sentence)) * 2.0
        score += len(_HOOK_RE.findall(sentence)) * 1.2
        score += len(_NUMBER_RE.findall(sentence)) * 1.5
        if sentence.endswith("?") or sentence.endswith("!"):
            score += 1.5
        if 7 <= len(words) <= 32:
            score += 2.0
        scored.append((score, idx, sentence))
    if not scored:
        words = clean.split()
        summary = " ".join(words[:30])
        if len(words) > 30:
            summary += "..."
        return summary
    scored.sort(reverse=True)
    _, idx, best = scored[0]
    if len(best.split()) < 8 and idx + 1 < len(sentences):
        best = best + " " + sentences[idx + 1]
    if len(best) > 190:
        cut = best[:190]
        best = cut.rsplit(" ", 1)[0].rstrip(" ,;:") + "..."
    return best


def _summary_is_grounded(summary, source_text, min_ratio=0.30):
    # type: (str, str, float) -> bool
    """Reject LLM summaries that are not supported by the spoken transcript."""
    if not summary or not source_text:
        return False
    stop_words = {
        "the", "and", "this", "that", "with", "from", "into", "your", "you",
        "for", "are", "was", "were", "have", "has", "had", "not", "but",
        "his", "her", "him", "she", "they", "them", "their", "its", "about",
        "video", "clip", "moment", "here", "there", "then", "than", "will",
        "what", "when", "where", "who", "why", "how", "all", "just", "very",
    }
    tokens = re.findall(r"[A-Za-z0-9']+", summary.lower())
    content = [t for t in tokens if len(t) > 3 and t not in stop_words]
    if not content:
        return False
    source = source_text.lower()
    hits = sum(1 for t in content if t in source)
    return (float(hits) / float(len(content))) >= min_ratio


def _why_viral_from_metrics(m, llm_reason=""):
    # type: (Dict, str) -> str
    reasons = []
    if m.get("heat_score", 0) >= 0.55 or m.get("heat_max", 0) >= 0.7:
        reasons.append("it aligns with a most-replayed retention peak")
    elif m.get("heat_score", 0) >= 0.25:
        reasons.append("it sits on above-average audience replay")
    if m.get("comment_score", 0) >= 0.30:
        reasons.append("viewers already mention this timestamp in the comments")
    if m.get("emotion_hits", 0) >= 2:
        reasons.append("the spoken language is emotionally charged")
    if m.get("questions", 0) >= 1:
        reasons.append("it opens a question that keeps people watching")
    if m.get("hook_hits", 0) >= 2:
        reasons.append("the first seconds set up a clear curiosity gap")
    if m.get("coverage", 0) >= 0.68 and m.get("density", 0) >= 2.0:
        reasons.append("there is almost no dead air, so retention stays high")
    if m.get("chapter_bonus", 0) > 0:
        reasons.append("it begins on a clean story beat")
    if not reasons:
        reasons.append("it delivers a complete, self-contained moment with an early payoff")
    lead = reasons[:3]
    if llm_reason and len(llm_reason) > 12:
        return llm_reason.strip()[0:240]
    return "High viral potential because " + ", ".join(lead) + "."


def _generate_viral_hook(text, fallback_title=""):
    # type: (str, str) -> str
    """Extract or craft a punchy 3-6 word viral hook title in UPPERCASE from spoken text or title."""
    if text:
        clean = _clean_caption_text(text)
        sentences = re.split(r'[.!?\n]+', clean)
        candidates = []
        for s in sentences:
            s_clean = s.strip()
            words = [w for w in re.findall(r"[A-Za-z0-9']+", s_clean) if len(w) > 1]
            if 3 <= len(words) <= 10:
                score = 0
                if any(_HOOK_RE.match(w) for w in words):
                    score += 3
                if any(_EMOTION_RE.match(w) or _HINGLISH_EMOTION_RE.match(w) for w in words):
                    score += 3
                if _EXCITE_PHRASE_RE.search(s_clean):
                    score += 4
                # Reward payoff/contrast pivot cues ("but", "instead", "lekin", "galti", "finally", "wrong")
                low_s = s_clean.lower()
                for pivot in ("but", "instead", "wrong", "stuck", "finally", "mistake", "lekin", "isliye", "galti", "actually", "whole time"):
                    if pivot in low_s:
                        score += 2
                if "?" in s:
                    score += 2
                candidates.append((score, words))
        if candidates:
            candidates.sort(key=lambda x: x[0], reverse=True)
            best_words = candidates[0][1][:5]
            hook = " ".join(best_words).upper()
            if len(hook) >= 6:
                return hook

    if fallback_title:
        clean_title = _clean_hook_title(fallback_title)
        if clean_title:
            return clean_title
    return "MUST WATCH MOMENT!"


def _generate_social_title(hook, summary="", channel=""):
    # type: (str, str, str) -> str
    """Create a high-CTR social media title with relevant viral hashtags."""
    base = hook.title() if hook else "Insane Viral Moment"
    if len(base) > 45:
        base = base[:45].rsplit(" ", 1)[0]
    tags = ["#Shorts", "#Viral", "#Trending", "#Reels", "#fyp"]
    if channel and len(channel) < 20:
        c = re.sub(r'[^A-Za-z0-9]', '', channel)
        if c:
            tags.insert(0, "#" + c)
    return "%s 😱🔥 %s" % (base, " ".join(tags[:4]))


def _candidate_starts(cues, starts, duration, clip_duration, heatmap, comment_points, chapters, max_candidates=260):
    # type: (List[Dict], List[float], float, float, List, List, List, int) -> List[float]
    if duration <= 2:
        return [0.0]
    max_start = max(0.0, duration - max(4.0, min(clip_duration, duration)))
    candidates = []
    seen = set()

    def add(value):
        v = max(0.0, min(float(value), max_start))
        key = int(v * 2)  # 0.5s buckets
        if key not in seen:
            seen.add(key)
            candidates.append(v)

    # Sample speech starts, keeping a reasonable spread.
    step = max(2.0, clip_duration / 7.0)
    last_sample = -999.0
    for c in cues:
        cs = float(c.get("start", 0.0))
        if cs > max_start:
            break
        if cs - last_sample >= step:
            add(cs)
            last_sample = cs

    for h in heatmap or []:
        if isinstance(h, dict):
            add(float(h.get("start_time", 0) or 0))
    for p in comment_points or []:
        add(float(p.get("ts", 0) or 0))
    for ch in chapters or []:
        if isinstance(ch, dict):
            add(float(ch.get("start_time", 0) or 0))

    # Always include a spread of positions so short/no-caption videos still have options.
    for ratio in (0.12, 0.22, 0.35, 0.48, 0.60, 0.72, 0.84):
        add(max_start * ratio)

    # Snap non-speech starts to the nearest cue boundary within 2.5s.
    if cues:
        snapped = []
        for v in candidates:
            i = bisect.bisect_left(starts, v - 2.5)
            best = v
            best_dist = 2.6
            while i < len(starts) and starts[i] <= v + 2.5:
                dist = abs(starts[i] - v)
                if dist < best_dist:
                    best_dist = dist
                    best = starts[i]
                i += 1
            snapped.append(best)
        candidates = list(dict.fromkeys(round(x, 2) for x in snapped))

    candidates.sort()
    if len(candidates) > max_candidates:
        # Keep a uniform spread plus the highest-priority special timestamps.
        stride = max(1, len(candidates) // max_candidates)
        candidates = candidates[::stride][:max_candidates]
    return candidates


def _content_moments(cues, duration, clip_duration, heatmap, comments, chapters, video_title, count, exclude_timestamps):
    # type: (List[Dict], float, float, List, List, List, str, int, List[int]) -> List[Dict]
    starts = _cue_index(cues)
    comment_buckets, comment_points = _comment_signal_map(comments, duration)
    candidates = _candidate_starts(cues, starts, duration, clip_duration, heatmap, comment_points, chapters)
    scored = []
    for start in candidates:
        end = min(duration if duration > 0 else start + clip_duration, start + clip_duration)
        if end - start < 3:
            continue
        m = _window_metrics(cues, starts, start, end, heatmap, comment_buckets, comment_points, chapters, duration)
        m["start"] = start
        m["end"] = end
        scored.append(m)
    scored.sort(key=lambda x: (1 if x["word_count"] > 0 else 0, x["quality"], x["heat_score"]), reverse=True)

    chosen = []
    min_gap = max(22.0, float(clip_duration) * 0.85)
    exclude_list = [int(x) for x in (exclude_timestamps or []) if int(x) >= 0]

    def usable(m, gap=min_gap, check_exclude=True):
        start = m["start"]
        if check_exclude and any(abs(start - int(ex)) < gap for ex in exclude_list):
            return False
        if any(abs(start - c["start"]) < gap for c in chosen):
            return False
        return True

    def _topic_similarity(a, b):
        wa = set(re.findall(r"[A-Za-z0-9']+", (a.get("text") or "").lower()))
        wb = set(re.findall(r"[A-Za-z0-9']+", (b.get("text") or "").lower()))
        if not wa or not wb:
            return 0.0
        return float(len(wa & wb)) / float(max(1, len(wa | wb)))

    # Pick diverse viral moments using quality minus topic-similarity penalty so clips don't repeat ideas
    pool = list(scored)
    while len(chosen) < count and pool:
        eligible = [m for m in pool if usable(m, min_gap, check_exclude=True)]
        if not eligible:
            break
        winner = max(
            eligible,
            key=lambda m: m["quality"] - 0.18 * max((_topic_similarity(m, c) for c in chosen), default=0.0)
        )
        chosen.append(winner)
        pool.remove(winner)
    # Tighter gap scan BEFORE ever relaxing exclude_list
    if len(chosen) < count:
        for m in scored:
            if len(chosen) >= count:
                break
            if usable(m, max(12.0, clip_duration * 0.6), check_exclude=True):
                chosen.append(m)
    # Only if the entire video has been clipped already, choose maximally distant moments
    if len(chosen) < count:
        remaining = [m for m in scored if not any(abs(m["start"] - c["start"]) < max(12.0, clip_duration * 0.6) for c in chosen)]
        if exclude_list:
            remaining.sort(
                key=lambda m: (min(abs(m["start"] - int(ex)) for ex in exclude_list), m["quality"]),
                reverse=True
            )
        for m in remaining:
            if len(chosen) >= count:
                break
            chosen.append(m)

    moments = []
    for idx, m in enumerate(chosen[:count]):
        summary = _summary_from_text(m.get("text", ""), video_title)
        why = _why_viral_from_metrics(m)
        if duration > 0:
            m["start"] = max(0.0, min(m["start"], max(0.0, duration - min(clip_duration, duration))))
            m["end"] = min(duration, m["start"] + clip_duration)
        reasons = []
        if m.get("heat_score", 0) >= 0.3:
            reasons.append("audience replay peak")
        if m.get("comment_score", 0) >= 0.2:
            reasons.append("viewer timestamp mentions")
        if m.get("emotion_hits", 0) >= 1:
            reasons.append("emotional speech")
        if m.get("hook_hits", 0) >= 1:
            reasons.append("curiosity hook")
        if not reasons:
            reasons.append("content-aware speech scoring")
        hook_title = _generate_viral_hook(m.get("text", ""), video_title)
        moments.append({
            "index": idx + 1,
            "start_sec": int(round(m["start"])),
            "offset_in_snippet": max(0.0, float(m["start"]) - 0.15),
            "reason": "AI content analysis: " + ", ".join(reasons),
            "hook_title": hook_title,
            "summary": summary,
            "why_viral": why,
            "viral_score": int(m.get("viral_score", 70)),
            "social_title": _generate_social_title(hook_title, summary),
            "end_sec": int(round(m["end"])),
            "transcript_text": _clean_caption_text(m.get("text", ""))[:700],
            "signals": {
                "heat": round(float(m.get("heat_score", 0)), 3),
                "comments": round(float(m.get("comment_score", 0)), 3),
                "emotion": int(m.get("emotion_hits", 0)),
                "hooks": int(m.get("hook_hits", 0)),
                "speech_coverage": round(float(m.get("coverage", 0)), 3),
                "words_per_sec": round(float(m.get("density", 0)), 2),
            },
        })
    return moments


def _metrics_for_start(cues, start, clip_duration, duration, heatmap, comments, chapters):
    # type: (List[Dict], float, float, float, List, List, List) -> Dict
    starts = _cue_index(cues)
    comment_buckets, comment_points = _comment_signal_map(comments, duration)
    end = min(duration if duration > 0 else start + clip_duration, start + clip_duration)
    return _window_metrics(cues, starts, start, end, heatmap, comment_buckets, comment_points, chapters, duration)


def _pick_multiple_timestamps(comments, heatmap, duration, count=1, video_title="", chapters=None, description="", exclude_timestamps=None, clip_duration=20):
    # type: (List, List, float, int, str, Optional[List], str, Optional[List[int]], float) -> List[Dict]
    """
    Select up to `count` non-overlapping viral moments while ensuring already clipped moments are NEVER repeated:
    1. Video creator chapters (named story highlights)
    2. Video description timestamps
    3. YouTube Most Replayed heatmap peaks
    4. Comment timestamps and audience cluster mentions
    5. Adaptive narrative curve + systematic uncovered scan (prevents repeating identical clips)
    """
    count = max(1, min(int(count), 5))
    chosen = []  # list of {"ts": int, "reason": str, "hook_title": str}
    exclude_list = [int(x) for x in (exclude_timestamps or []) if int(x) >= 0]
    min_gap = max(25, int(float(clip_duration or 20) * 0.85))

    def is_far_enough(target_ts, check_exclude=True):
        far_from_chosen = all(abs(target_ts - c["ts"]) >= min_gap for c in chosen)
        if not check_exclude:
            return far_from_chosen
        far_from_excluded = all(abs(target_ts - ex) >= min_gap for ex in exclude_list)
        return far_from_chosen and far_from_excluded

    # 1. Video creator chapters (highest quality narrative highlights)
    if chapters and isinstance(chapters, list):
        for ch in chapters:
            if not isinstance(ch, dict):
                continue
            ch_title = ch.get("title", "") or ""
            ch_start = int(ch.get("start_time", 0))
            low_t = ch_title.lower()
            # Ignore intro / outro / sponsor chapters
            if any(skip in low_t for skip in ["intro", "sponsor", "outro", "subscribe", "thanks for watching"]):
                continue
            if ch_start >= 0 and (duration <= 0 or ch_start < duration - 15) and is_far_enough(ch_start, check_exclude=True):
                hook = _clean_hook_title(ch_title)
                chosen.append({
                    "ts": ch_start,
                    "reason": "Story Chapter: %s" % (ch_title[:35] if ch_title else "Highlight"),
                    "hook_title": hook or "MUST WATCH MOMENT! 🔥"
                })
                if len(chosen) >= count:
                    break

    # 2. Timestamps in video description
    if description and len(chosen) < count:
        for line in description.splitlines():
            m = _TIME_RE.search(line)
            if m:
                hrs, mins, secs = m.groups()
                ts = int(secs) + int(mins) * 60 + (int(hrs) * 3600 if hrs else 0)
                if ts > 0 and (duration <= 0 or ts < duration - 15) and is_far_enough(ts, check_exclude=True):
                    desc_text = line.replace(m.group(0), "").strip(" -:—|[]()")
                    desc_hook = _clean_hook_title(desc_text)
                    chosen.append({
                        "ts": ts,
                        "reason": "Timestamped Highlight from description",
                        "hook_title": desc_hook or "WAIT FOR THIS! 😱🔥"
                    })
                    if len(chosen) >= count:
                        break

    # 3. From comments with timestamp mentions
    scores = {}
    for c in comments:
        if not isinstance(c, dict):
            continue
        text = c.get("text", "") or ""
        likes = c.get("like_count", 0) or 0
        for hrs, mins, secs in _TIME_RE.findall(text):
            ts = int(secs) + int(mins) * 60 + (int(hrs) * 3600 if hrs else 0)
            if ts <= 0 or (duration > 0 and ts > duration - 15):
                continue
            bucket = (ts // 15) * 15
            if bucket not in scores:
                scores[bucket] = {"score": 0, "samples": [], "best": ts}
            scores[bucket]["score"] += 5 + likes
            scores[bucket]["samples"].append((likes, text))

    if scores and len(chosen) < count:
        sorted_buckets = sorted(scores.values(), key=lambda x: x["score"], reverse=True)
        for bd in sorted_buckets:
            ts = bd["best"]
            if is_far_enough(ts, check_exclude=True):
                top_sample = max(bd["samples"], key=lambda x: x[0])
                top_lk, top_text = top_sample[0], top_sample[1]
                h, rem = divmod(ts, 3600)
                m, s = divmod(rem, 60)
                label = ("%02d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))
                hook = _clean_hook_title(top_text)
                chosen.append({
                    "ts": ts,
                    "reason": "Audience spike at %s (%d likes)" % (label, top_lk),
                    "hook_title": hook or "EVERYONE TALKING ABOUT THIS! 💬🔥"
                })
                if len(chosen) >= count:
                    break

    # 4. From heatmap (YouTube most replayed peaks)
    if heatmap and len(chosen) < count:
        valid = [x for x in heatmap if isinstance(x, dict)]
        sorted_heatmap = sorted(valid, key=lambda x: x.get("value", 0), reverse=True)
        for peak in sorted_heatmap:
            ts = int(peak.get("start_time", 0))
            if ts > 0 and (duration <= 0 or ts <= duration - 15) and is_far_enough(ts, check_exclude=True):
                m, s = divmod(ts, 60)
                chosen.append({
                    "ts": ts,
                    "reason": "'Most Replayed' peak at %02d:%02d" % (m, s),
                    "hook_title": "MOST REPLAYED SCENE! 🏆👑"
                })
                if len(chosen) >= count:
                    break

    # 5. Adaptive golden retention curve with dynamic rotation seed
    fallback_hooks = [
        "WAIT FOR IT! \U0001F631\U0001F525",
        "THE BEST PART! \U0001F602\U0001F480",
        "YOU WON'T BELIEVE THIS! \U0001F92F\U0001F440",
        "WATCH CLOSELY! \U0001F440\u2728",
        "INSANE MOMENT! \U0001F3AF\u26A1",
        "TOP 1% SCENE! \U0001F451\U0001F525",
        "BRO REALLY DID THIS! \U0001F62D\U0001F480"
    ]

    if duration > 45 and len(chosen) < count:
        # Golden retention ratios: story hook, core climax, twist, final reveal, build-up
        golden_ratios = [0.22, 0.48, 0.72, 0.35, 0.82, 0.15, 0.60, 0.30, 0.65, 0.85]
        # Rotate start based on existing excluded count and time bucket so re-clipping gives fresh viral scenes!
        try:
            import time
            seed_offset = (int(time.time() / 15) + len(exclude_list)) % len(golden_ratios)
        except Exception:
            seed_offset = len(exclude_list) % len(golden_ratios)
        rotated_ratios = golden_ratios[seed_offset:] + golden_ratios[:seed_offset]

        for ratio in rotated_ratios:
            if len(chosen) >= count:
                break
            ts = int(duration * ratio)
            ts = max(5, min(ts, int(duration) - 25))
            if is_far_enough(ts, check_exclude=True):
                m, s = divmod(ts, 60)
                h, m = divmod(m, 60)
                lbl = ("%02d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))
                chosen.append({
                    "ts": ts,
                    "reason": "AI Viral Highlight Window at %s" % lbl,
                    "hook_title": fallback_hooks[len(chosen) % len(fallback_hooks)]
                })

    # 6. Fill up to count guaranteed (first respecting exclude_list, then relaxing if entire video clipped)
    for check_ex in [True, False]:
        if len(chosen) >= count:
            break
        step_sec = 35
        curr_ts = 10 if not chosen else (chosen[-1]["ts"] + step_sec)
        max_attempts = 15
        attempts = 0
        while len(chosen) < count and attempts < max_attempts:
            attempts += 1
            if duration > 0 and curr_ts >= duration - 15:
                curr_ts = max(5, int(duration * 0.18))
            if is_far_enough(curr_ts, check_exclude=check_ex) or not chosen:
                m, s = divmod(curr_ts, 60)
                h, m = divmod(m, 60)
                lbl = ("%02d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))
                chosen.append({
                    "ts": curr_ts,
                    "reason": "Peak Retention Moment at %s" % lbl,
                    "hook_title": fallback_hooks[len(chosen) % len(fallback_hooks)]
                })
                if not is_far_enough(curr_ts, check_exclude=check_ex):
                    break
            curr_ts += step_sec

    # Build final list of moments
    moments = []
    base_title_clean = _clean_hook_title(video_title)
    for idx, c in enumerate(chosen[:count]):
        ts = c["ts"]
        offset = max(0.0, float(ts) - 8.0)
        h_title = c.get("hook_title", "")
        if not h_title:
            h_title = _generate_viral_hook("", video_title) if (base_title_clean and len(base_title_clean) <= 25) else fallback_hooks[idx % len(fallback_hooks)]
        reason = c["reason"]
        low_reason = reason.lower()
        if "chapter" in low_reason:
            score, why = 82, "High viral potential because it starts on a named story chapter with a clean narrative hook."
        elif "description" in low_reason:
            score, why = 77, "High viral potential because the creator marked this as a highlight with intentional payoff."
        elif "audience" in low_reason:
            score, why = 86, "High viral potential because viewers are actively calling out this exact timestamp in comments."
        elif "most replayed" in low_reason:
            score, why = 89, "High viral potential because it matches a most-replayed audience retention peak."
        else:
            score, why = 68, "High viral potential because it lands in a high-retention part of the video with clear standalone context."
        if video_title:
            summary = "Moment from \"%s\" at %s, selected from audience replay and engagement signals." % (
                video_title[:100], _fmt_ts(ts)
            )
        else:
            summary = "Highlight at %s selected from audience replay and engagement signals." % _fmt_ts(ts)
        moments.append({
            "index": idx + 1,
            "start_sec": ts,
            "offset_in_snippet": offset,
            "reason": reason,
            "hook_title": h_title,
            "summary": summary,
            "why_viral": why,
            "viral_score": score,
            "social_title": _generate_social_title(h_title, summary),
            "end_sec": int(ts + 20),
            "transcript_text": "",
            "signals": {},
        })

    return moments


def _pick_timestamp(comments, heatmap, duration):
    # type: (List, List, float) -> Tuple[int, str]
    moments = _pick_multiple_timestamps(comments, heatmap, duration, count=1)
    if moments:
        return moments[0]["start_sec"], moments[0]["reason"]
    fallback = int(duration * 0.25) if duration > 60 else 0
    return fallback, "Selected optimal engagement highlight window."


# ─────────────────────────────────────────────────────────────────────────────
# Step 3: Download
# ─────────────────────────────────────────────────────────────────────────────

# Format selector prioritizing True High-Definition H.264/MP4 streams (max 1080p Full HD -> 720p HD)
# Avoids crashing Android hardware decoders on 4K/AV1/HDR streams while preserving 1080p/720p sharpness
_FORMAT_PRIORITY = (
    "best[height<=1080][height>=720][vcodec^=avc1][ext=mp4]/"
    "best[height<=1080][height>=720][ext=mp4]/"
    "bestvideo[height<=1080][height>=720][vcodec^=avc1][ext=mp4]+bestaudio[ext=m4a]/"
    "bestvideo[height<=1080][height>=720][ext=mp4]+bestaudio[ext=m4a]/"
    "best[height<=1080][ext=mp4]/"
    "bestvideo[height<=1080][ext=mp4]+bestaudio[ext=m4a]/"
    "best[height>=720]/"
    "best[height>=480][ext=mp4]/"
    "best[ext=mp4]/"
    "best"
)


def _audio_lang_rank(fmt, audio_lang="original", orig_lang=""):
    # type: (Dict, str, str) -> int
    """
    Score an audio/combined stream against user's audio dubbing preference ('original', 'en', 'hi').
    - When video has both English & Hindi (e.g. YouTube auto-dubbed tracks), strictly picks user's choice.
    - When video has only ONE original language (no matching dubbing exists), gracefully ignores
      preference and picks the video's native original audio without failing.
    """
    pref = (audio_lang or "original").strip().lower()
    fmt_lang = str(fmt.get("language") or "").strip().lower()
    note = str(fmt.get("format_note") or "").strip().lower()
    orig = (orig_lang or "").strip().lower()

    is_orig = ("original" in note) or (bool(orig) and fmt_lang.startswith(orig.split("-")[0]))
    is_dub = ("dubbed" in note) or ("auto-dubbed" in note)

    if pref in ("en", "english"):
        if fmt_lang == "en" or fmt_lang.startswith("en-") or "english" in note:
            return 3 if is_orig else 2
        return 1 if is_orig else (-1 if is_dub else 0)

    if pref in ("hi", "hindi"):
        if fmt_lang == "hi" or fmt_lang.startswith("hi-") or "hindi" in note:
            return 3 if is_orig else 2
        return 1 if is_orig else (-1 if is_dub else 0)

    # 'original': never pick AI-dubbed audio over creator's native voice
    if "original" in note:
        return 3
    if orig and fmt_lang.startswith(orig.split("-")[0]) and not is_dub:
        return 2
    if is_dub:
        return -1
    if (fmt.get("language_preference") or 0) > 0:
        return 1
    return 0


def _formats_have_lang(formats, audio_lang="original", orig_lang=""):
    # type: (List[Dict], str, str) -> bool
    pref = (audio_lang or "original").strip().lower()
    if pref not in ("en", "english", "hi", "hindi"):
        return True
    target_prefix = "en" if pref in ("en", "english") else "hi"
    for fmt in formats or []:
        acodec = (fmt.get("acodec") or "none").lower()
        if acodec in ("none", ""):
            continue
        fl = str(fmt.get("language") or "").strip().lower()
        note = str(fmt.get("format_note") or "").strip().lower()
        if fl == target_prefix or fl.startswith(target_prefix + "-") or (
            target_prefix == "en" and "english" in note
        ) or (
            target_prefix == "hi" and "hindi" in note
        ):
            return True
    return False


def _pick_hd_split_formats(formats, target_height=1080, audio_lang="original", orig_lang=""):
    # type: (List[Dict], int, str, str) -> Tuple[Optional[Dict], Optional[Dict], Optional[Dict]]
    """
    Choose video + audio streams matched to selected quality (480p/720p/1080p) and audio_lang:
      - Respects target_height ceiling (480p/720p/1080p).
      - Respects audio_lang ('original', 'en', 'hi') when multiple dubbed tracks exist,
        and cleanly falls back to native original track when no dubbing exists.
    Returns (best_video_only, best_aac_audio_only, best_combined_single).
    """
    max_h = max(360, min(int(target_height or 1080), 1080))
    min_h = 360 if max_h <= 480 else (480 if max_h <= 720 else 720)
    v_cands = []
    a_cands = []
    combined_cands = []

    for fmt in formats or []:
        f_id = fmt.get("format_id")
        if not f_id:
            continue
        ext = (fmt.get("ext") or "").lower()
        proto = (fmt.get("protocol") or "").lower()
        vcodec = (fmt.get("vcodec") or "none").lower()
        acodec = (fmt.get("acodec") or "none").lower()
        height = int(fmt.get("height") or 0)
        tbr = float(fmt.get("tbr") or fmt.get("vbr") or fmt.get("abr") or 0.0)
        fps = float(fmt.get("fps") or 0.0)

        has_video = vcodec not in ("none", "", "images")
        has_audio = acodec not in ("none", "")
        lang_rank = _audio_lang_rank(fmt, audio_lang=audio_lang, orig_lang=orig_lang) if has_audio else 0

        # Combined single-file or muxed HLS stream within selected resolution range
        if has_video and has_audio and min_h <= height <= max_h:
            is_avc = 1 if vcodec.startswith("avc1") else 0
            is_mp4_like = 1 if (ext == "mp4" or "m3u8" in proto) else 0
            is_exact = 1 if height == max_h else 0
            combined_cands.append((lang_rank, is_exact, is_avc, is_mp4_like, height, fps, tbr, fmt))
            continue

        # Video-only track matching target resolution (strongly prefer avc1 H.264 MP4)
        if has_video and not has_audio and min_h <= height <= max_h:
            if vcodec.startswith("av01"):
                codec_rank = 1
            elif vcodec.startswith("avc1"):
                codec_rank = 3
            elif ext == "mp4":
                codec_rank = 2
            else:
                codec_rank = 0
            if ext != "mp4" and codec_rank < 3:
                continue
            is_exact = 1 if height == max_h else 0
            is_direct = 1 if "m3u8" not in proto else 0
            v_cands.append((is_direct, codec_rank, is_exact, height, fps, tbr, fmt))

        # Audio-only AAC/M4A track compatible with Android MediaMuxer(MPEG_4)
        if has_audio and not has_video:
            is_aac = 1 if (acodec.startswith("mp4a") or ext == "m4a") else 0
            if not is_aac:
                continue
            is_direct_a = 1 if "m3u8" not in proto else 0
            a_cands.append((lang_rank, is_direct_a, is_aac, float(fmt.get("abr") or tbr), fmt))

    v_cands.sort(key=lambda x: (x[0], x[1], x[2], x[3], x[4], x[5]), reverse=True)
    a_cands.sort(key=lambda x: (x[0], x[1], x[2], x[3]), reverse=True)
    combined_cands.sort(key=lambda x: (x[0], x[1], x[2], x[3], x[4], x[5], x[6]), reverse=True)

    return (
        v_cands[0][-1] if v_cands else None,
        a_cands[0][-1] if a_cands else None,
        combined_cands[0][-1] if combined_cands else None,
    )


def _parallel_http_download(f_url, out_path, ua=_MOBILE_UA, total_size=0):
    # type: (str, str, str, int) -> bool
    """
    Memory-safe multi-threaded HTTP Range downloader (4 parallel workers x 1 MB chunks).
    Writes each chunk directly to disk at its byte offset under a lock so RAM never grows
    even on large streams (prevents Android LMK/OOM process kills).
    """
    try:
        from live_stream_engine import _SSL_CTX
    except Exception:
        _SSL_CTX = None

    def _open(req):
        if _SSL_CTX is not None:
            return urllib.request.urlopen(req, timeout=30, context=_SSL_CTX)
        return urllib.request.urlopen(req, timeout=30)

    try:
        if total_size <= 0:
            try:
                probe_req = urllib.request.Request(
                    f_url, headers={"User-Agent": ua, "Range": "bytes=0-0"}
                )
                with _open(probe_req) as resp:
                    cr = resp.headers.get("Content-Range", "")
                    m_tot = re.search(r'/(\d+)$', cr)
                    if m_tot:
                        total_size = int(m_tot.group(1))
                    elif resp.headers.get("Content-Length"):
                        total_size = int(resp.headers.get("Content-Length"))
            except Exception:
                total_size = 0

        # Small files (< 2 MB) or unknown total length: single crisp stream straight to disk
        if total_size <= 2_000_000:
            req = urllib.request.Request(f_url, headers={"User-Agent": ua})
            with _open(req) as resp, open(out_path, "wb") as out_f:
                while True:
                    buf = resp.read(262_144)
                    if not buf:
                        break
                    out_f.write(buf)
            return os.path.isfile(out_path) and os.path.getsize(out_path) > 10_000

        chunk_sz = 1_048_576  # 1 MB per chunk, written straight to disk
        ranges = []
        pos = 0
        while pos < total_size:
            end = min(pos + chunk_sz - 1, total_size - 1)
            ranges.append((pos, end))
            pos = end + 1

        write_lock = threading.Lock()
        with open(out_path, "w+b") as out_f:
            out_f.truncate(total_size)

            def _fetch_and_write(item):
                start_b, end_b = item
                expected = end_b - start_b + 1
                for _ in range(3):
                    try:
                        c_req = urllib.request.Request(
                            f_url,
                            headers={"User-Agent": ua, "Range": "bytes=%d-%d" % (start_b, end_b)}
                        )
                        with _open(c_req) as r:
                            data = r.read()
                        if data and len(data) == expected:
                            with write_lock:
                                out_f.seek(start_b)
                                out_f.write(data)
                            return True
                    except Exception:
                        continue
                return False

            with ThreadPoolExecutor(max_workers=4) as pool:
                ok_flags = list(pool.map(_fetch_and_write, ranges))

        if not all(ok_flags):
            return False

        return os.path.isfile(out_path) and os.path.getsize(out_path) >= int(total_size * 0.98)
    except Exception as e:
        print("[ClipperEngine] Parallel HTTP download skipped:", e)
        return False


def _parse_vod_hls_segments(playlist_url, ua, target_height=1080):
    # type: (str, str, int) -> Tuple[Optional[Tuple[str, Optional[Tuple[int, int]]]], List[Tuple[float, float, str, Optional[Tuple[int, int]]]], str]
    """
    Fetch an HLS playlist (resolving master playlist if needed) and return
    (init_map_spec_or_None, [(start_s, end_s, seg_url, byte_range_or_None), ...], actual_playlist_url).
    """
    try:
        from live_stream_engine import _SSL_CTX
    except Exception:
        _SSL_CTX = None

    def _read_text(u):
        req = urllib.request.Request(u, headers={"User-Agent": ua})
        rsp = urllib.request.urlopen(req, timeout=15, context=_SSL_CTX) if _SSL_CTX else urllib.request.urlopen(req, timeout=15)
        with rsp as r:
            return r.read().decode("utf-8", errors="replace")

    text = _read_text(playlist_url)
    lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
    base_url = playlist_url

    # Resolve master playlist if needed
    if any(ln.startswith("#EXT-X-STREAM-INF") for ln in lines):
        max_h = max(360, min(int(target_height or 1080), 1080))
        min_h = 360 if max_h <= 480 else (480 if max_h <= 720 else 720)
        streams = []
        for idx, ln in enumerate(lines):
            if ln.startswith("#EXT-X-STREAM-INF") and idx + 1 < len(lines) and not lines[idx + 1].startswith("#"):
                m_res = re.search(r'RESOLUTION=\d+x(\d+)', ln)
                h = int(m_res.group(1)) if m_res else max_h
                in_rng = 1 if (min_h <= h <= max_h) else (0 if h <= max_h else -1)
                exact = 1 if h == max_h else 0
                sub_url = urllib.parse.urljoin(base_url, lines[idx + 1])
                streams.append((in_rng, exact, min(h, max_h), sub_url))
        if not streams:
            return None, [], base_url
        streams.sort(key=lambda x: (x[0], x[1], x[2]), reverse=True)
        base_url = streams[0][3]
        text = _read_text(base_url)
        lines = [ln.strip() for ln in text.splitlines() if ln.strip()]

    init_spec = None
    segs = []
    cum_t = 0.0
    cur_dur = 5.0
    next_byterange = None
    last_end_offset = 0

    for ln in lines:
        if ln.startswith("#EXT-X-MAP:"):
            m_uri = re.search(r'URI="([^"]+)"', ln)
            if m_uri:
                m_url = urllib.parse.urljoin(base_url, m_uri.group(1))
                m_br = None
                br_match = re.search(r'BYTERANGE="(\d+)(?:@(\d+))?"', ln)
                if br_match:
                    length = int(br_match.group(1))
                    offset = int(br_match.group(2)) if br_match.group(2) else 0
                    m_br = (offset, offset + length - 1)
                init_spec = (m_url, m_br)
        elif ln.startswith("#EXT-X-BYTERANGE:"):
            br_str = ln.split(":", 1)[1].strip()
            parts = br_str.split("@")
            try:
                length = int(parts[0])
                offset = int(parts[1]) if len(parts) > 1 and parts[1].strip() else last_end_offset
                next_byterange = (offset, offset + length - 1)
                last_end_offset = offset + length
            except Exception:
                next_byterange = None
        elif ln.startswith("#EXTINF:"):
            try:
                cur_dur = float(ln.split(":", 1)[1].split(",")[0].strip())
            except Exception:
                cur_dur = 5.0
        elif not ln.startswith("#"):
            seg_u = urllib.parse.urljoin(base_url, ln)
            segs.append((cum_t, cum_t + cur_dur, seg_u, next_byterange))
            cum_t += cur_dur
            next_byterange = None
    return init_spec, segs, base_url


def _read_ts_first_pts(ts_path):
    # type: (str) -> Optional[float]
    """Read the first PES PTS timestamp (in seconds) from an MPEG-TS (.ts) file."""
    try:
        with open(ts_path, "rb") as f:
            data = f.read(300_000)
        n = len(data)
        pos = data.find(b"\x47")
        while 0 <= pos <= n - 188:
            if data[pos] != 0x47:
                nxt = data.find(b"\x47", pos + 1)
                if nxt < 0:
                    break
                pos = nxt
                continue
            pkt = data[pos:pos + 188]
            pos += 188
            pusi = (pkt[1] >> 6) & 1
            afc = (pkt[3] >> 4) & 0x3
            if not pusi or afc in (0, 2):
                continue
            off = 4
            if afc == 3:
                if off >= 188:
                    continue
                off += 1 + pkt[off]
            if off + 14 > 188:
                continue
            if pkt[off] == 0 and pkt[off + 1] == 0 and pkt[off + 2] == 1:
                pts_flags = (pkt[off + 7] >> 6) & 0x3
                if (pts_flags & 0x2) and off + 14 <= 188:
                    p0, p1, p2, p3, p4 = pkt[off + 9:off + 14]
                    pts = (
                        ((p0 & 0x0E) << 29)
                        | (p1 << 22)
                        | ((p2 & 0xFE) << 14)
                        | (p3 << 7)
                        | ((p4 & 0xFE) >> 1)
                    )
                    return pts / 90000.0
    except Exception:
        pass
    return None


def _read_mp4_first_tfdt_sec(mp4_path):
    # type: (str) -> Optional[float]
    """Read real mdhd timescale + first moof/traf/tfdt media decode time (in seconds) from fMP4."""
    try:
        with open(mp4_path, "rb") as f:
            head = f.read(1_048_576)
        n = len(head)

        def _iter_boxes(buf, start, end):
            p = start
            while p + 8 <= end:
                sz, btype = struct.unpack(">I4s", buf[p:p + 8])
                hlen = 8
                if sz == 1:
                    if p + 16 > end:
                        break
                    sz = struct.unpack(">Q", buf[p + 8:p + 16])[0]
                    hlen = 16
                elif sz == 0:
                    sz = end - p
                if sz < hlen or p + sz > end:
                    break
                yield btype, p + hlen, p + sz
                p += sz

        timescale = 0
        tfdt_ticks = None
        for btype, cstart, cend in _iter_boxes(head, 0, n):
            if btype == b"moov":
                for mt, ms, me in _iter_boxes(head, cstart, cend):
                    if mt == b"trak":
                        for tt, ts_, te in _iter_boxes(head, ms, me):
                            if tt == b"mdia":
                                for mdt, mds, mde in _iter_boxes(head, ts_, te):
                                    if mdt == b"mdhd" and mds + 24 <= mde:
                                        ver = head[mds]
                                        ts_off = mds + (20 if ver == 1 else 12)
                                        if ts_off + 4 <= mde:
                                            val = struct.unpack(">I", head[ts_off:ts_off + 4])[0]
                                            if val > 0:
                                                timescale = val
            elif btype == b"moof" and tfdt_ticks is None:
                for ft, fs, fe in _iter_boxes(head, cstart, cend):
                    if ft == b"traf":
                        for rt, rs, re_ in _iter_boxes(head, fs, fe):
                            if rt == b"tfdt" and rs + 8 <= re_:
                                ver = head[rs]
                                if ver == 1 and rs + 12 <= re_:
                                    tfdt_ticks = struct.unpack(">Q", head[rs + 4:rs + 12])[0]
                                elif ver == 0 and rs + 8 <= re_:
                                    tfdt_ticks = struct.unpack(">I", head[rs + 4:rs + 8])[0]
                                break
                if tfdt_ticks is not None:
                    break
        if timescale > 0 and tfdt_ticks is not None:
            return tfdt_ticks / float(timescale)
    except Exception:
        pass
    return None


def _read_media_start_pts_sec(path):
    # type: (str) -> Optional[float]
    if not path or not os.path.isfile(path):
        return None
    if path.lower().endswith(".ts"):
        return _read_ts_first_pts(path)
    return _read_mp4_first_tfdt_sec(path)


def _download_vod_hls_windows(formats, moments, clip_duration, output_dir, target_height=1080, audio_lang="original", orig_lang=""):
    # type: (List[Dict], List[Dict], float, str, int, str, str) -> bool
    """
    Stream-grade speed & quality-matched download for Normal Videos:
    Downloads ONLY HLS segments overlapping each chosen moment window at target_height (480/720/1080),
    honoring user audio dubbing preference ('original', 'en', 'hi') when multiple tracks exist.
    """
    if not formats or not moments:
        return False
    try:
        from live_stream_engine import _SSL_CTX, _IOS_UA
    except Exception:
        _SSL_CTX = None

    max_h = max(360, min(int(target_height or 1080), 1080))
    min_h = 360 if max_h <= 480 else (480 if max_h <= 720 else 720)
    hls_videos = []
    hls_audios = []
    for fmt in formats:
        proto = (fmt.get("protocol") or "").lower()
        f_url = fmt.get("url") or ""
        if "m3u8" not in proto and ".m3u8" not in f_url:
            continue
        vcodec = (fmt.get("vcodec") or "none").lower()
        acodec = (fmt.get("acodec") or "none").lower()
        ua = (fmt.get("http_headers") or {}).get("User-Agent") or _IOS_UA
        if vcodec != "none":
            h = int(fmt.get("height") or 0)
            in_rng = 1 if (min_h <= h <= max_h) else (0 if h == 0 else -1)
            if in_rng < 0:
                continue
            is_avc = 1 if vcodec.startswith("avc1") else 0
            is_exact = 1 if h == max_h else 0
            has_a = 1 if acodec not in ("none", "") else 0
            lang_rank = _audio_lang_rank(fmt, audio_lang=audio_lang, orig_lang=orig_lang) if has_a else 0
            tbr = float(fmt.get("tbr") or fmt.get("vbr") or 0.0)
            hls_videos.append((in_rng, is_avc, is_exact, h, lang_rank if has_a else 0, has_a, tbr, f_url, ua, has_a))
        elif acodec not in ("none", ""):
            is_aac = 1 if (acodec.startswith("mp4a") or (fmt.get("ext") or "").lower() in ("m4a", "mp4")) else 0
            abr = float(fmt.get("abr") or fmt.get("tbr") or 0.0)
            lang_rank = _audio_lang_rank(fmt, audio_lang=audio_lang, orig_lang=orig_lang)
            if is_aac:
                hls_audios.append((lang_rank, is_aac, abr, f_url, ua))

    if not hls_videos:
        return False

    # If separate audio HLS tracks exist, prefer clean video-only + language-matched audio over mismatched muxed audio
    has_preferred_sep_audio = bool(hls_audios) and max(a[0] for a in hls_audios) >= 2
    hls_videos.sort(key=lambda x: (x[0], x[1], x[2], x[3], 0 if has_preferred_sep_audio else x[4], x[5], x[6]), reverse=True)
    _, _, _, chosen_h, _, _, _, v_m3u8_url, v_ua, v_has_audio = hls_videos[0]
    a_m3u8_url, a_ua = (None, v_ua)
    if (not v_has_audio or has_preferred_sep_audio) and hls_audios:
        hls_audios.sort(key=lambda x: (x[0], x[1], x[2]), reverse=True)
        a_m3u8_url, a_ua = hls_audios[0][3], hls_audios[0][4]
        v_has_audio = 0

    # Parse playlists once
    try:
        v_init_spec, v_segs, _ = _parse_vod_hls_segments(v_m3u8_url, v_ua, target_height=target_height)
    except Exception:
        return False
    if not v_segs:
        return False

    a_init_spec, a_segs = (None, [])
    if a_m3u8_url:
        try:
            a_init_spec, a_segs, _ = _parse_vod_hls_segments(a_m3u8_url, a_ua, target_height=target_height)
        except Exception:
            a_init_spec, a_segs = (None, [])
    if not v_has_audio and not a_segs:
        return False

    def _fetch_bytes(u, user_agent, byte_range=None):
        headers = {"User-Agent": user_agent}
        if byte_range is not None:
            headers["Range"] = "bytes=%d-%d" % (byte_range[0], byte_range[1])
        for _ in range(3):
            try:
                rq = urllib.request.Request(u, headers=headers)
                rsp = urllib.request.urlopen(rq, timeout=20, context=_SSL_CTX) if _SSL_CTX else urllib.request.urlopen(rq, timeout=20)
                with rsp as rr:
                    d = rr.read()
                if d:
                    return d
            except Exception:
                continue
        return None

    v_init_bytes = _fetch_bytes(v_init_spec[0], v_ua, v_init_spec[1]) if v_init_spec else None
    a_init_bytes = _fetch_bytes(a_init_spec[0], a_ua, a_init_spec[1]) if (a_init_spec and a_segs) else None
    v_ext = ".mp4" if v_init_spec else ".ts"
    a_ext = ".m4a" if a_init_spec else ".ts"

    # Collect ONLY the segments covering each chosen moment window
    for idx, m in enumerate(moments):
        st = max(0.0, float(m.get("start_sec", 0) or 0.0))
        win_start = max(0.0, st - 2.0)
        win_end = st + float(clip_duration) + 3.0

        sel_v = [(s, e, u, br) for (s, e, u, br) in v_segs if e >= win_start and s <= win_end]
        if not sel_v:
            sel_v = [v_segs[min(len(v_segs) - 1, max(0, int(st / 5.0)))]]

        actual_start = sel_v[0][0]
        actual_end = sel_v[-1][1]

        with ThreadPoolExecutor(max_workers=4) as pool:
            v_chunks = list(pool.map(lambda item: _fetch_bytes(item[2], v_ua, item[3]), sel_v))
        if any(c is None for c in v_chunks):
            return False

        v_out = os.path.join(output_dir, "win_v_%d%s" % (idx + 1, v_ext))
        with open(v_out, "wb") as fv:
            if v_init_bytes:
                fv.write(v_init_bytes)
            for c in v_chunks:
                fv.write(c)
        del v_chunks
        if os.path.getsize(v_out) < 40_000:
            return False

        a_out = ""
        v_trim_ms = 0
        a_trim_ms = 0
        if not v_has_audio and a_segs:
            def _fetch_audio_window(win_s, win_e):
                sel = [(s, e, u, br) for (s, e, u, br) in a_segs if e >= max(0.0, win_s - 1.0) and s <= win_e + 1.0]
                if not sel:
                    sel = [a_segs[min(len(a_segs) - 1, max(0, int(win_s / 5.0)))]]
                with ThreadPoolExecutor(max_workers=4) as pool:
                    chunks = list(pool.map(lambda item: _fetch_bytes(item[2], a_ua, item[3]), sel))
                if any(c is None for c in chunks):
                    return None, None
                out_p = os.path.join(output_dir, "win_a_%d%s" % (idx + 1, a_ext))
                with open(out_p, "wb") as fa:
                    if a_init_bytes:
                        fa.write(a_init_bytes)
                    for c in chunks:
                        fa.write(c)
                del chunks
                if os.path.getsize(out_p) < 5_000:
                    return None, None
                return out_p, sel

            a_out_res, sel_a = _fetch_audio_window(actual_start, actual_end)
            if not a_out_res:
                return False
            a_out = a_out_res

            # Verify true container PTS so #EXTINF playlist drift NEVER causes lip-sync delay
            v_pts0 = _read_media_start_pts_sec(v_out)
            a_pts0 = _read_media_start_pts_sec(a_out)
            if v_pts0 is not None and a_pts0 is not None:
                drift_sec = v_pts0 - a_pts0
                # If audio playlist drifted > 1.2s ahead or > 0.1s behind video container PTS, re-fetch aligned audio window
                if drift_sec < -0.05 or drift_sec > 2.5:
                    a_playlist_error = sel_a[0][0] - a_pts0
                    corrected_v_start = max(0.0, v_pts0 + a_playlist_error)
                    corrected_v_end = corrected_v_start + (actual_end - actual_start)
                    a_out_res2, _sel_a2 = _fetch_audio_window(corrected_v_start, corrected_v_end)
                    if a_out_res2:
                        a_out = a_out_res2
                        a_pts0 = _read_media_start_pts_sec(a_out)

                if a_pts0 is not None and abs(v_pts0 - a_pts0) < 15.0:
                    delta_ms = int(round((v_pts0 - a_pts0) * 1000.0))
                    if delta_ms > 20:
                        a_trim_ms = delta_ms
                    elif delta_ms < -20:
                        v_trim_ms = -delta_ms

        m["window_video_path"] = v_out
        m["window_audio_path"] = a_out
        m["video_trim_start_ms"] = v_trim_ms
        m["audio_trim_start_ms"] = a_trim_ms
        m["offset_in_snippet"] = max(0.0, st - (actual_start + v_trim_ms / 1000.0))

    print("[ClipperEngine] Windowed HLS (%sp) downloaded %d exact clip window(s)!" % (chosen_h, len(moments)))
    return True


def _fetch_dash_sidx_table(f_url, ua):
    # type: (str, str) -> Optional[Tuple[bytes, List[Tuple[float, float, int, int]]]]
    """
    Download ONLY the first ~256 KB (up to sidx end) of a YouTube DASH MP4/M4A stream,
    parse ISO-BMFF ftyp+moov init bytes + sidx SegmentIndex table, and return
    (init_bytes_ftyp_moov, [(t_start, t_end, byte_start, byte_end), ...]).
    Uses ~256 KB regardless of whether the video is 5 minutes or 3 hours long!
    """
    try:
        from live_stream_engine import _SSL_CTX
    except Exception:
        _SSL_CTX = None

    def _read_range(start_b, end_b):
        req = urllib.request.Request(
            f_url, headers={"User-Agent": ua, "Range": "bytes=%d-%d" % (start_b, end_b)}
        )
        rsp = urllib.request.urlopen(req, timeout=16, context=_SSL_CTX) if _SSL_CTX else urllib.request.urlopen(req, timeout=16)
        with rsp as r:
            return r.read()

    try:
        buf = bytearray(_read_range(0, 262_143))
        if len(buf) < 32:
            return None

        pos = 0
        init_end = 0
        while pos + 8 <= len(buf):
            sz, btype = struct.unpack(">I4s", buf[pos:pos + 8])
            hdr_len = 8
            if sz == 1:
                if pos + 16 > len(buf):
                    break
                sz = struct.unpack(">Q", buf[pos + 8:pos + 16])[0]
                hdr_len = 16
            elif sz == 0:
                break
            if sz < hdr_len:
                break
            box_end = pos + sz

            if btype in (b"ftyp", b"moov", b"free", b"skip"):
                if btype == b"moov":
                    init_end = box_end
            elif btype == b"sidx":
                # Ensure full sidx box (a 3-hour stream sidx is ~26 KB, safely <= 1 MB)
                if box_end > len(buf):
                    if box_end > 2_097_152:
                        return None
                    extra = _read_range(len(buf), box_end - 1)
                    if not extra:
                        return None
                    buf.extend(extra)
                if init_end <= 0 or box_end > len(buf):
                    return None

                p = pos + hdr_len
                if p + 12 > box_end:
                    return None
                ver = buf[p]
                timescale = struct.unpack(">I", buf[p + 8:p + 12])[0]
                if timescale <= 0:
                    return None
                if ver == 0:
                    if p + 24 > box_end:
                        return None
                    ept, first_off = struct.unpack(">II", buf[p + 12:p + 20])
                    ref_pos = p + 20
                else:
                    if p + 32 > box_end:
                        return None
                    ept, first_off = struct.unpack(">QQ", buf[p + 12:p + 28])
                    ref_pos = p + 28

                ref_count = struct.unpack(">H", buf[ref_pos + 2:ref_pos + 4])[0]
                entries_start = ref_pos + 4
                if ref_count <= 0 or entries_start + ref_count * 12 > box_end:
                    return None

                segs = []
                cur_byte = box_end + first_off
                cum_ticks = ept
                for i in range(ref_count):
                    e_off = entries_start + i * 12
                    w0, sub_dur, _w2 = struct.unpack(">III", buf[e_off:e_off + 12])
                    ref_type = (w0 >> 31) & 1
                    ref_size = w0 & 0x7FFFFFFF
                    t_start = cum_ticks / float(timescale)
                    t_end = (cum_ticks + sub_dur) / float(timescale)
                    if ref_type == 0 and ref_size > 0:
                        segs.append((t_start, t_end, cur_byte, cur_byte + ref_size - 1))
                    cur_byte += ref_size
                    cum_ticks += sub_dur

                if not segs:
                    return None
                # Validate first 8 bytes of chosen offset range isn't bogus
                return (bytes(buf[:init_end]), segs)
            elif btype == b"moof":
                # Reached media fragments without sidx -> non-indexed stream
                return None

            pos = box_end
        return None
    except Exception as e:
        print("[ClipperEngine] DASH sidx probe skipped:", str(e)[:100])
        return None


def _stream_range_with_init(f_url, ua, init_bytes, byte_start, byte_end, out_path):
    # type: (str, str, bytes, int, int, str) -> bool
    """Stream ONLY [byte_start..byte_end] straight to out_path prefixed by init_bytes (low RAM)."""
    try:
        from live_stream_engine import _SSL_CTX
    except Exception:
        _SSL_CTX = None

    expected = byte_end - byte_start + 1
    if expected <= 0 or expected > 90_000_000:
        return False

    for _ in range(3):
        try:
            req = urllib.request.Request(
                f_url, headers={"User-Agent": ua, "Range": "bytes=%d-%d" % (byte_start, byte_end)}
            )
            rsp = urllib.request.urlopen(req, timeout=25, context=_SSL_CTX) if _SSL_CTX else urllib.request.urlopen(req, timeout=25)
            written = 0
            with rsp as r, open(out_path, "wb") as out_f:
                out_f.write(init_bytes)
                while True:
                    chunk = r.read(131_072)
                    if not chunk:
                        break
                    out_f.write(chunk)
                    written += len(chunk)
            if written >= int(expected * 0.98):
                return True
        except Exception:
            continue
    return False


def _download_vod_dash_sidx_windows(formats, moments, clip_duration, output_dir, target_height=1080, audio_lang="original", orig_lang=""):
    # type: (List[Dict], List[Dict], float, str, int, str, str) -> bool
    """
    Zero-waste DASH fMP4 windowed downloader:
    Reads ONLY ~256 KB sidx header from 480p/720p/1080p avc1 + m4a streams and fetches ONLY
    the exact moof+mdat byte ranges for the chosen 1-5 clip windows (a few MB total even for 3h VODs).
    """
    if not formats or not moments:
        return False

    v_fmt, a_fmt, _ = _pick_hd_split_formats(formats, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang)
    if not v_fmt or not a_fmt:
        return False

    v_proto = (v_fmt.get("protocol") or "").lower()
    a_proto = (a_fmt.get("protocol") or "").lower()
    v_url = v_fmt.get("url") or ""
    a_url = a_fmt.get("url") or ""
    if not v_url.startswith("http") or not a_url.startswith("http"):
        return False
    if "m3u8" in v_proto or "m3u8" in a_proto:
        return False

    v_ua = (v_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA
    a_ua = (a_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA

    with ThreadPoolExecutor(max_workers=2) as pool:
        f_v = pool.submit(_fetch_dash_sidx_table, v_url, v_ua)
        f_a = pool.submit(_fetch_dash_sidx_table, a_url, a_ua)
        v_idx = f_v.result()
        a_idx = f_a.result()

    if not v_idx or not a_idx:
        return False

    v_init_bytes, v_segs = v_idx
    a_init_bytes, a_segs = a_idx

    for idx, m in enumerate(moments):
        st = max(0.0, float(m.get("start_sec", 0) or 0.0))
        win_start = max(0.0, st - 2.0)
        win_end = st + float(clip_duration) + 3.0

        sel_v = [seg for seg in v_segs if seg[1] >= win_start and seg[0] <= win_end]
        if not sel_v:
            # Find nearest segment to st
            sel_v = [min(v_segs, key=lambda seg: abs(seg[0] - st))]

        actual_start = sel_v[0][0]
        actual_end = sel_v[-1][1]
        v_b_start = sel_v[0][2]
        v_b_end = sel_v[-1][3]

        # Bracket audio -1.2s before video so audio ALWAYS covers or leads video start (never starts late!)
        sel_a = [seg for seg in a_segs if seg[1] >= max(0.0, actual_start - 1.2) and seg[0] <= actual_end + 1.2]
        if not sel_a:
            sel_a = [min(a_segs, key=lambda seg: abs(seg[0] - st))]
        a_b_start = sel_a[0][2]
        a_b_end = sel_a[-1][3]

        v_out = os.path.join(output_dir, "win_v_%d.mp4" % (idx + 1))
        a_out = os.path.join(output_dir, "win_a_%d.m4a" % (idx + 1))

        with ThreadPoolExecutor(max_workers=2) as dl_pool:
            fv = dl_pool.submit(_stream_range_with_init, v_url, v_ua, v_init_bytes, v_b_start, v_b_end, v_out)
            fa = dl_pool.submit(_stream_range_with_init, a_url, a_ua, a_init_bytes, a_b_start, a_b_end, a_out)
            ok = bool(fv.result() and fa.result())

        if not ok or os.path.getsize(v_out) < 30_000 or os.path.getsize(a_out) < 5_000:
            for p in (v_out, a_out):
                if os.path.exists(p):
                    try:
                        os.remove(p)
                    except Exception:
                        pass
            return False

        v_tfdt = _read_media_start_pts_sec(v_out)
        a_tfdt = _read_media_start_pts_sec(a_out)
        v_trim_ms = 0
        a_trim_ms = 0
        if v_tfdt is not None and a_tfdt is not None and abs(v_tfdt - a_tfdt) < 15.0:
            delta_ms = int(round((v_tfdt - a_tfdt) * 1000.0))
            if delta_ms > 20:
                a_trim_ms = delta_ms
            elif delta_ms < -20:
                v_trim_ms = -delta_ms
        elif sel_a:
            delta_ms = int(round((actual_start - sel_a[0][0]) * 1000.0))
            if delta_ms > 20:
                a_trim_ms = delta_ms
            elif delta_ms < -20:
                v_trim_ms = -delta_ms

        m["window_video_path"] = v_out
        m["window_audio_path"] = a_out
        m["video_trim_start_ms"] = v_trim_ms
        m["audio_trim_start_ms"] = a_trim_ms
        m["offset_in_snippet"] = max(0.0, st - (actual_start + v_trim_ms / 1000.0))

    print("[ClipperEngine] Windowed DASH sidx (%sp) downloaded %d exact clip window(s)!" % (
        v_fmt.get("height") or target_height, len(moments)
    ))
    return True


def _pick_remote_window_specs(formats, target_height=1080, audio_lang="original", orig_lang=""):
    # type: (List[Dict], int, str, str) -> Optional[Dict]
    """Return remote HTTPS URLs for Kotlin MediaExtractor HTTP-Range seeking when neither HLS nor sidx exists."""
    v_fmt, a_fmt, comb_fmt = _pick_hd_split_formats(formats, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang)
    if v_fmt and a_fmt:
        vu = v_fmt.get("url") or ""
        au = a_fmt.get("url") or ""
        if vu.startswith("http") and au.startswith("http") and "m3u8" not in (v_fmt.get("protocol") or "").lower():
            return {
                "video_url": vu,
                "audio_url": au,
                "combined_url": "",
                "video_ua": (v_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA,
                "audio_ua": (a_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA,
                "combined_ua": _MOBILE_UA,
            }
    if comb_fmt:
        cu = comb_fmt.get("url") or ""
        if cu.startswith("http") and "m3u8" not in (comb_fmt.get("protocol") or "").lower():
            return {
                "video_url": "",
                "audio_url": "",
                "combined_url": cu,
                "video_ua": _MOBILE_UA,
                "audio_ua": _MOBILE_UA,
                "combined_ua": (comb_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA,
            }
    return None


def _download_video(url, out_path, initial_info=None, moments=None, clip_duration=20.0, force_windowed=False, target_height=1080, audio_lang="original", orig_lang=""):
    # type: (str, str, Optional[Dict], Optional[List[Dict]], float, bool, int, str, str) -> Tuple[Optional[str], str, str, bool, Optional[Dict]]
    """
    Download video matched to selected target_height (480p/720p/1080p) and audio_lang ('original'/'en'/'hi')
    WITHOUT downloading 3h full files.
    """
    errors = []
    out_dir = os.path.dirname(out_path)
    vpart_path = out_path + ".vpart.mp4"
    apart_path = out_path + ".apart.m4a"
    orig_lang = orig_lang or str((initial_info or {}).get("language") or "")

    def _cleanup_parts():
        for p in (vpart_path, apart_path):
            if os.path.exists(p):
                try:
                    os.remove(p)
                except Exception:
                    pass

    def _cleanup_window_partials():
        for fn in os.listdir(out_dir):
            if fn.startswith("win_v_") or fn.startswith("win_a_"):
                try:
                    os.remove(os.path.join(out_dir, fn))
                except Exception:
                    pass

    # Step 0A & 0B: Windowed HLS + Windowed DASH sidx downloads (ONLY chosen clip windows)
    extracted_cache = []
    initial_has_pref = bool(
        initial_info and initial_info.get("formats") and
        _formats_have_lang(initial_info.get("formats") or [], audio_lang=audio_lang, orig_lang=orig_lang)
    )
    if initial_info and initial_info.get("formats"):
        extracted_cache.append((["cached"], initial_info))

    # If user picked Hindi or English audio dub preference & initial_info didn't expose that language yet,
    # enrich via InnerTube/iOS multi-language track discovery cleanly before falling back to initial_info.
    if audio_lang in ("en", "hi") and not initial_has_pref:
        vid_id = _extract_video_id(url)
        direct_multi = _direct_innertube_player(vid_id) if vid_id else None
        if direct_multi and direct_multi.get("formats") and _formats_have_lang(direct_multi.get("formats") or [], audio_lang=audio_lang, orig_lang=orig_lang):
            extracted_cache.insert(0, (["innertube"], direct_multi))
            initial_info = direct_multi
            initial_has_pref = True

    if force_windowed and moments:
        if initial_info and initial_has_pref:
            if _download_vod_hls_windows(initial_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                return (None, "", "", True, None)
            _cleanup_window_partials()

            if _download_vod_dash_sidx_windows(initial_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                return (None, "", "", True, None)
            _cleanup_window_partials()

        for hls_client in (["ios"], ["android_vr"], ["web_safari"], ["tv_embedded"], ["mweb"], ["android_creator"]):
            try:
                h_opts = _make_opts(hls_client, skip_download=True)
                h_opts["socket_timeout"] = 20
                with yt_dlp.YoutubeDL(h_opts) as ydl:
                    h_info = ydl.extract_info(url, download=False)
                if h_info and h_info.get("formats"):
                    extracted_cache.append((hls_client, h_info))
                    if audio_lang in ("en", "hi") and not _formats_have_lang(h_info.get("formats") or [], audio_lang=audio_lang, orig_lang=orig_lang):
                        # Keep probing remaining multi-track clients before falling back to single-language original
                        continue
                    if _download_vod_hls_windows(h_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                        return (None, "", "", True, None)
                    _cleanup_window_partials()
                    if _download_vod_dash_sidx_windows(h_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                        return (None, "", "", True, None)
                    _cleanup_window_partials()
            except Exception as we:
                errors.append("%s: %s" % (hls_client[0], str(we)[:80]))

        # Fallback cleanly to any cached/probed original single-track video if preferred dub doesn't exist on this video
        for _cls, pre_info in extracted_cache:
            if _download_vod_hls_windows(pre_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                return (None, "", "", True, None)
            _cleanup_window_partials()
            if _download_vod_dash_sidx_windows(pre_info.get("formats") or [], moments, clip_duration, out_dir, target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang):
                return (None, "", "", True, None)
            _cleanup_window_partials()

        # Step 0C: Return direct HTTPS URLs to Kotlin MediaExtractor HTTP-Range seeker BEFORE ever downloading full 3h file!
        for _cls, pre_info in extracted_cache:
            specs = _pick_remote_window_specs(pre_info.get("formats") or [], target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang)
            if specs:
                print("[ClipperEngine] Delegating to native MediaExtractor HTTP-Range clip window extraction!")
                return (None, "", "", False, specs)

        # For videos under ~10 minutes, allow falling through to progressive/split range download cleanly
        est_dur = float((initial_info or {}).get("duration") or 0)
        if est_dur > 620.0:
            return (
                "Could not extract windowed stream segments cleanly for this long video.\n\n"
                "How to fix:\n"
                "• Check your Wi-Fi / 5G connection and tap Retry\n"
                "• Switch between Wi-Fi and Mobile Data if segments are rate-limited",
                "", "", False, None
            )

    # Build client candidate list for short videos (<= 90s)
    probe_plan = list(extracted_cache)
    for cls in _DL_CLIENT_SEQUENCES:
        probe_plan.append((cls, None))

    # Step 1: Parallel HTTP Range H.264 MP4 + M4A AAC matched to target_height & audio_lang (short videos <= 90s)
    for clients, pre_info in probe_plan:
        _cleanup_parts()
        try:
            if pre_info is not None:
                cinfo = pre_info
            else:
                probe_opts = _make_opts(clients, skip_download=True)
                probe_opts["socket_timeout"] = 16
                with yt_dlp.YoutubeDL(probe_opts) as ydl:
                    cinfo = ydl.extract_info(url, download=False)
            if not cinfo:
                continue

            v_fmt, a_fmt, comb_fmt = _pick_hd_split_formats(cinfo.get("formats") or [], target_height=target_height, audio_lang=audio_lang, orig_lang=orig_lang)

            # 1A: Separate 1080p/720p H.264 MP4 + M4A AAC audio via streaming parallel HTTP Range
            if v_fmt and a_fmt:
                v_proto = (v_fmt.get("protocol") or "").lower()
                a_proto = (a_fmt.get("protocol") or "").lower()
                v_url = v_fmt.get("url") or ""
                a_url = a_fmt.get("url") or ""
                v_ua = (v_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA
                a_ua = (a_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA

                fast_ok = False
                if v_url.startswith("http") and a_url.startswith("http") and "m3u8" not in v_proto and "m3u8" not in a_proto:
                    with ThreadPoolExecutor(max_workers=2) as pair_pool:
                        f_v = pair_pool.submit(_parallel_http_download, v_url, vpart_path, v_ua, int(v_fmt.get("filesize") or v_fmt.get("filesize_approx") or 0))
                        f_a = pair_pool.submit(_parallel_http_download, a_url, apart_path, a_ua, int(a_fmt.get("filesize") or a_fmt.get("filesize_approx") or 0))
                        fast_ok = bool(f_v.result() and f_a.result())

                if not fast_ok and clients != ["cached"]:
                    _cleanup_parts()
                    v_opts = _make_opts(clients, skip_download=False, extra={
                        "format": str(v_fmt["format_id"]),
                        "outtmpl": vpart_path,
                        "overwrites": True,
                        "concurrent_fragment_downloads": 6,
                        "socket_timeout": 35,
                        "retries": 2,
                        "ignoreerrors": False,
                    })
                    a_opts = _make_opts(clients, skip_download=False, extra={
                        "format": str(a_fmt["format_id"]),
                        "outtmpl": apart_path,
                        "overwrites": True,
                        "concurrent_fragment_downloads": 6,
                        "socket_timeout": 35,
                        "retries": 2,
                        "ignoreerrors": False,
                    })
                    with yt_dlp.YoutubeDL(v_opts) as ydl:
                        ydl.download([url])
                    with yt_dlp.YoutubeDL(a_opts) as ydl:
                        ydl.download([url])
                    fast_ok = (os.path.exists(vpart_path) and os.path.getsize(vpart_path) > 80_000 and
                               os.path.exists(apart_path) and os.path.getsize(apart_path) > 10_000)

                if fast_ok:
                    print("[ClipperEngine] Downloaded HD split (%sp vcodec=%s) via %s" % (
                        v_fmt.get("height"), v_fmt.get("vcodec"), clients
                    ))
                    return (None, vpart_path, apart_path, False, None)

            # 1B: Combined single >=720p/1080p stream
            if comb_fmt:
                _cleanup_parts()
                if os.path.exists(out_path):
                    try:
                        os.remove(out_path)
                    except Exception:
                        pass
                c_proto = (comb_fmt.get("protocol") or "").lower()
                c_url = comb_fmt.get("url") or ""
                c_ua = (comb_fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA
                if c_url.startswith("http") and "m3u8" not in c_proto:
                    if _parallel_http_download(c_url, out_path, c_ua, int(comb_fmt.get("filesize") or comb_fmt.get("filesize_approx") or 0)):
                        print("[ClipperEngine] Fast downloaded HD combined (%sp) via %s" % (comb_fmt.get("height"), clients))
                        return (None, "", "", False, None)
                if clients != ["cached"]:
                    c_opts = _make_opts(clients, skip_download=False, extra={
                        "format": str(comb_fmt["format_id"]),
                        "outtmpl": out_path,
                        "overwrites": True,
                        "concurrent_fragment_downloads": 8,
                        "socket_timeout": 35,
                        "retries": 2,
                        "ignoreerrors": False,
                    })
                    with yt_dlp.YoutubeDL(c_opts) as ydl:
                        ydl.download([url])
                    if os.path.exists(out_path) and os.path.getsize(out_path) > 80_000:
                        print("[ClipperEngine] Downloaded HD combined (%sp) via %s" % (comb_fmt.get("height"), clients))
                        return (None, "", "", False, None)

        except Exception as e:
            errors.append("HD %s: %s" % (clients, str(e)[:100]))
        _cleanup_parts()

    # Step 2: Single-file progressive fallback (short videos <= 90s)
    lang_fmt_prefix = ""
    if str(audio_lang or "").lower() in ("en", "english"):
        lang_fmt_prefix = "bestvideo[height<=1080][vcodec^=avc1][ext=mp4]+bestaudio[language^=en][ext=m4a]/bestvideo[height<=1080][ext=mp4]+bestaudio[language^=en]/"
    elif str(audio_lang or "").lower() in ("hi", "hindi"):
        lang_fmt_prefix = "bestvideo[height<=1080][vcodec^=avc1][ext=mp4]+bestaudio[language^=hi][ext=m4a]/bestvideo[height<=1080][ext=mp4]+bestaudio[language^=hi]/"

    for clients in _DL_CLIENT_SEQUENCES[:4]:
        opts = _make_opts(clients, skip_download=False)
        opts.update({
            "format":              lang_fmt_prefix + _FORMAT_PRIORITY,
            "merge_output_format": "mp4",
            "outtmpl":             out_path,
            "overwrites":          True,
            "concurrent_fragment_downloads": 6,
            "socket_timeout":      35,
            "retries":             1,
            "extractor_retries":   1,
            "writesubtitles":      True,
            "writeautomaticsub":   True,
            "subtitleslangs":      ["en-orig", "en", "en-US", "en-GB", "en-CA", "en-IN", "hi"],
            "subtitlesformat":     "json3/vtt/srt/best",
            "ignoreerrors":        True,
        })
        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                ydl.download([url])

            if os.path.exists(out_path) and os.path.getsize(out_path) > 0:
                return (None, "", "", False, None)

            folder = os.path.dirname(out_path)
            best_file, best_sz = None, 0
            for f in os.listdir(folder):
                fp = os.path.join(folder, f)
                if os.path.isfile(fp) and not fp.endswith((".vtt", ".srt", ".json3", ".part")):
                    sz = os.path.getsize(fp)
                    if sz > best_sz:
                        best_sz, best_file = sz, fp
            if best_file and best_sz > 0:
                try:
                    os.rename(best_file, out_path)
                except Exception:
                    out_path = best_file
                return (None, "", "", False, None)

        except Exception as e:
            errors.append("Client %s: %s" % (clients, str(e)[:120]))
            continue

    return (" | ".join(errors) if errors else "Unknown download error", "", "", False, None)


def _pick_preview_direct_urls(info):
    # type: (Optional[Dict]) -> List[Dict]
    """
    Pick fast-seeking direct HTTPS H.264 (avc1) MP4 stream URLs (480p -> 720p -> 360p)
    so Android's MediaMetadataRetriever can seek directly to 50% (middle) of the video
    over HTTP byte-ranges in ~1s without downloading the whole file.
    """
    if not info:
        return []
    cands = []
    for fmt in (info.get("formats") or []):
        f_url = fmt.get("url") or ""
        if not f_url.startswith("http"):
            continue
        proto = (fmt.get("protocol") or "").lower()
        if "m3u8" in proto or ".m3u8" in f_url:
            continue
        ext = (fmt.get("ext") or "").lower()
        vcodec = (fmt.get("vcodec") or "none").lower()
        if ext != "mp4" or not vcodec.startswith("avc1"):
            continue
        h = int(fmt.get("height") or 0)
        if h < 360 or h > 720:
            continue
        # Prefer 480p / 720p first (sharp 16:9, tiny moov, fast seek) then 360p progressive
        res_score = 3 if h == 480 else (2 if h == 720 else 1)
        ua = (fmt.get("http_headers") or {}).get("User-Agent") or _MOBILE_UA
        cands.append((res_score, h, f_url, ua))

    cands.sort(key=lambda x: (x[0], x[1]), reverse=True)
    seen = set()
    out = []
    for _, _, f_url, ua in cands:
        if f_url not in seen:
            seen.add(f_url)
            out.append({"url": f_url, "ua": ua})
            if len(out) >= 3:
                break
    return out


def _download_middle_hls_segment(m3u8_url, output_path):
    # type: (str, str) -> bool
    """Download ONLY the middle (~50%) media segment of a VOD HLS playlist for mid-video preview."""
    try:
        from live_stream_engine import _SSL_CTX, _IOS_UA
        req = urllib.request.Request(m3u8_url, headers={"User-Agent": _IOS_UA})
        with urllib.request.urlopen(req, timeout=12, context=_SSL_CTX) as resp:
            text = resp.read().decode("utf-8", errors="replace")

        lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
        base_url = m3u8_url

        # If master playlist, follow the best 360p-720p stream
        if any(ln.startswith("#EXT-X-STREAM-INF") for ln in lines):
            streams = []
            for idx, ln in enumerate(lines):
                if ln.startswith("#EXT-X-STREAM-INF") and idx + 1 < len(lines) and not lines[idx + 1].startswith("#"):
                    m_res = re.search(r'RESOLUTION=\d+x(\d+)', ln)
                    h = int(m_res.group(1)) if m_res else 480
                    sub_url = urllib.parse.urljoin(base_url, lines[idx + 1])
                    streams.append((1 if 360 <= h <= 720 else 0, min(h, 720), sub_url))
            if not streams:
                return False
            streams.sort(key=lambda x: (x[0], x[1]), reverse=True)
            req2 = urllib.request.Request(streams[0][2], headers={"User-Agent": _IOS_UA})
            with urllib.request.urlopen(req2, timeout=12, context=_SSL_CTX) as resp2:
                text = resp2.read().decode("utf-8", errors="replace")
            lines = [ln.strip() for ln in text.splitlines() if ln.strip()]
            base_url = streams[0][2]

        init_url = None
        segments = []
        for ln in lines:
            if ln.startswith("#EXT-X-MAP:"):
                m_uri = re.search(r'URI="([^"]+)"', ln)
                if m_uri:
                    init_url = urllib.parse.urljoin(base_url, m_uri.group(1))
            elif not ln.startswith("#"):
                segments.append(urllib.parse.urljoin(base_url, ln))

        if not segments:
            return False

        # Pick EXACT middle segment (50% into the video, avoiding intro and outro!)
        mid_idx = min(max(0, len(segments) // 2), len(segments) - 1)
        mid_seg_url = segments[mid_idx]

        with open(output_path, "wb") as out_f:
            if init_url:
                try:
                    ireq = urllib.request.Request(init_url, headers={"User-Agent": _IOS_UA})
                    with urllib.request.urlopen(ireq, timeout=10, context=_SSL_CTX) as ir:
                        idata = ir.read()
                        if idata:
                            out_f.write(idata)
                except Exception:
                    pass
            sreq = urllib.request.Request(mid_seg_url, headers={"User-Agent": _IOS_UA})
            with urllib.request.urlopen(sreq, timeout=12, context=_SSL_CTX) as sr:
                sdata = sr.read()
                if sdata:
                    out_f.write(sdata)

        return os.path.isfile(output_path) and os.path.getsize(output_path) > 20_000
    except Exception:
        return False


def _download_fallback_thumb(info, vid, output_dir):
    # type: (Optional[Dict], Optional[str], str) -> str
    urls = []
    if info:
        if info.get("thumbnail"):
            urls.append(info.get("thumbnail"))
        for t in reversed(info.get("thumbnails") or []):
            tu = t.get("url")
            if tu and tu not in urls:
                urls.append(tu)
    if vid:
        for res_name in ("maxresdefault.jpg", "sddefault.jpg", "hqdefault.jpg"):
            cand = "https://i.ytimg.com/vi/%s/%s" % (vid, res_name)
            if cand not in urls:
                urls.append(cand)
    target_jpg = os.path.join(output_dir, "vod_preview_%s.jpg" % (vid or int(time.time())))
    for t_url in urls:
        try:
            req = urllib.request.Request(t_url, headers={"User-Agent": _MOBILE_UA})
            resp = urllib.request.urlopen(req, timeout=10)
            data = resp.read()
            if data and len(data) > 4000:
                with open(target_jpg, "wb") as f:
                    f.write(data)
                return target_jpg
        except Exception:
            continue
    return ""


def fetch_video_middle_hls(url, output_dir):
    # type: (str, str) -> str
    """
    Fallback when direct HTTPS seek fails on device: download ONLY the 50% middle HLS segment,
    falling back to thumbnail strictly as last resort.
    """
    try:
        os.makedirs(output_dir, exist_ok=True)
        clean_url = _normalize_url(url)
        vid = _extract_video_id(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": "Invalid URL"})

        ts_path = ""
        try:
            ios_opts = _make_opts(["ios"], skip_download=True)
            ios_opts["socket_timeout"] = 12
            with yt_dlp.YoutubeDL(ios_opts) as ydl:
                ios_info = ydl.extract_info(clean_url, download=False)
            if ios_info:
                hls_cands = []
                for fmt in (ios_info.get("formats") or []):
                    proto = (fmt.get("protocol") or "").lower()
                    f_url = fmt.get("url") or ""
                    if ("m3u8" in proto or ".m3u8" in f_url) and (fmt.get("vcodec") or "none") != "none":
                        h = int(fmt.get("height") or 0)
                        sweet = 1 if (360 <= h <= 720) else 0
                        hls_cands.append((sweet, min(h, 720), f_url))
                hls_cands.sort(key=lambda x: (x[0], x[1]), reverse=True)
                if hls_cands:
                    cand_ts = os.path.join(output_dir, "vod_mid_%d.ts" % int(time.time() * 1000))
                    if _download_middle_hls_segment(hls_cands[0][2], cand_ts):
                        ts_path = cand_ts
        except Exception:
            ts_path = ""

        thumb_path = "" if ts_path else _download_fallback_thumb(None, vid, output_dir)
        if ts_path or thumb_path:
            return json.dumps({"status": "success", "video_path": ts_path, "thumb_path": thumb_path})
        return json.dumps({"status": "error", "message": "Could not load middle video frame"})
    except Exception as e:
        return json.dumps({"status": "error", "message": str(e)})


def fetch_video_preview(url, output_dir):
    # type: (str, str) -> str
    """
    Fetch mid-video preview sources for a Normal Video URL so the user marks Human + Game regions
    on the ACTUAL video footage (at ~50% duration) instead of the thumbnail poster.
    """
    try:
        os.makedirs(output_dir, exist_ok=True)
        clean_url = _normalize_url(url)
        vid = _extract_video_id(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": "Please enter a valid video stream URL"})

        info, err = _extract_info(clean_url)
        title = (info.get("title") if info else None) or "Video"
        duration = float((info.get("duration") if info else 0) or 0)

        direct_urls = _pick_preview_direct_urls(info)
        ts_path = ""

        # If no direct fast-seek MP4 URLs were found, grab middle HLS segment right away
        if not direct_urls:
            try:
                ios_opts = _make_opts(["ios"], skip_download=True)
                ios_opts["socket_timeout"] = 12
                with yt_dlp.YoutubeDL(ios_opts) as ydl:
                    ios_info = ydl.extract_info(clean_url, download=False)
                if ios_info:
                    if duration <= 0:
                        duration = float(ios_info.get("duration") or 0)
                    direct_urls = _pick_preview_direct_urls(ios_info)
                    if not direct_urls:
                        hls_cands = []
                        for fmt in (ios_info.get("formats") or []):
                            proto = (fmt.get("protocol") or "").lower()
                            f_url = fmt.get("url") or ""
                            if ("m3u8" in proto or ".m3u8" in f_url) and (fmt.get("vcodec") or "none") != "none":
                                h = int(fmt.get("height") or 0)
                                sweet = 1 if (360 <= h <= 720) else 0
                                hls_cands.append((sweet, min(h, 720), f_url))
                        hls_cands.sort(key=lambda x: (x[0], x[1]), reverse=True)
                        if hls_cands:
                            cand_ts = os.path.join(output_dir, "vod_mid_%d.ts" % int(time.time() * 1000))
                            if _download_middle_hls_segment(hls_cands[0][2], cand_ts):
                                ts_path = cand_ts
            except Exception:
                pass

        # Only prepare thumbnail fallback when NO direct URL and NO middle HLS segment succeeded
        thumb_path = ""
        if not direct_urls and not ts_path:
            thumb_path = _download_fallback_thumb(info, vid, output_dir)

        if direct_urls or ts_path or thumb_path:
            return json.dumps({
                "status": "success",
                "direct_urls": direct_urls,
                "duration_sec": duration,
                "video_path": ts_path,
                "thumb_path": thumb_path,
                "title": title,
            })

        return json.dumps({
            "status": "error",
            "message": _friendly_video_error(err, stage="preview")
        })
    except Exception as e:
        return json.dumps({"status": "error", "message": _friendly_video_error(str(e), stage="preview")})


# ─────────────────────────────────────────────────────────────────────────────
# Public entry point
# ─────────────────────────────────────────────────────────────────────────────

def _snap_to_cue(cues, value, tolerance=2.5):
    # type: (List[Dict], float, float) -> float
    if not cues:
        return max(0.0, float(value))
    starts = _cue_index(cues)
    i = bisect.bisect_left(starts, value)
    best = float(value)
    best_dist = tolerance + 0.01
    for j in (i - 1, i, i + 1):
        if 0 <= j < len(starts):
            d = abs(starts[j] - value)
            if d < best_dist:
                best_dist = d
                best = starts[j]
    return max(0.0, best)


def _compose_moment(start, idx, cues, duration, clip_duration, heatmap, comments, chapters,
                    video_title, hook_override="", llm=None):
    # type: (float, int, List[Dict], float, float, List, List, List, str, str, Optional[Dict]) -> Dict
    llm = llm or {}
    start = _snap_to_cue(cues, start)
    start = max(0.0, min(float(start), max(0.0, duration - min(clip_duration, duration)))) if duration > 0 else max(0.0, float(start))
    end = min(duration, start + clip_duration) if duration > 0 else start + clip_duration
    metrics = _metrics_for_start(cues, start, clip_duration, duration, heatmap, comments, chapters)
    text = metrics.get("text", "")
    summary = str(llm.get("summary") or "").strip()
    if len(summary) < 12 or not _summary_is_grounded(summary, text):
        summary = _summary_from_text(text, video_title)
    why = str(llm.get("why_viral") or "").strip()
    if len(why) < 12:
        why = _why_viral_from_metrics(metrics, str(llm.get("reason") or ""))
    try:
        llm_score = int(float(llm.get("viral_score", 0)))
    except Exception:
        llm_score = 0
    score = metrics.get("viral_score", 70)
    if 1 <= llm_score <= 100:
        # Blend the model's judgement with the measured transcript/audience signals.
        score = int(round(score * 0.55 + llm_score * 0.45))
    score = max(45, min(99, score))

    hook = _clean_hook_title(hook_override or str(llm.get("hook_title") or ""))
    if not hook:
        hook = _generate_viral_hook(text, video_title)

    social_title = str(llm.get("social_title") or "").strip()
    if not social_title:
        social_title = _generate_social_title(hook, summary)

    reasons = []
    if metrics.get("heat_score", 0) >= 0.3:
        reasons.append("audience replay peak")
    if metrics.get("comment_score", 0) >= 0.2:
        reasons.append("viewer timestamp mentions")
    if metrics.get("emotion_hits", 0) >= 1:
        reasons.append("emotional speech")
    if metrics.get("hook_hits", 0) >= 1:
        reasons.append("curiosity hook")
    if metrics.get("boundary_start", 0) > 0:
        reasons.append("clean sentence opening")
    if not reasons:
        reasons.append("content-aware speech scoring")

    return {
        "index": idx + 1,
        "start_sec": int(round(start)),
        "offset_in_snippet": max(0.0, float(start) - 0.15),
        "reason": "AI content analysis: " + ", ".join(reasons),
        "hook_title": hook,
        "summary": summary,
        "why_viral": why,
        "viral_score": int(score),
        "social_title": social_title,
        "end_sec": int(round(end)),
        "transcript_text": _clean_caption_text(text)[:700],
        "signals": {
            "heat": round(float(metrics.get("heat_score", 0)), 3),
            "comments": round(float(metrics.get("comment_score", 0)), 3),
            "emotion": int(metrics.get("emotion_hits", 0)),
            "hooks": int(metrics.get("hook_hits", 0)),
            "speech_coverage": round(float(metrics.get("coverage", 0)), 3),
            "words_per_sec": round(float(metrics.get("density", 0)), 2),
        },
    }


def analyze_and_download_snippet(url, output_dir, model_path="", num_clips=1, exclude_timestamps="", clip_duration_sec=20, target_height=1080):
    # type: (str, str, str, int, Any, int) -> str
    """Main function called from PythonEngine.kt via Chaquopy. Supports 1 to 5 clips and duplicate prevention."""
    try:
        num_clips = max(1, min(int(num_clips), 5))
        try:
            clip_duration = float(clip_duration_sec)
        except Exception:
            clip_duration = 20.0
        clip_duration = max(8.0, min(clip_duration, 182.0))
        os.makedirs(output_dir, exist_ok=True)

        # Parse exclude_timestamps (can be comma-separated string "190,450" or list of ints)
        exclude_list = []
        if exclude_timestamps:
            if isinstance(exclude_timestamps, str):
                for part in exclude_timestamps.split(","):
                    p = part.strip()
                    if p.isdigit():
                        exclude_list.append(int(p))
            elif isinstance(exclude_timestamps, (list, tuple)):
                exclude_list = [int(x) for x in exclude_timestamps if str(x).isdigit()]

        # ── 0. Normalize URL ──────────────────────────────────────────────────
        clean_url = _normalize_url(url)
        if not clean_url:
            return json.dumps({
                "status": "error",
                "message": (
                    "Not a valid video stream URL.\n\n"
                    "Please check and paste a valid video or stream link."
                )
            })

        # Clean stale files
        for f in os.listdir(output_dir):
            try:
                os.remove(os.path.join(output_dir, f))
            except Exception:
                pass

        raw_path = os.path.join(output_dir, "raw_snippet.mp4")

        # ── 1. Extract metadata ───────────────────────────────────────────────
        info, meta_err = _extract_info(clean_url)

        if not info:
            return json.dumps({
                "status": "error",
                "message": _friendly_video_error(meta_err, stage="metadata")
            })

        title       = info.get("title", "Video Stream")
        duration    = float(info.get("duration") or 0)
        channel     = info.get("channel") or info.get("uploader") or "Unknown Creator"
        heatmap     = info.get("heatmap", []) or []
        chapters    = info.get("chapters", []) or []
        description = info.get("description", "") or ""

        # ── 2. Download the best subtitle track and build a timed transcript ──
        # This is the key content signal: the engine now reads what is actually
        # said, instead of guessing from the title alone.
        sub_path, cues, subtitle_language, subtitle_is_manual = _fetch_subtitle_file(info, output_dir)
        if not cues:
            # Some videos expose captions only during the download step. We keep
            # going and re-check after the download completes.
            sub_path, cues, subtitle_language = _find_downloaded_subtitle(output_dir)

        # ── 3. Comments (non-critical) ────────────────────────────────────────
        comments = []
        has_highlights = bool(heatmap) or bool(chapters) or bool(_TIME_RE.search(description))
        if not has_highlights:
            try:
                copts = _make_opts(["android"], skip_download=True)
                copts["writecomments"] = True
                copts["ignoreerrors"] = True
                copts["socket_timeout"] = 6
                copts["retries"] = 0
                copts["extractor_retries"] = 0
                copts["extractor_args"]["youtube"]["max_comments"] = ["15", "all", "15", "0"]
                with yt_dlp.YoutubeDL(copts) as ydl:
                    cinfo = ydl.extract_info(clean_url, download=False)
                    if cinfo:
                        comments = cinfo.get("comments", []) or []
            except Exception:
                pass

        # ── 4. Pick moments using transcript content + audience signals ───────
        moments = []
        content_moments = []
        if cues:
            content_moments = _content_moments(
                cues, duration, clip_duration, heatmap, comments, chapters,
                title, num_clips, exclude_list
            )
            print("[ClipperEngine] Content-aware analysis found %d candidate moments from %d cues" % (
                len(content_moments), len(cues)
            ))

        url_ts = _extract_url_timestamp(url)

        # Optional on-device LLM: give it the real timed transcript and measured signals.
        llm_used_content = False
        if model_path and os.path.exists(model_path):
            try:
                import llm_analyzer
                if cues:
                    context_text = _build_timed_transcript(cues, max_chars=3600)
                    llm_used_content = True
                else:
                    context_text = "Title: %s\nChannel: %s\n" % (title, channel)
                    if description:
                        context_text += "Description:\n" + description[:1200] + "\n"
                    if comments:
                        context_text += "Viewer comments:\n" + "\n".join(
                            [c.get("text", "") for c in comments[:20] if isinstance(c, dict)]
                        )
                signals_text = "Title: %s\nChannel: %s\nDuration: %d sec\n" % (title, channel, int(duration))
                if chapters:
                    signals_text += "Chapters: " + "; ".join(
                        "%s @ %s" % (str(c.get("title", ""))[:60], _fmt_ts(c.get("start_time", 0)))
                        for c in chapters[:10] if isinstance(c, dict)
                    ) + "\n"
                peaks = sorted(
                    [h for h in heatmap if isinstance(h, dict)],
                    key=lambda x: float(x.get("value", 0) or 0), reverse=True
                )[:6]
                if peaks:
                    signals_text += "Most replayed: " + ", ".join(
                        "%s (%.2f)" % (_fmt_ts(p.get("start_time", 0)), float(p.get("value", 0) or (p.get("value", 0.0))))
                        for p in peaks
                    ) + "\n"
                if comments:
                    signals_text += "Comment count sampled: %d\n" % len(comments)

                llm_res_raw = llm_analyzer.find_viral_moments(
                    context_text, duration, model_path,
                    count=num_clips,
                    exclude_timestamps=exclude_list,
                    clip_duration_sec=int(clip_duration),
                    signals_text=signals_text,
                    candidates=content_moments[:6]
                )
                llm_res = json.loads(llm_res_raw)
                if cues and llm_res.get("engine") != "llm":
                    # Native content analysis is stronger than the NLP fallback.
                    llm_res = {}
                if llm_res.get("status") == "success" and llm_res.get("moments"):
                    if cues:
                        llm_used_content = True
                    model_display = os.path.basename(model_path).replace(".gguf", "").replace("_q4", "").replace("_", " ").title()
                    picked = []
                    for m in llm_res["moments"][:num_clips]:
                        try:
                            st = int(m.get("start_sec", 0))
                        except Exception:
                            st = 0
                        if st < 0 or (duration > 0 and st > duration - 5):
                            continue
                        if any(abs(st - p["start_sec"]) < max(12, clip_duration * 0.5) for p in picked):
                            continue
                        composed = _compose_moment(
                            st, len(picked), cues, duration, clip_duration,
                            heatmap, comments, chapters, title,
                            hook_override=m.get("hook_title", ""),
                            llm={
                                "summary": m.get("summary", ""),
                                "why_viral": m.get("why_viral", m.get("reason", "")),
                                "viral_score": m.get("viral_score", 0),
                                "hook_title": m.get("hook_title", ""),
                                "reason": m.get("reason", ""),
                            }
                        )
                        composed["reason"] = "AI (%s): %s" % (
                            model_display, str(m.get("reason", "content-aware viral moment"))[:150]
                        )
                        picked.append(composed)
                    if picked:
                        moments = picked
            except Exception as e:
                print("[ClipperEngine] LLM analysis skipped: %s" % str(e)[:160])

        # The APK's transcript NLP fallback is used when no GGUF model is available.
        # It is not neural inference: keep only timestamp-grounded reaction cues and
        # retain the native content scorer whenever the NLP fallback is generic.
        if cues and not llm_used_content:
            try:
                from foundation import llm_analyzer
                transcript_for_nlp = _build_timed_transcript(cues, max_chars=3600)
                nlp_result = json.loads(llm_analyzer.find_viral_moments(
                    transcript_for_nlp, duration, "", count=num_clips,
                    clip_duration_sec=int(clip_duration), candidates=content_moments[:6]
                ))
                if nlp_result.get("status") == "success" and nlp_result.get("engine") == "nlp":
                    grounded_nlp = []
                    for item in nlp_result.get("moments", [])[:num_clips]:
                        reason = str(item.get("reason", ""))
                        if not reason.startswith("Peak audience reaction at "):
                            continue
                        try:
                            st = int(float(item.get("start_sec", -1)))
                        except Exception:
                            continue
                        if st < 0 or st >= duration or not any(abs(float(c.get("start", 0)) - st) <= 12.0 for c in cues):
                            continue
                        grounded_nlp.append(_compose_moment(
                            st, len(grounded_nlp), cues, duration, clip_duration,
                            heatmap, comments, chapters, title,
                            hook_override=item.get("hook_title", ""),
                            llm={
                                "summary": item.get("summary", ""),
                                "why_viral": reason,
                                "viral_score": item.get("viral_score", 0),
                                "hook_title": item.get("hook_title", ""),
                                "reason": reason,
                            }
                        ))
                    if grounded_nlp:
                        moments = grounded_nlp
            except Exception as e:
                print("[ClipperEngine] Transcript NLP fallback skipped: %s" % str(e)[:120])

        if not moments and content_moments:
            moments = content_moments

        # ── 5. Guarantee the requested number of clips ────────────────────────
        if len(moments) < num_clips:
            fallback = _pick_multiple_timestamps(
                comments, heatmap, duration,
                count=num_clips,
                video_title=title,
                chapters=chapters,
                description=description,
                exclude_timestamps=exclude_list
            )
            for fb in fallback:
                if len(moments) >= num_clips:
                    break
                st = int(fb.get("start_sec", 0))
                if any(abs(st - m.get("start_sec", 0)) < max(10, clip_duration * 0.45) for m in moments):
                    continue
                if cues:
                    composed = _compose_moment(
                        st, len(moments), cues, duration, clip_duration,
                        heatmap, comments, chapters, title,
                        hook_override=fb.get("hook_title", ""), llm=None
                    )
                    moments.append(composed)
                else:
                    fb["index"] = len(moments) + 1
                    moments.append(fb)

        # If user provided a direct timestamp in the URL, make it Clip 1 and
        # recompute its summary/score from the transcript around that point.
        if url_ts is not None and url_ts > 0:
            if cues:
                direct = _compose_moment(
                    url_ts, 0, cues, duration, clip_duration,
                    heatmap, comments, chapters, title,
                    hook_override=(moments[0].get("hook_title", "") if moments else ""),
                    llm=None
                )
            else:
                direct = moments[0] if moments else {
                    "index": 1, "start_sec": int(url_ts), "offset_in_snippet": max(0.0, float(url_ts) - 2.0),
                    "reason": "", "hook_title": _clean_hook_title(title),
                    "summary": "Moment from \"%s\" at %s." % (title[:100], _fmt_ts(url_ts)),
                    "why_viral": "The creator or viewer linked directly to this exact moment.",
                    "viral_score": 76, "end_sec": int(url_ts + clip_duration),
                    "transcript_text": "", "signals": {},
                }
            direct["start_sec"] = int(url_ts)
            direct["offset_in_snippet"] = max(0.0, float(url_ts) - 2.0)
            direct["reason"] = "Direct timestamp from video link at %s" % _fmt_ts(url_ts)
            if moments:
                moments[0] = direct
            else:
                moments = [direct]

        if not moments:
            moments = [{
                "index": 1,
                "start_sec": 0,
                "offset_in_snippet": 0.0,
                "reason": "Top engagement window",
                "hook_title": _clean_hook_title(title) or "MUST WATCH MOMENT!",
                "summary": ("Opening highlight from \"%s\"." % title[:100]) if title else "Opening highlight.",
                "why_viral": "It opens the video with the strongest available engagement signals.",
                "viral_score": 65,
                "end_sec": int(clip_duration),
                "transcript_text": "",
                "signals": {},
            }]

        # ── 6. Download ───────────────────────────────────────────────────────
        dl_err, vpart_path, apart_path, used_windowed, _ = _download_video(
            clean_url,
            raw_path,
            initial_info=info,
            moments=moments,
            clip_duration=clip_duration,
            # APK-native metadata-first workflow: always attempt selected HLS/DASH windows.
            # The downloader retains its guarded fallback for unsupported formats.
            force_windowed=True,
            target_height=int(target_height or 1080)
        )

        # Resolve actual file path
        actual_path = raw_path
        if not used_windowed and not vpart_path and (not os.path.exists(actual_path) or os.path.getsize(actual_path) == 0):
            candidates = []
            for f in os.listdir(output_dir):
                fp = os.path.join(output_dir, f)
                if os.path.isfile(fp) and not fp.endswith((".vtt", ".srt", ".json3", ".part")) and os.path.getsize(fp) > 0:
                    candidates.append(fp)
            if candidates:
                actual_path = max(candidates, key=os.path.getsize)

        if not used_windowed and not vpart_path and (not os.path.exists(actual_path) or os.path.getsize(actual_path) == 0):
            return json.dumps({
                "status": "error",
                "message": _friendly_video_error(dl_err, stage="download")
            })

        if used_windowed and moments and moments[0].get("window_video_path"):
            actual_path = moments[0]["window_video_path"]

        # If subtitles only arrived with the download, upgrade fallback moments
        # with real transcript content now.
        if not used_windowed and not cues:
            late_sub, late_cues, late_lang = _find_downloaded_subtitle(output_dir)
            if late_cues:
                if not sub_path:
                    sub_path = late_sub
                    subtitle_language = late_lang
                cues = late_cues
                if not llm_used_content and not (url_ts is not None and url_ts > 0):
                    late_moments = _content_moments(
                        cues, duration, clip_duration, heatmap, comments, chapters,
                        title, num_clips, exclude_list
                    )
                    if late_moments:
                        moments = late_moments
                        print("[ClipperEngine] Upgraded to transcript-based moments after download")

        # Ensure we always expose a subtitle file for caption burning.
        if not sub_path:
            sub_path, _, subtitle_language = _find_downloaded_subtitle(output_dir)

        en_sub_path, _, _ = _find_downloaded_subtitle(output_dir, prefer_lang="en")
        full_transcript = _build_timed_transcript(cues, max_chars=3600) if cues else ""
        detected_lang = str(info.get("language") or subtitle_language or "")

        first_moment = moments[0]
        return json.dumps({
            "status":               "success",
            "title":                title,
            "channel":              channel,
            "raw_snippet_path":     actual_path,
            "raw_video_path":       vpart_path,
            "raw_audio_path":       apart_path,
            "windowed_mode":        bool(used_windowed),
            "subtitle_path":        sub_path,
            "subtitle_en_path":     en_sub_path if en_sub_path != sub_path else "",
            "subtitle_language":    subtitle_language,
            "subtitle_is_manual":   bool(subtitle_is_manual),
            "detected_language":    detected_lang,
            "transcript_text":      full_transcript,
            "content_analyzed":     bool(cues),
            "clip_duration_sec":    int(clip_duration),
            "chosen_timestamp_sec": first_moment["start_sec"],
            "offset_in_snippet":    first_moment["offset_in_snippet"],
            "reason":               first_moment["reason"],
            "hook_title":           first_moment.get("hook_title", ""),
            "summary":              first_moment.get("summary", ""),
            "why_viral":            first_moment.get("why_viral", ""),
            "viral_score":          first_moment.get("viral_score", 70),
            "social_title":         first_moment.get("social_title", ""),
            "duration":             duration,
            "clips":                moments
        })

    except Exception as exc:
        return json.dumps({
            "status":  "error",
            "message": _friendly_video_error(str(exc), stage="runtime"),
            "detail":  traceback.format_exc(),
        })


def analyze_video_metadata(url, output_dir, model_path="", num_clips=1, exclude_timestamps="", clip_duration_sec=20):
    # type: (str, str, str, int, Any, int) -> str
    """
    Fast Stage-1 metadata + subtitles + viral moment candidate extractor (0 video bytes downloaded).
    Caches extracted info in memory so Stage-2 (download_clips_for_moments) needs zero re-probing.
    """
    try:
        num_clips = max(1, min(int(num_clips), 5))
        try:
            clip_duration = max(8.0, min(float(clip_duration_sec), 182.0))
        except Exception:
            clip_duration = 20.0
        os.makedirs(output_dir, exist_ok=True)

        exclude_list = []
        if exclude_timestamps:
            if isinstance(exclude_timestamps, str):
                for part in exclude_timestamps.split(","):
                    if part.strip().isdigit():
                        exclude_list.append(int(part.strip()))
            elif isinstance(exclude_timestamps, (list, tuple)):
                exclude_list = [int(x) for x in exclude_timestamps if str(x).isdigit()]

        clean_url = _normalize_url(url)
        if not clean_url:
            return json.dumps({
                "status": "error",
                "message": "Not a valid video stream URL.\n\nHow to fix:\n• Please paste a valid public video link and tap Retry"
            })

        for f in os.listdir(output_dir):
            try:
                os.remove(os.path.join(output_dir, f))
            except Exception:
                pass

        info, meta_err = _extract_info(clean_url)
        if not info:
            return json.dumps({
                "status": "error",
                "message": _friendly_video_error(meta_err, stage="metadata")
            })

        title = info.get("title", "Video Stream")
        duration = float(info.get("duration") or 0)
        channel = info.get("channel") or info.get("uploader") or "Unknown Creator"
        heatmap = info.get("heatmap", []) or []
        chapters = info.get("chapters", []) or []
        description = info.get("description", "") or ""

        sub_path, cues, subtitle_language, subtitle_is_manual = _fetch_subtitle_file(info, output_dir)
        if not cues:
            sub_path, cues, subtitle_language = _find_downloaded_subtitle(output_dir)

        comments = []
        has_highlights = bool(heatmap) or bool(chapters) or bool(_TIME_RE.search(description))
        if not has_highlights:
            try:
                copts = _make_opts(["android_vr"], skip_download=True)
                copts["writecomments"] = True
                copts["ignoreerrors"] = True
                copts["socket_timeout"] = 8
                copts["retries"] = 1
                copts["extractor_retries"] = 1
                copts["extractor_args"]["youtube"]["max_comments"] = ["12", "all", "12", "0"]
                with yt_dlp.YoutubeDL(copts) as ydl:
                    cinfo = ydl.extract_info(clean_url, download=False)
                    if cinfo:
                        comments = cinfo.get("comments", []) or []
            except Exception:
                pass

        moments = []
        if cues:
            moments = _content_moments(
                cues, duration, clip_duration, heatmap, comments, chapters,
                title, num_clips, exclude_list
            )
            # Recovered APK transcript NLP fallback; only keep explicit, timestamp-grounded
            # audience-reaction moments. It is heuristic NLP, not GGUF neural inference.
            try:
                from foundation import llm_analyzer
                transcript_for_nlp = _build_timed_transcript(cues, max_chars=3600)
                nlp_result = json.loads(llm_analyzer.find_viral_moments(
                    transcript_for_nlp, duration, "", count=num_clips,
                    clip_duration_sec=int(clip_duration), candidates=moments[:6]
                ))
                if nlp_result.get("status") == "success" and nlp_result.get("engine") == "nlp":
                    grounded = []
                    for item in nlp_result.get("moments", [])[:num_clips]:
                        reason = str(item.get("reason", ""))
                        if not reason.startswith("Peak audience reaction at "):
                            continue
                        try:
                            st = int(float(item.get("start_sec", -1)))
                        except Exception:
                            continue
                        if st < 0 or st >= duration or not any(abs(float(c.get("start", 0)) - st) <= 12.0 for c in cues):
                            continue
                        grounded.append(_compose_moment(
                            st, len(grounded), cues, duration, clip_duration, heatmap, comments,
                            chapters, title, hook_override=item.get("hook_title", ""),
                            llm={"summary": item.get("summary", ""), "why_viral": reason,
                                 "viral_score": item.get("viral_score", 0),
                                 "hook_title": item.get("hook_title", ""), "reason": reason}
                        ))
                    if grounded:
                        moments = grounded
            except Exception as e:
                print("[ClipperEngine] Metadata NLP fallback skipped: %s" % str(e)[:120])

        url_ts = _extract_url_timestamp(url)
        if len(moments) < num_clips:
            fallback = _pick_multiple_timestamps(
                comments, heatmap, duration,
                count=num_clips, video_title=title,
                chapters=chapters, description=description,
                exclude_timestamps=exclude_list,
                clip_duration=clip_duration
            )
            for fb in fallback:
                if len(moments) >= num_clips:
                    break
                st = int(fb.get("start_sec", 0))
                if any(abs(st - m.get("start_sec", 0)) < max(10, clip_duration * 0.45) for m in moments):
                    continue
                if cues:
                    moments.append(_compose_moment(
                        st, len(moments), cues, duration, clip_duration,
                        heatmap, comments, chapters, title,
                        hook_override=fb.get("hook_title", ""), llm=None
                    ))
                else:
                    fb["index"] = len(moments) + 1
                    moments.append(fb)

        if url_ts is not None and url_ts > 0:
            if cues:
                direct = _compose_moment(
                    url_ts, 0, cues, duration, clip_duration,
                    heatmap, comments, chapters, title, llm=None
                )
            else:
                direct = moments[0] if moments else {
                    "index": 1, "start_sec": int(url_ts), "offset_in_snippet": max(0.0, float(url_ts) - 2.0),
                    "reason": "", "hook_title": _clean_hook_title(title),
                    "summary": "Moment from \"%s\" at %s." % (title[:100], _fmt_ts(url_ts)),
                    "why_viral": "Direct timestamp selected from URL.", "viral_score": 76,
                    "end_sec": int(url_ts + clip_duration), "transcript_text": "", "signals": {},
                }
            direct["start_sec"] = int(url_ts)
            direct["offset_in_snippet"] = max(0.0, float(url_ts) - 2.0)
            if moments:
                moments[0] = direct
            else:
                moments = [direct]

        if not moments:
            moments = [{
                "index": 1, "start_sec": 0, "offset_in_snippet": 0.0,
                "reason": "Opening viral highlight",
                "hook_title": _clean_hook_title(title) or "MUST WATCH MOMENT!",
                "summary": ("Highlight from \"%s\"." % title[:100]) if title else "Opening highlight.",
                "why_viral": "Strong opening retention.", "viral_score": 68,
                "end_sec": int(clip_duration), "transcript_text": "", "signals": {},
            }]

        en_sub_path, _, _ = _find_downloaded_subtitle(output_dir, prefer_lang="en")
        full_transcript = _build_timed_transcript(cues, max_chars=3600) if cues else ""
        detected_lang = str(info.get("language") or subtitle_language or "")

        _MEM_INFO_CACHE[clean_url] = {
            "ts": time.time(),
            "info": info,
            "title": title,
            "channel": channel,
            "duration": duration,
            "sub_path": sub_path,
            "en_sub_path": en_sub_path,
            "subtitle_language": subtitle_language,
            "subtitle_is_manual": bool(subtitle_is_manual),
            "detected_language": detected_lang,
            "cues": cues,
        }

        first_moment = moments[0]
        return json.dumps({
            "status": "success",
            "title": title,
            "channel": channel,
            "raw_snippet_path": "",
            "subtitle_path": sub_path,
            "subtitle_en_path": en_sub_path if en_sub_path != sub_path else "",
            "subtitle_language": subtitle_language,
            "subtitle_is_manual": bool(subtitle_is_manual),
            "detected_language": detected_lang,
            "transcript_text": full_transcript,
            "content_analyzed": bool(cues),
            "clip_duration_sec": int(clip_duration),
            "chosen_timestamp_sec": first_moment["start_sec"],
            "offset_in_snippet": first_moment["offset_in_snippet"],
            "reason": first_moment["reason"],
            "hook_title": first_moment.get("hook_title", ""),
            "summary": first_moment.get("summary", ""),
            "why_viral": first_moment.get("why_viral", ""),
            "viral_score": first_moment.get("viral_score", 70),
            "social_title": first_moment.get("social_title", ""),
            "duration": duration,
            "clips": moments,
        })
    except Exception as exc:
        return json.dumps({
            "status": "error",
            "message": _friendly_video_error(str(exc), stage="metadata"),
            "detail": traceback.format_exc(),
        })


def download_clips_for_moments(url, output_dir, moments_json, clip_duration_sec=20, target_height=1080, audio_lang="original"):
    # type: (str, str, str, int, int, str) -> str
    """
    Fast Stage-2 downloader: reuses cached info and downloads ONLY the chosen moment windows
    matched to the user's selected quality (480p / 720p / 1080p) and audio_lang ('original'/'en'/'hi').
    """
    try:
        os.makedirs(output_dir, exist_ok=True)
        clean_url = _normalize_url(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": _friendly_video_error("", stage="download")})

        try:
            clip_duration = max(8.0, min(float(clip_duration_sec), 182.0))
        except Exception:
            clip_duration = 20.0

        moments = json.loads(moments_json) if moments_json else []
        cached = _MEM_INFO_CACHE.get(clean_url)
        if cached and (time.time() - cached.get("ts", 0) < 600):
            info = cached.get("info")
            duration = float(cached.get("duration") or 0)
            title = cached.get("title", "Video")
            channel = cached.get("channel", "Creator")
            orig_lang = str(cached.get("detected_language") or (info or {}).get("language") or "")
        else:
            info, meta_err = _extract_info(clean_url)
            if not info:
                return json.dumps({"status": "error", "message": _friendly_video_error(meta_err, stage="metadata")})
            duration = float(info.get("duration") or 0)
            title = info.get("title", "Video")
            channel = info.get("channel") or info.get("uploader") or "Creator"
            orig_lang = str(info.get("language") or "")

        raw_path = os.path.join(output_dir, "raw_snippet.mp4")
        dl_err, vpart_path, apart_path, used_windowed, remote_specs = _download_video(
            clean_url,
            raw_path,
            initial_info=info,
            moments=moments,
            clip_duration=clip_duration,
            force_windowed=True,
            target_height=int(target_height or 1080),
            audio_lang=str(audio_lang or "original"),
            orig_lang=orig_lang
        )
        # Drop large info dict cache once stream resolution completes
        _MEM_INFO_CACHE.pop(clean_url, None)

        if remote_specs:
            return json.dumps({
                "status": "success",
                "title": title,
                "channel": channel,
                "raw_snippet_path": "",
                "raw_video_path": "",
                "raw_audio_path": "",
                "windowed_mode": False,
                "remote_window_fallback": True,
                "remote_specs": remote_specs,
                "duration": duration,
                "clips": moments,
            })

        actual_path = raw_path
        if not used_windowed and not vpart_path and (not os.path.exists(actual_path) or os.path.getsize(actual_path) == 0):
            candidates = []
            for f in os.listdir(output_dir):
                fp = os.path.join(output_dir, f)
                if os.path.isfile(fp) and not fp.endswith((".vtt", ".srt", ".json3", ".part")) and os.path.getsize(fp) > 0:
                    candidates.append(fp)
            if candidates:
                actual_path = max(candidates, key=os.path.getsize)

        if not used_windowed and not vpart_path and (not os.path.exists(actual_path) or os.path.getsize(actual_path) == 0):
            return json.dumps({"status": "error", "message": _friendly_video_error(dl_err, stage="download")})

        if used_windowed and moments and moments[0].get("window_video_path"):
            actual_path = moments[0]["window_video_path"]

        return json.dumps({
            "status": "success",
            "title": title,
            "channel": channel,
            "raw_snippet_path": actual_path,
            "raw_video_path": vpart_path,
            "raw_audio_path": apart_path,
            "windowed_mode": bool(used_windowed),
            "duration": duration,
            "clips": moments,
        })
    except Exception as exc:
        return json.dumps({
            "status": "error",
            "message": _friendly_video_error(str(exc), stage="download"),
            "detail": traceback.format_exc(),
        })
