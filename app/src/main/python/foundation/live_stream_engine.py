"""
live_stream_engine.py  —  Live Stream chat monitoring & clipping
Monitors live chat comment velocity to detect viral clip moments.
Downloads live clips using pure Python native HLS downloader (NO ffmpeg required).

Python 3.9 compatible — no X | Y unions, no match statements.
"""
from __future__ import annotations

import json
import os
import re
import time
import math
import traceback
import urllib.parse
import urllib.request
import ssl
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from typing import Dict, List, Optional, Tuple, Any

import yt_dlp


# ─────────────────────────────────────────────────────────────────────────────
# SSL Context setup
# ─────────────────────────────────────────────────────────────────────────────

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

_SSL_CTX = _get_ssl_ctx()
_CHECKED_INFO_CACHE = {}  # URL/video-id -> metadata from the most recent preflight

_MOBILE_UA = (
    "Mozilla/5.0 (Linux; Android 12; Pixel 6) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/112.0.0.0 Mobile Safari/537.36"
)

_DESKTOP_UA = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
    "AppleWebKit/537.36 (KHTML, like Gecko) "
    "Chrome/131.0.0.0 Safari/537.36"
)

_IOS_UA = (
    "Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) "
    "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1"
)

# Resilient client fallback sequence: iOS and mweb bypass the aggressive bot check in 2025
_LIVE_CLIENT_CANDIDATES = [
    (["ios", "android", "mweb"], _IOS_UA),
    (["ios"], _IOS_UA),
    (["mweb"], _MOBILE_UA),
    (["android", "android_music"], _MOBILE_UA),
    (["tv_embedded"], _DESKTOP_UA),
    (["web_embedded"], _DESKTOP_UA),
]

def _find_cookie_file(hint_dir=None):
    # type: (Optional[str]) -> Optional[str]
    candidates = []
    if hint_dir:
        candidates.extend([
            os.path.join(hint_dir, "youtube_cookies.txt"),
            os.path.join(hint_dir, "cookies.txt"),
            os.path.join(os.path.dirname(hint_dir), "youtube_cookies.txt"),
            os.path.join(os.path.dirname(hint_dir), "cookies.txt"),
        ])
    for c in candidates:
        if os.path.isfile(c) and os.path.getsize(c) > 0:
            return c
    return None

def _extract_live_info_resilient(clean_url, hint_dir=None):
    # type: (str, Optional[str]) -> Tuple[Optional[Dict], str]
    cookie_path = _find_cookie_file(hint_dir)
    last_err = ""
    for clients, ua in _LIVE_CLIENT_CANDIDATES:
        opts = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "nocheckcertificate": True,
            "socket_timeout": 20,
            "retries": 2,
            "extractor_retries": 2,
            "extractor_args": {
                "youtube": {"player_client": clients}
            },
            "http_headers": {
                "User-Agent": ua,
                "Accept-Language": "en-US,en;q=0.9",
            }
        }
        if cookie_path:
            opts["cookiefile"] = cookie_path

        try:
            with yt_dlp.YoutubeDL(opts) as ydl:
                info = ydl.extract_info(clean_url, download=False)
            if info and (info.get("formats") or info.get("title")):
                return info, ""
        except Exception as e:
            last_err = str(e)
            continue

    return None, last_err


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
    u = url.strip()
    m_raw = re.match(r'^([A-Za-z0-9_-]{11})(?:[?&].*)?$', u)
    if m_raw:
        return m_raw.group(1)
    patterns = [
        r'youtu\.be/([A-Za-z0-9_-]{11})',
        r'[?&]v=([A-Za-z0-9_-]{11})',
        r'/live/([A-Za-z0-9_-]{11})',
        r'/shorts/([A-Za-z0-9_-]{11})',
        r'/embed/([A-Za-z0-9_-]{11})',
    ]
    for pat in patterns:
        m = re.search(pat, u)
        if m:
            return m.group(1)
    return None


def _normalize_url(url):
    # type: (str) -> Optional[str]
    vid = _extract_video_id(url.strip())
    return ("https://www.youtube.com/watch?v=" + vid) if vid else None


# ─────────────────────────────────────────────────────────────────────────────
# Live Stream 16:9 Preview Frame Fetcher
# ─────────────────────────────────────────────────────────────────────────────

def _download_preview_thumbnail(info, vid, output_dir):
    # type: (Optional[Dict], Optional[str], str) -> Optional[str]
    urls = []
    if info:
        if info.get("thumbnail"):
            urls.append(info.get("thumbnail"))
        thumbs = info.get("thumbnails") or []
        for t in reversed(thumbs):
            t_url = t.get("url")
            if t_url and t_url not in urls:
                urls.append(t_url)
    if vid:
        for res_name in ("maxresdefault.jpg", "sddefault.jpg", "hqdefault.jpg"):
            cand = "https://i.ytimg.com/vi/%s/%s" % (vid, res_name)
            if cand not in urls:
                urls.append(cand)

    thumb_path = os.path.join(output_dir, "live_preview_%s.jpg" % (vid or int(time.time())))
    for t_url in urls:
        try:
            req = urllib.request.Request(t_url, headers={"User-Agent": _DESKTOP_UA})
            resp = urllib.request.urlopen(req, timeout=10, context=_SSL_CTX)
            data = resp.read()
            if data and len(data) > 4000:
                with open(thumb_path, "wb") as f:
                    f.write(data)
                return thumb_path
        except Exception:
            continue
    return None


def fetch_live_preview(url, output_dir):
    # type: (str, str) -> str
    """
    Fetch a quick 16:9 frame from the live stream so the user can mark Human + Game regions.
    Tries 1 short HLS segment first (true live screen layout), falls back to stream thumbnail.
    """
    try:
        os.makedirs(output_dir, exist_ok=True)
        clean_url = _normalize_url(url)
        vid = _extract_video_id(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": "Please enter a valid live stream link"})

        info, err = _extract_live_info_resilient(clean_url, hint_dir=output_dir)
        title = (info.get("title") if info else None) or "Live Stream"

        ts_path = ""
        if info:
            formats = info.get("formats", [])
            preview_hls = []
            for fmt in formats:
                proto = fmt.get("protocol", "")
                f_url = fmt.get("url", "")
                if "m3u8" in proto or ".m3u8" in f_url or "manifest/hls" in f_url:
                    vcodec = fmt.get("vcodec") or ""
                    if vcodec == "none":
                        continue
                    height = int(fmt.get("height") or 0)
                    # Prefer 480p-720p for fast ~1.5s frame download while keeping 16:9 clarity
                    sweet_spot = 1 if (360 <= height <= 720) else 0
                    capped = height if height <= 720 else 720
                    preview_hls.append((sweet_spot, capped, f_url))

            preview_hls.sort(key=lambda x: (x[0], x[1]), reverse=True)
            cand_ts = os.path.join(output_dir, "preview_seg_%d.ts" % int(time.time() * 1000))
            for _, _, m3u8_url in preview_hls[:2]:
                try:
                    if os.path.exists(cand_ts):
                        os.remove(cand_ts)
                    ok = _download_native_hls_fragments(
                        m3u8_url=m3u8_url,
                        output_path=cand_ts,
                        target_duration_secs=3
                    )
                    if ok and os.path.isfile(cand_ts) and os.path.getsize(cand_ts) > 30000:
                        ts_path = cand_ts
                        break
                except Exception:
                    continue

        thumb_path = _download_preview_thumbnail(info, vid, output_dir) or ""

        if ts_path or thumb_path:
            return json.dumps({
                "status": "success",
                "video_path": ts_path,
                "thumb_path": thumb_path,
                "title": title,
            })

        msg = "Could not load stream preview frame"
        if err and ("bot" in err.lower() or "sign in" in err.lower()):
            msg = "Stream verification triggered while loading preview. Please check network or try again."
        return json.dumps({"status": "error", "message": msg})

    except Exception as e:
        return json.dumps({"status": "error", "message": str(e)})


# ─────────────────────────────────────────────────────────────────────────────
# Live Stream Validation
# ─────────────────────────────────────────────────────────────────────────────

def _friendly_live_error(raw_err, stage="live"):
    # type: (str, str) -> str
    low = (raw_err or "").lower()
    if any(k in low for k in ("confirm your age", "age-restricted", "age restricted", "inappropriate for some users")):
        return (
            "Age-Restricted Stream (18+)\n\n"
            "This broadcast is age-restricted and cannot be accessed without account sign-in.\n\n"
            "How to fix:\n"
            "• Try a public non-age-restricted live stream link."
        )
    if any(k in low for k in ("confirm you're not a bot", "not a bot", "429", "too many requests")):
        return (
            "Network Verification Triggered\n\n"
            "Your network was temporarily rate-limited.\n\n"
            "How to fix:\n"
            "• Switch between Wi-Fi and Mobile Data (or toggle Airplane Mode for 5s)\n"
            "• Wait 20 seconds and tap Retry."
        )
    if any(k in low for k in ("private", "members-only", "unavailable", "removed")):
        return (
            "Stream Unavailable\n\n"
            "This broadcast is private, members-only, or has ended.\n\n"
            "How to fix:\n"
            "• Make sure the stream is currently live and set to Public."
        )
    if any(k in low for k in ("timed out", "timeout", "connection", "ssl", "urlopen")):
        return (
            "Connection Timed Out\n\n"
            "Check your Wi-Fi / Mobile Data connection, disable any VPN, and try again."
        )
    if stage == "preview":
        return "Could not load stream preview frame. Check your internet connection and tap Retry."
    return "Could not connect to this live stream. Make sure the broadcast is live & public, or switch Wi-Fi / Mobile Data and retry."


def check_live_stream(url):
    # type: (str) -> str
    """
    Check if URL is a valid live stream and return stream info.
    Returns JSON: {status, is_live, title, channel, viewer_count}
    """
    try:
        clean_url = _normalize_url(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": "Invalid video stream URL"})

        info, err = _extract_live_info_resilient(clean_url)

        if not info:
            return json.dumps({"status": "error", "message": _friendly_live_error(err, stage="live")})

        # `was_live` identifies an archived stream and must NOT enter the live
        # capture path (otherwise a completed VOD can wait forever for chat).
        is_live = bool(info.get("is_live", False) or info.get("live_status") == "is_live")
        _CHECKED_INFO_CACHE[_extract_video_id(clean_url)] = {"at": time.time(), "info": info}
        return json.dumps({
            "status": "success",
            "is_live": is_live,
            "title": info.get("title", "Live Stream"),
            "channel": info.get("channel") or info.get("uploader") or "Unknown",
            "viewer_count": info.get("concurrent_view_count") or 0,
        })

    except Exception as e:
        return json.dumps({
            "status": "error",
            "message": str(e),
            "detail": traceback.format_exc()[:300],
        })


def consume_checked_info(url):
    """Consume a recent preflight metadata result to avoid a second VOD probe."""
    try:
        vid = _extract_video_id(url)
        item = _CHECKED_INFO_CACHE.pop(vid, None)
        if not item or time.time() - float(item.get("at", 0)) > 180:
            return None
        return item.get("info")
    except Exception:
        return None


# ─────────────────────────────────────────────────────────────────────────────
# Real-Time Live Chat Poller & Hype Detector
# ─────────────────────────────────────────────────────────────────────────────

class LiveChatMonitor:
    """
    Directly polls live chat actions and measures comment velocity.
    Detects comment spikes (hype moments) without requiring on-device LLM.
    """

    def __init__(self, url, window_secs=30, spike_multiplier=2.2):
        # type: (str, int, float) -> None
        self.raw_url = url
        self.video_id = _extract_video_id(url)
        self.window_secs = window_secs
        self.spike_multiplier = spike_multiplier

        self._comment_timestamps = deque()  # type: deque
        self._baseline_rate = 0.5  # comments per second (default baseline)
        self._is_running = False
        self._last_spike_time = 0.0
        self._total_comments_seen = 0
        self._seen_message_ids = set()  # type: set

        # Live chat continuation state
        self._api_key = None  # type: Optional[str]
        self._continuation = None  # type: Optional[str]
        self._innertube_context = None  # type: Optional[Dict]
        self._initialized = False
        self._consecutive_errors = 0

    def start(self):
        # type: () -> bool
        self._is_running = True
        return self._initialize_chat()

    def stop(self):
        # type: () -> None
        self._is_running = False

    def _initialize_chat(self):
        # type: () -> bool
        """Fetch the live chat page to extract initial data, API key & continuation."""
        if not self.video_id:
            return False

        chat_url = "https://www.youtube.com/live_chat?v=" + self.video_id
        try:
            req = urllib.request.Request(
                chat_url,
                headers={
                    "User-Agent": _DESKTOP_UA,
                    "Accept-Language": "en-US,en;q=0.9",
                }
            )
            resp = urllib.request.urlopen(req, timeout=10, context=_SSL_CTX)
            html = resp.read().decode("utf-8", "ignore")

            # 1. Extract INNERTUBE_API_KEY
            m_key = re.search(r'"INNERTUBE_API_KEY":\s*"([^"]+)"', html)
            if not m_key:
                m_key = re.search(r'INNERTUBE_API_KEY["\']?\s*:\s*["\']([^"\']+)["\']', html)
            if m_key:
                self._api_key = m_key.group(1)

            # 2. Extract continuation token
            m_cont = re.search(r'"continuation":\s*"([^"]+)"', html)
            if not m_cont:
                m_cont = re.search(r'"token":\s*"([^"]+)"', html)
            if m_cont:
                self._continuation = m_cont.group(1)

            # 3. Innertube client context
            self._innertube_context = {
                "client": {
                    "clientName": "WEB",
                    "clientVersion": "2.20250501.00.00",
                    "hl": "en",
                    "gl": "US",
                }
            }
            self._empty_polls = 0
            if not hasattr(self, "_keyword_timestamps"):
                self._keyword_timestamps = deque(maxlen=200)

            # 4. Count initial messages
            actions = re.findall(r'"liveChatTextMessageRenderer":\s*\{', html)
            if actions:
                count = len(actions)
                now = time.time()
                for _ in range(count):
                    self._comment_timestamps.append(now)
                self._total_comments_seen += count

            if self._api_key and self._continuation:
                self._initialized = True
                return True
            else:
                self._initialized = False
                return False

        except Exception as e:
            print("Chat initialization notice:", e)
            self._initialized = False
            return False

    def _fetch_next_actions(self):
        # type: () -> int
        """Fetch the next batch of live chat actions."""
        if not self._initialized or not self._api_key or not self._continuation:
            # Re-initialize if lost
            if not self._initialize_chat():
                return 0

        endpoint = (
            "https://www.youtube.com/youtubei/v1/live_chat/get_live_chat?key="
            + str(self._api_key)
        )

        body = json.dumps({
            "context": self._innertube_context or {
                "client": {"clientName": "WEB", "clientVersion": "2.20231201.00.00"}
            },
            "continuation": self._continuation,
        }).encode("utf-8")

        req = urllib.request.Request(
            endpoint,
            data=body,
            headers={
                "User-Agent": _DESKTOP_UA,
                "Content-Type": "application/json",
            }
        )

        try:
            resp = urllib.request.urlopen(req, timeout=8, context=_SSL_CTX)
            raw = resp.read().decode("utf-8", "ignore")
            data = json.loads(raw)

            # Extract new continuation token (scan all entries cleanly)
            cont_data = (
                data.get("continuationContents", {})
                .get("liveChatContinuation", {})
            )
            continuations = cont_data.get("continuations", [])
            next_cont = None
            for cent in continuations:
                if not isinstance(cent, dict):
                    continue
                c_info = (
                    cent.get("invalidationContinuationData")
                    or cent.get("timedContinuationData")
                    or cent.get("reloadContinuationData")
                    or cent.get("liveChatReplayContinuationData")
                )
                if c_info and c_info.get("continuation"):
                    next_cont = c_info.get("continuation")
                    break
            if next_cont:
                self._continuation = next_cont
            elif not continuations:
                self._initialized = False

            # Extract actions and hype keyword hits
            actions = cont_data.get("actions", [])
            new_msgs = 0
            hype_hits = 0
            for a in actions:
                item = a.get("addChatItemAction", {}).get("item", {})
                msg_renderer = item.get("liveChatTextMessageRenderer") or item.get("liveChatPaidMessageRenderer")
                if msg_renderer:
                    mid = msg_renderer.get("id")
                    if mid and mid in self._seen_message_ids:
                        continue
                    if mid:
                        self._seen_message_ids.add(mid)
                        if len(self._seen_message_ids) > 1000:
                            self._seen_message_ids.clear()
                    new_msgs += 1
                    try:
                        runs = msg_renderer.get("message", {}).get("runs", [])
                        txt = " ".join(r.get("text", "") for r in runs if isinstance(r, dict)).lower()
                        if any(k in txt for k in (
                            "op", "gg", "clutch", "wtf", "omg", "bhai", "lol", "bro",
                            "clip", "insane", "no way", "rip", "fire", "wait", "crazy"
                        )) or any(e in txt for e in ("🔥", "😱", "🤯", "💀", "😂", "❤️", "🎉")):
                            hype_hits += 1
                    except Exception:
                        pass

            self._last_hype_keyword_hits = hype_hits
            if new_msgs == 0:
                self._empty_polls = getattr(self, "_empty_polls", 0) + 1
                if self._empty_polls >= 5:
                    # Refresh continuation token cleanly if chat stalls silently
                    self._initialized = False
                    self._empty_polls = 0
            else:
                self._empty_polls = 0

            self._consecutive_errors = 0
            return new_msgs

        except Exception:
            self._consecutive_errors = getattr(self, "_consecutive_errors", 0) + 1
            if self._consecutive_errors >= 2:
                self._initialized = False
                self._consecutive_errors = 0
            return 0

    def poll_chat(self):
        # type: () -> str
        """
        Poll live chat once. Computes comment rate, hype level, and spike detection
        with an asymmetric baseline so viral spikes NEVER permanently inflate baseline.
        """
        try:
            self._last_hype_keyword_hits = 0
            new_count = self._fetch_next_actions()
            now = time.time()

            # Record timestamps for new comments & hype keyword reactions
            for _ in range(new_count):
                self._comment_timestamps.append(now)
                self._total_comments_seen += 1

            if not hasattr(self, "_keyword_timestamps"):
                self._keyword_timestamps = deque(maxlen=200)
            for _ in range(getattr(self, "_last_hype_keyword_hits", 0)):
                self._keyword_timestamps.append(now)

            # Prune timestamps older than window
            cutoff = now - self.window_secs
            while self._comment_timestamps and self._comment_timestamps[0] < cutoff:
                self._comment_timestamps.popleft()
            while self._keyword_timestamps and self._keyword_timestamps[0] < cutoff:
                self._keyword_timestamps.popleft()

            # Current rate (comments per second)
            comments_in_window = len(self._comment_timestamps)
            keyword_hits_in_window = len(self._keyword_timestamps)
            current_rate = comments_in_window / max(self.window_secs, 1)

            # Asymmetric EMA: update baseline ONLY on calm/normal chat (never inflate from spikes!)
            if self._baseline_rate <= 0.05:
                self._baseline_rate = min(max(current_rate * 0.65, 0.12), 1.5)
            elif current_rate <= self._baseline_rate * 1.35:
                target_base = max(current_rate, 0.08)
                self._baseline_rate = 0.80 * self._baseline_rate + 0.20 * target_base
            else:
                # Active surge: gently decay baseline rather than ratcheting up so future spikes always trigger!
                self._baseline_rate = max(0.08, self._baseline_rate * 0.985)

            cooldown_elapsed = (now - self._last_spike_time) > 28.0

            # Hype level: 0 to 100% (velocity relative to calm baseline + hype reaction bonus)
            ratio = current_rate / max(self._baseline_rate * 2.2, 0.15)
            kw_bonus = min(22, keyword_hits_in_window * 4)
            base_floor = 8 if comments_in_window > 0 else 0
            hype = min(100, max(base_floor, int(ratio * 100) + kw_bonus))

            # Detect repeatable viral spikes whenever rate surges OR hype hits threshold after cooldown
            is_spike = cooldown_elapsed and (
                (comments_in_window >= 3 and current_rate >= max(self._baseline_rate * self.spike_multiplier, 0.28))
                or (comments_in_window >= 5 and hype >= 78)
                or (keyword_hits_in_window >= 4 and comments_in_window >= 4)
            )

            if is_spike:
                self._last_spike_time = now

            return json.dumps({
                "status": "success",
                "new_comments": new_count,
                "total_comments": self._total_comments_seen,
                "comments_in_window": comments_in_window,
                "current_rate": round(current_rate, 2),
                "baseline_rate": round(self._baseline_rate, 2),
                "hype_level": hype,
                "is_spike": is_spike,
                "spike_message": "VIRAL MOMENT DETECTED! Chat is on fire!" if is_spike else "",
            })

        except Exception as e:
            return json.dumps({
                "status": "error",
                "message": str(e),
                "hype_level": 0,
                "is_spike": False,
            })


# ─────────────────────────────────────────────────────────────────────────────
# Global Monitor Instance
# ─────────────────────────────────────────────────────────────────────────────

_active_monitor = None  # type: Optional[LiveChatMonitor]


def start_monitoring(url):
    # type: (str) -> str
    global _active_monitor
    try:
        vid = _extract_video_id(url)
        if not vid:
            return json.dumps({
                "status": "error",
                "message": "Invalid video stream link. Please provide a valid live stream URL."
            })
        _active_monitor = LiveChatMonitor(url)
        init_ok = _active_monitor.start()
        if not init_ok:
            return json.dumps({
                "status": "error",
                "message": "Live chat is not available on this stream (it may be offline or live chat is disabled)."
            })
        return json.dumps({"status": "success", "message": "Monitoring started"})
    except Exception as e:
        return json.dumps({"status": "error", "message": str(e)})


def poll_chat():
    # type: () -> str
    global _active_monitor
    if _active_monitor is None:
        return json.dumps({
            "status": "error",
            "message": "No active monitor",
            "hype_level": 0,
            "is_spike": False,
        })
    return _active_monitor.poll_chat()


def stop_monitoring():
    # type: () -> str
    global _active_monitor
    if _active_monitor:
        _active_monitor.stop()
        _active_monitor = None
    return json.dumps({"status": "success"})


# ─────────────────────────────────────────────────────────────────────────────
# Native HLS Live Clip Downloader (NO FFMPEG REQUIRED)
# ─────────────────────────────────────────────────────────────────────────────

def _download_native_hls_fragments(m3u8_url, output_path, target_duration_secs=20):
    # type: (str, str, int) -> bool
    """
    Downloads HLS fragments matching the exact target duration (10s, 20s, or 30s).
    If the live sliding window in the m3u8 manifest contains fewer fragments than needed,
    it automatically calculates the missing duration and steps backwards through CDN
    sequence numbers (/sq/<N>) to fetch past fragments from live DVR cache.
    All fragments are downloaded concurrently via ThreadPoolExecutor in <1.5 seconds,
    concatenated in strict chronological order, without needing ffmpeg.
    """
    try:
        target_dur = float(max(5, target_duration_secs))
        req = urllib.request.Request(m3u8_url, headers={"User-Agent": _MOBILE_UA})
        resp = urllib.request.urlopen(req, timeout=15, context=_SSL_CTX)
        content = resp.read().decode("utf-8", "ignore")

        lines = [line.strip() for line in content.splitlines() if line.strip()]

        # ONLY if this is a master playlist (does NOT contain #EXTINF:), follow to a media playlist.
        # If it already has #EXTINF:, it is a media playlist containing segment URLs (which may have .m3u8 in path).
        if not any(l.startswith('#EXTINF:') for l in lines):
            # If this master playlist uses separated audio track (#EXT-X-MEDIA:TYPE=AUDIO),
            # the #EXT-X-STREAM-INF video sub-playlist does NOT contain audio!
            # Bail cleanly so caller uses the muxed audio+video HLS format instead of silent video.
            if any(l.startswith('#EXT-X-MEDIA:') and 'TYPE=AUDIO' in l for l in lines):
                print("Master HLS uses demuxed audio; skipping video-only sub-playlist")
                return False

            variant_candidates = []
            for i, l in enumerate(lines):
                if l.startswith('#EXT-X-STREAM-INF:') and i + 1 < len(lines):
                    next_l = lines[i + 1]
                    if not next_l.startswith('#'):
                        bw_m = re.search(r'BANDWIDTH=(\d+)', l)
                        res_m = re.search(r'RESOLUTION=(\d+)x(\d+)', l)
                        bw = int(bw_m.group(1)) if bw_m else 0
                        vh = int(res_m.group(2)) if res_m else 0
                        # Strongly prefer Full HD 1080p (or highest <= 1080p), then highest bandwidth
                        capped_ok = 1 if (vh == 0 or vh <= 1080) else 0
                        variant_candidates.append((capped_ok, vh if vh <= 1080 else 720, bw, next_l))
            if variant_candidates:
                variant_candidates.sort(key=lambda x: (x[0], x[1], x[2]), reverse=True)
                chosen_sub = variant_candidates[0][3]
            else:
                sub_playlists = [
                    l for l in lines
                    if not l.startswith('#') and (l.endswith('.m3u8') or '.m3u8?' in l)
                ]
                chosen_sub = sub_playlists[-1] if sub_playlists else None

            if chosen_sub:
                sub_url = urllib.parse.urljoin(m3u8_url, chosen_sub)
                req = urllib.request.Request(sub_url, headers={"User-Agent": _MOBILE_UA})
                resp = urllib.request.urlopen(req, timeout=15, context=_SSL_CTX)
                content = resp.read().decode("utf-8", "ignore")
                lines = [line.strip() for line in content.splitlines() if line.strip()]
                m3u8_url = sub_url

        # Check for #EXT-X-MAP:URI="..." (fMP4/CMAF init segment)
        init_segment_url = None
        for l in lines:
            if l.startswith("#EXT-X-MAP:"):
                m_uri = re.search(r'URI=["\']([^"\']+)["\']', l)
                if m_uri:
                    init_segment_url = urllib.parse.urljoin(m3u8_url, m_uri.group(1))
                break

        # Parse fragments and their respective durations from #EXTINF:<dur>
        fragments = []  # list of (duration_sec, full_url)
        cur_dur = 2.0
        for l in lines:
            if l.startswith("#EXTINF:"):
                m_inf = re.search(r'#EXTINF:\s*([\d\.]+)', l)
                if m_inf:
                    try:
                        cur_dur = float(m_inf.group(1))
                    except Exception:
                        cur_dur = 2.0
            elif not l.startswith('#') and l:
                fragments.append((cur_dur, urllib.parse.urljoin(m3u8_url, l)))
                cur_dur = 2.0

        if not fragments:
            return False

        manifest_dur = sum(d for d, u in fragments)
        avg_dur = (manifest_dur / float(len(fragments))) if fragments else 2.0
        if avg_dur <= 0.1:
            avg_dur = 2.0

        # If manifest doesn't have enough duration (e.g. low-latency sliding window has only 5s)
        if manifest_dur < target_dur:
            missing_dur = target_dur - manifest_dur
            needed_count = int(math.ceil(missing_dur / avg_dur))
            first_url = fragments[0][1]
            earlier_fragments = []

            m_sq = re.search(r'/sq/(\d+)', first_url)
            if m_sq:
                cur_sq = int(m_sq.group(1))
                for k in range(needed_count, 0, -1):
                    past_sq = cur_sq - k
                    if past_sq >= 0:
                        past_url = re.sub(r'/sq/\d+', '/sq/%d' % past_sq, first_url)
                        earlier_fragments.append((avg_dur, past_url))
            else:
                m_gen = re.search(r'(/sq/|sq/|[-_])(\d+)(\.[a-zA-Z0-9]+|/|\b)', first_url)
                if m_gen:
                    prefix = m_gen.group(1)
                    cur_num = int(m_gen.group(2))
                    suffix = m_gen.group(3)
                    for k in range(needed_count, 0, -1):
                        past_num = cur_num - k
                        if past_num >= 0:
                            past_pat = '%s%d%s' % (prefix, past_num, suffix)
                            orig_pat = '%s%d%s' % (prefix, cur_num, suffix)
                            past_url = first_url.replace(orig_pat, past_pat)
                            earlier_fragments.append((avg_dur, past_url))

            all_fragments = earlier_fragments + fragments
        else:
            # Manifest has enough fragments: take only the most recent fragments
            # that sum up to target_duration_secs
            accum = 0.0
            chosen = []
            for d, u in reversed(fragments):
                chosen.append((d, u))
                accum += d
                if accum >= (target_dur - 0.2):
                    break
            chosen.reverse()
            all_fragments = chosen

        # Download all fragments in parallel for maximum speed (<1.5s total)
        def _fetch_single_fragment(item):
            # type: (Tuple[int, float, str]) -> Tuple[int, Optional[bytes]]
            idx, dur, u = item
            try:
                r = urllib.request.Request(u, headers={"User-Agent": _MOBILE_UA})
                data = urllib.request.urlopen(r, timeout=12, context=_SSL_CTX).read()
                return idx, data
            except Exception as fe:
                print("Fragment download failed:", fe)
                return idx, None

        tasks = [(i, d, u) for i, (d, u) in enumerate(all_fragments)]
        with ThreadPoolExecutor(max_workers=6) as executor:
            download_results = list(executor.map(_fetch_single_fragment, tasks))

        # Strictly sort chronologically by index
        download_results.sort(key=lambda x: x[0])

        with open(output_path, "wb") as out_f:
            if init_segment_url:
                try:
                    i_req = urllib.request.Request(init_segment_url, headers={"User-Agent": _MOBILE_UA})
                    i_resp = urllib.request.urlopen(i_req, timeout=15, context=_SSL_CTX)
                    init_data = i_resp.read()
                    if init_data:
                        out_f.write(init_data)
                except Exception as ie:
                    print("Error downloading init segment:", ie)

            for idx, chunk in download_results:
                if chunk:
                    out_f.write(chunk)

        return os.path.exists(output_path) and os.path.getsize(output_path) > 30000

    except Exception as e:
        print("HLS native download error:", e)
        return False


def download_live_clip(url, output_dir, duration_secs=20):
    # type: (str, str, int) -> str
    """
    Download the most recent N seconds from a live stream without ffmpeg.
    Uses pure Python HLS fragment extraction. Supports 10s, 20s, 30s clips.
    Returns JSON: {status, raw_snippet_path, title, channel, duration}
    """
    try:
        os.makedirs(output_dir, exist_ok=True)
        clean_url = _normalize_url(url)
        if not clean_url:
            return json.dumps({"status": "error", "message": "Invalid video stream URL"})

        # Clean old files (older than 2 minutes) to prevent disk filling
        now_ts = time.time()
        for f in os.listdir(output_dir):
            fp = os.path.join(output_dir, f)
            try:
                if os.path.isfile(fp) and (now_ts - os.path.getmtime(fp) > 120):
                    os.remove(fp)
            except Exception:
                pass

        raw_path = os.path.join(output_dir, "live_snippet_%d.ts" % int(now_ts * 1000))

        # ── Step 1: Extract stream metadata without downloading ───────────────
        info, err = _extract_live_info_resilient(clean_url, hint_dir=output_dir)

        if not info:
            return json.dumps({"status": "error", "message": _friendly_live_error(err, stage="live")})

        title = info.get("title", "Live Stream")
        channel = info.get("channel") or info.get("uploader") or "Live Creator"

        # ── Step 2: Find Highest Full HD MUXED (Video+Audio) HLS (.m3u8) URLs ──
        formats = info.get("formats", [])
        hls_candidates = []
        for fmt in formats:
            proto = fmt.get("protocol", "")
            f_url = fmt.get("url", "")
            if "m3u8" in proto or ".m3u8" in f_url or "manifest/hls" in f_url:
                height = int(fmt.get("height") or 0)
                vcodec = fmt.get("vcodec") or ""
                if vcodec == "none":
                    continue  # Never pick audio-only manifest
                acodec = fmt.get("acodec") or "none"
                has_audio = 1 if acodec not in ("none", "", None) else 0
                tbr = float(fmt.get("tbr") or fmt.get("vbr") or 0.0)
                capped_hd = 1 if (height <= 1080) else 0
                effective_h = height if height <= 1080 else 0
                # Priority: Muxed Audio+Video ALWAYS first -> <=1080p Full HD -> highest height -> bitrate
                hls_candidates.append((has_audio, capped_hd, effective_h, tbr, f_url))

        hls_candidates.sort(key=lambda x: (x[0], x[1], x[2], x[3]), reverse=True)

        # ── Step 3: Pure Python native HLS download (try highest muxed HD candidates in order) ──
        target_dur = int(duration_secs) if duration_secs else 20
        for _, _, _, _, candidate_m3u8 in hls_candidates[:4]:
            if os.path.exists(raw_path):
                try:
                    os.remove(raw_path)
                except Exception:
                    pass
            success = _download_native_hls_fragments(
                m3u8_url=candidate_m3u8,
                output_path=raw_path,
                target_duration_secs=target_dur
            )
            if success and os.path.exists(raw_path) and os.path.getsize(raw_path) > 30000:
                url_ts = _extract_url_timestamp(url)
                chosen_ts = url_ts if (url_ts and url_ts > 0) else 0
                if chosen_ts > 0:
                    m, s = divmod(chosen_ts, 60)
                    h, m = divmod(m, 60)
                    lbl = ("%02d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))
                    clip_reason = "Live moment at timestamp %s (%ds)" % (lbl, target_dur)
                else:
                    clip_reason = "Live chat velocity spike (%ds) — peak viral moment captured" % target_dur

                return json.dumps({
                    "status": "success",
                    "raw_snippet_path": raw_path,
                    "title": title,
                    "channel": channel,
                    "chosen_timestamp_sec": chosen_ts,
                    "offset_in_snippet": 0.0,
                    "reason": clip_reason,
                    "duration": float(target_dur),
                })

        # ── Step 4: Fallback to yt-dlp native muxed HD format ─────────────────
        cookie_path = _find_cookie_file(output_dir)
        for clients, ua in _LIVE_CLIENT_CANDIDATES[:3]:
            fallback_opts = {
                "quiet": True,
                "no_warnings": True,
                "skip_download": False,
                "outtmpl": raw_path,
                "format": "best[height<=1080][height>=720][vcodec!=none][acodec!=none][ext=mp4]/best[height<=1080][vcodec!=none][acodec!=none]/best[ext=mp4]/best",
                "overwrites": True,
                "socket_timeout": 30,
                "retries": 2,
                "extractor_args": {
                    "youtube": {"player_client": clients}
                },
                "http_headers": {
                    "User-Agent": ua,
                    "Accept-Language": "en-US,en;q=0.9",
                }
            }
            if cookie_path:
                fallback_opts["cookiefile"] = cookie_path
            try:
                with yt_dlp.YoutubeDL(fallback_opts) as ydl:
                    ydl.download([clean_url])
                if os.path.exists(raw_path) and os.path.getsize(raw_path) > 30000:
                    break
            except Exception:
                pass

        # Check if raw_path or any file was downloaded
        actual_path = raw_path
        if not os.path.exists(actual_path) or os.path.getsize(actual_path) == 0:
            candidates = [
                os.path.join(output_dir, f)
                for f in os.listdir(output_dir)
                if os.path.isfile(os.path.join(output_dir, f))
                and os.path.getsize(os.path.join(output_dir, f)) > 0
            ]
            if candidates:
                actual_path = max(candidates, key=os.path.getsize)

        if os.path.exists(actual_path) and os.path.getsize(actual_path) > 0:
            return json.dumps({
                "status": "success",
                "raw_snippet_path": actual_path,
                "title": title,
                "channel": channel,
                "chosen_timestamp_sec": 0,
                "offset_in_snippet": 0.0,
                "reason": "Live stream moment captured!",
                "duration": float(duration_secs),
            })

        return json.dumps({
            "status": "error",
            "message": "Could not capture live stream video stream. Please ensure stream is currently live.",
        })

    except Exception as e:
        return json.dumps({
            "status": "error",
            "message": str(e),
            "detail": traceback.format_exc()[:300],
        })
