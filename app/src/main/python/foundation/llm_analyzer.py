"""
llm_analyzer.py  —  On-device LLM viral moment analysis
Uses llama-cpp-python (CPU inference, GGUF models) via Chaquopy.

IMPORTANT: Python 3.9 compatible — no X | Y unions, no match statements.
"""
from __future__ import annotations

import os
import re
import time
import json
import random
import traceback
from typing import Optional, Dict, Any


# ─────────────────────────────────────────────────────────────────────────────
# LLM inference
# ─────────────────────────────────────────────────────────────────────────────

def _load_llm(model_path):
    # type: (str) -> Any
    """Load GGUF model via llama-cpp-python."""
    try:
        from llama_cpp import Llama
        llm = Llama(
            model_path=model_path,
            n_ctx=2048,
            n_threads=4,
            n_gpu_layers=0,  # CPU-only on Android (no GPU drivers for llama.cpp)
            verbose=False,
        )
        return llm
    except Exception as e:
        raise RuntimeError("Could not load LLM model: " + str(e))


def _run_inference(llm, prompt):
    # type: (Any, str) -> str
    """Run the LLM and return generated text."""
    output = llm(
        prompt,
        max_tokens=256,
        temperature=0.1,
        stop=["</json>", "\n\n\n"],
        echo=False,
    )
    return output["choices"][0]["text"].strip()


# ─────────────────────────────────────────────────────────────────────────────
# Transcript chunking
# ─────────────────────────────────────────────────────────────────────────────

def _chunk_transcript(transcript, max_chars=3000):
    # type: (str, int) -> str
    """Truncate transcript to fit in context window."""
    if len(transcript) <= max_chars:
        return transcript
    # Keep beginning and end (most viral moments are at start/dramatic reveals)
    half = max_chars // 2
    return transcript[:half] + "\n...[middle cut]...\n" + transcript[-half:]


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


def _clean_summary(text):
    # type: (str) -> str
    text = re.sub(r'\b(?:(\d{1,2}):)?([0-5]?\d):([0-5]\d)\b', ' ', text or '')
    text = re.sub(r'\s+', ' ', text).strip(" -:—|[]()")
    if len(text) > 180:
        text = text[:180].rsplit(" ", 1)[0] + "..."
    return text or "Content-rich moment from the video."


def _generate_social_title(hook, summary="", channel=""):
    # type: (str, str, str) -> str
    """Format a clicky social media post title with 3-4 viral hashtags."""
    base = hook.title() if hook else "Insane Viral Moment"
    if len(base) > 45:
        base = base[:45].rsplit(" ", 1)[0]
    tags = ["#Shorts", "#Viral", "#Trending", "#Reels", "#fyp"]
    if channel and len(channel) < 20:
        c = re.sub(r'[^A-Za-z0-9]', '', channel)
        if c:
            tags.insert(0, "#" + c)
    return "%s 😱🔥 %s" % (base, " ".join(tags[:4]))


# ─────────────────────────────────────────────────────────────────────────────
# Parse LLM response
# ─────────────────────────────────────────────────────────────────────────────

def _parse_response(text, duration, clip_duration_sec=20):
    # type: (str, float, float) -> Optional[Dict]
    """Extract single or multiple moment JSON from LLM response."""
    clip_dur = max(8, min(int(clip_duration_sec or 20), 62))

    def _score(value):
        try:
            score = int(float(value))
        except Exception:
            score = 0
        if 1 <= score <= 100:
            return score
        if 0.0 <= float(value or 0) <= 1.0:
            return int(round(float(value) * 100))
        return 0

    # Try multiple moments first
    moments_match = re.search(r'\[\s*\{.*\}\s*\]', text, re.DOTALL)
    if moments_match:
        try:
            arr = json.loads(moments_match.group())
            if isinstance(arr, list) and arr:
                parsed = []
                for item in arr:
                    if isinstance(item, dict) and "start_sec" in item:
                        st = max(0, min(int(item["start_sec"]), int(duration) - clip_dur if duration > clip_dur else 0))
                        hook = _clean_hook_title(item.get("hook_title", ""))
                        if not hook:
                            hook = "VIRAL MOMENT"
                        score = _score(item.get("viral_score", 0)) or 80
                        social = str(item.get("social_title", "")).strip()
                        if not social or len(social) < 8:
                            social = _generate_social_title(hook, str(item.get("summary", "")).strip())
                        parsed.append({
                            "start_sec": st,
                            "end_sec": min(st + clip_dur, int(duration)) if duration > 0 else st + clip_dur,
                            "hook_title": hook,
                            "reason": str(item.get("reason", "AI-selected viral highlight")),
                            "summary": str(item.get("summary", "")).strip(),
                            "why_viral": str(item.get("why_viral", "")).strip(),
                            "virality_score": round(score / 100.0, 3),
                            "viral_score": score,
                            "social_title": social,
                        })
                if parsed:
                    return {"moments": parsed, "status": "success", "engine": "llm"}
        except Exception:
            pass

    # Try single object
    json_match = re.search(r'\{[^{}]*"start_sec"[^{}]*\}', text, re.DOTALL)
    if json_match:
        try:
            obj = json.loads(json_match.group())
            start = int(obj.get("start_sec", 0))
            start = max(0, min(start, int(duration) - clip_dur if duration > clip_dur else 0))
            end = min(start + clip_dur, int(duration)) if duration > 0 else start + clip_dur
            hook = _clean_hook_title(obj.get("hook_title", ""))
            if not hook:
                hook = "VIRAL MOMENT"
            score = _score(obj.get("viral_score", 0)) or 80
            summary = str(obj.get("summary", "")).strip()
            why = str(obj.get("why_viral", "")).strip()
            social = str(obj.get("social_title", "")).strip() or _generate_social_title(hook, summary)
            return {
                "engine": "llm",
                "start_sec": start,
                "end_sec": end,
                "hook_title": hook,
                "reason": str(obj.get("reason", "AI-selected viral moment")),
                "summary": summary,
                "why_viral": why,
                "virality_score": round(score / 100.0, 3),
                "viral_score": score,
                "social_title": social,
                "moments": [{
                    "start_sec": start,
                    "end_sec": end,
                    "hook_title": hook,
                    "reason": str(obj.get("reason", "AI-selected viral moment")),
                    "summary": summary,
                    "why_viral": why,
                    "virality_score": round(score / 100.0, 3),
                    "viral_score": score,
                    "social_title": social,
                }]
            }
        except Exception:
            pass

    # Fallback: look for time mentions in text
    time_re = re.compile(r'(?:at\s+)?(\d{1,3})\s*(?:second|sec|s)\b', re.IGNORECASE)
    matches = time_re.findall(text)
    if matches:
        start = int(matches[0])
        start = max(0, min(start, int(duration) - clip_dur if duration > clip_dur else 0))
        return {
            "engine": "llm",
            "start_sec": start,
            "end_sec": start + clip_dur,
            "hook_title": "MUST WATCH MOMENT!",
            "reason": "AI identified this as the most engaging moment",
            "summary": "",
            "why_viral": "",
            "virality_score": 0.7,
            "viral_score": 70,
            "moments": [{
                "start_sec": start,
                "end_sec": start + clip_dur,
                "hook_title": "MUST WATCH MOMENT!",
                "reason": "AI identified this as the most engaging moment",
                "summary": "",
                "why_viral": "",
                "virality_score": 0.7,
                "viral_score": 70,
            }]
        }

    return None


def _nlp_viral_moments(context_text, duration_sec, count=1, exclude_timestamps=None):
    # type: (str, float, int, Optional[List[int]]) -> List[Dict]
    """
    Intelligent NLP-based multi-moment extractor.
    Extracts up to `count` non-overlapping viral moments (at least 35s apart)
    while preventing repetition of previously clipped moments.
    """
    count = max(1, min(int(count), 5))
    exclude_list = [int(x) for x in (exclude_timestamps or []) if int(x) >= 0]
    min_gap = 35
    time_re = re.compile(r'\b(?:(\d{1,2}):)?([0-5]?\d):([0-5]\d)\b')
    high_energy_re = re.compile(
        r'\b(omg|wtf|insane|crazy|bro|crying|died|dead|hilarious|peak|best part|goat|clutch|wait for it|look at|unbelievable|epic|fire|legendary)\b',
        re.IGNORECASE
    )

    scored_moments = {}  # type: Dict[int, Dict]

    lines = context_text.split("\n")
    for line in lines:
        matches = time_re.findall(line)
        if not matches:
            continue
        energy_count = len(high_energy_re.findall(line))
        exclamation_count = line.count("!") + line.count("?")

        for hrs, mins, secs in matches:
            ts = int(secs) + int(mins) * 60 + (int(hrs) * 3600 if hrs else 0)
            if ts <= 0 or (duration_sec > 0 and ts >= duration_sec - 15):
                continue
            bucket = (ts // 15) * 15
            if bucket not in scored_moments:
                scored_moments[bucket] = {"ts": ts, "score": 0, "sample": line.strip()}
            scored_moments[bucket]["score"] += 10 + (energy_count * 5) + (exclamation_count * 2)

    chosen = []

    def is_far(t, check_exclude=True):
        far_chosen = all(abs(t - c["start_sec"]) >= min_gap for c in chosen)
        if not check_exclude:
            return far_chosen
        far_excluded = all(abs(t - ex) >= min_gap for ex in exclude_list)
        return far_chosen and far_excluded

    if scored_moments:
        sorted_moments = sorted(scored_moments.values(), key=lambda x: x["score"], reverse=True)
        for best in sorted_moments:
            ts = best["ts"]
            if is_far(ts, check_exclude=True):
                start = max(0, ts - 3)
                end = min(start + 25, int(duration_sec)) if duration_sec > 0 else start + 25
                h, rem = divmod(ts, 3600)
                m, s = divmod(rem, 60)
                lbl = ("%02d:%02d:%02d" % (h, m, s)) if h else ("%02d:%02d" % (m, s))
                hook = _clean_hook_title(best["sample"])
                if not hook or len(hook) < 4:
                    hook = "WAIT FOR IT!"
                chosen.append({
                    "start_sec": start,
                    "end_sec": end,
                    "hook_title": hook,
                    "reason": "Peak audience reaction at %s" % lbl,
                    "summary": _clean_summary(best["sample"]),
                    "why_viral": "Strong emotional language and audience agreement around this timestamp.",
                    "virality_score": 0.92,
                    "viral_score": 92,
                    "social_title": _generate_social_title(hook, _clean_summary(best["sample"])),
                })
                if len(chosen) >= count:
                    break

    # Retention hook zones fallback
    fallback_ratios = [0.15, 0.40, 0.65, 0.25, 0.85, 0.50, 0.75, 0.30]
    # Rotate fallback ratios by existing excluded moments
    rot_offset = len(exclude_list) % len(fallback_ratios)
    fallback_ratios = fallback_ratios[rot_offset:] + fallback_ratios[:rot_offset]

    fallback_hooks = [
        "WAIT TILL THE END!",
        "THE BEST PART!",
        "YOU WON'T BELIEVE THIS!",
        "WATCH CLOSELY!",
        "INSANE MOMENT!"
    ]
    fb_idx = 0
    while len(chosen) < count and fb_idx < len(fallback_ratios):
        ratio = fallback_ratios[fb_idx]
        ts = int(duration_sec * ratio) if duration_sec > 60 else (fb_idx * 15)
        if duration_sec > 0:
            ts = max(0, min(ts, int(duration_sec) - 25))
        if is_far(ts, check_exclude=True) or not chosen:
            start = ts
            end = min(start + 25, int(duration_sec)) if duration_sec > 0 else start + 25
            m, s = divmod(ts, 60)
            hook_default = fallback_hooks[fb_idx % len(fallback_hooks)]
            chosen.append({
                "start_sec": start,
                "end_sec": end,
                "hook_title": hook_default,
                "reason": "High retention moment at %02d:%02d" % (m, s),
                "summary": "Highlight from the high-retention section at %02d:%02d." % (m, s),
                "why_viral": "It sits in a retention-friendly part of the video with a self-contained payoff.",
                "virality_score": 0.85,
                "viral_score": 78,
            })
        fb_idx += 1

    return chosen

    return chosen


def _nlp_viral_moment(context_text, duration_sec):
    # type: (str, float) -> Dict
    moments = _nlp_viral_moments(context_text, duration_sec, count=1)
    if moments:
        res = dict(moments[0])
        res["status"] = "success"
        res["moments"] = moments
        return res
    return {
        "status": "success",
        "start_sec": 10,
        "end_sec": 35,
        "hook_title": "VIRAL MOMENT!",
        "reason": "Default retention window",
        "virality_score": 0.75,
        "moments": [{
            "start_sec": 10,
            "end_sec": 35,
            "hook_title": "VIRAL MOMENT!",
            "reason": "Default retention window",
            "virality_score": 0.75,
        }]
    }


# ─────────────────────────────────────────────────────────────────────────────
# Public entry points (called from Kotlin / clipper_engine via Chaquopy)
# ─────────────────────────────────────────────────────────────────────────────

def find_viral_moments(transcript, duration_sec, model_path, count=1, exclude_timestamps=None,
                       clip_duration_sec=20, signals_text="", candidates=None):
    # type: (str, float, str, int, Any, int, str, Optional[List[Dict]]) -> str
    """
    Analyze a timed transcript with the local LLM (or NLP fallback) and return up to
    `count` viral moments. Each moment includes summary, why_viral and viral_score.
    `candidates` are pre-scored windows from the on-device content analyzer.
    """
    try:
        count = max(1, min(int(count), 5))
        try:
            clip_dur = int(clip_duration_sec)
        except Exception:
            clip_dur = 20
        clip_dur = max(8, min(clip_dur, 62))
        if not transcript or not transcript.strip():
            return json.dumps({"status": "error", "message": "Empty transcript"})

        exclude_list = []
        if exclude_timestamps:
            if isinstance(exclude_timestamps, str):
                for part in exclude_timestamps.split(","):
                    p = part.strip()
                    if p.isdigit():
                        exclude_list.append(int(p))
            elif isinstance(exclude_timestamps, (list, tuple)):
                exclude_list = [int(x) for x in exclude_timestamps if str(x).isdigit()]

        # Try LLM inference first if model path exists
        if model_path and os.path.exists(model_path):
            try:
                short_transcript = _chunk_transcript(transcript, max_chars=3200)
                candidate_block = ""
                if candidates:
                    lines = []
                    for c in candidates[:6]:
                        try:
                            lines.append(
                                "- start %ss | score %s | %s" % (
                                    int(c.get("start_sec", 0)),
                                    c.get("viral_score", ""),
                                    str(c.get("transcript_text", ""))[:260]
                                )
                            )
                        except Exception:
                            continue
                    if lines:
                        candidate_block = "Pre-scored candidate windows:\n" + "\n".join(lines) + "\n\n"

                prompt = (
                    "You are an expert short-form video editor. Below is a timestamped transcript of a video.\n"
                    "Choose the top %d moments that will work as a standalone %d-second vertical clip.\n"
                    "Rules: start exactly on a sentence boundary, avoid intros/outros, make the clip self-contained, "
                    "and prefer moments with emotion, conflict, a surprise, a specific number, or a clear payoff.\n\n"
                    "%s%s\n"
                    "Timestamped transcript:\n%s\n\n"
                    "Video duration: %d seconds.\n\n"
                    "Return ONLY a valid JSON list of %d objects, no markdown, no extra text:\n"
                    '[{"start_sec": <number>, "hook_title": "<3-6 word ALL CAPS hook>", '
                    '"reason": "<why you picked it>", "summary": "<1-2 sentence summary of what is actually said>", '
                    '"why_viral": "<specific reason it will retain viewers>", "viral_score": <55-99>}]'
                ) % (count, clip_dur, candidate_block, signals_text or "", short_transcript, int(duration_sec), count)

                llm = _load_llm(model_path)
                raw_text = _run_inference(llm, prompt)
                result = _parse_response(raw_text, duration_sec, clip_duration_sec=clip_dur)
                if result and result.get("moments") and result.get("engine") == "llm":
                    gap = max(15.0, clip_dur * 0.6)
                    filtered = [
                        m for m in result["moments"]
                        if all(abs(int(m.get("start_sec", 0)) - ex) >= gap for ex in exclude_list)
                    ]
                    if filtered:
                        return json.dumps({
                            "status": "success",
                            "engine": "llm",
                            "moments": filtered[:count]
                        })
            except Exception:
                pass

        # Intelligent NLP viral analysis (fallback only; the native content
        # analyzer is preferred when the model is unavailable).
        nlp_moments = _nlp_viral_moments(transcript, duration_sec, count, exclude_timestamps=exclude_list)
        return json.dumps({
            "status": "success",
            "engine": "nlp",
            "moments": nlp_moments
        })

    except Exception as exc:
        return json.dumps({
            "status": "error",
            "message": str(exc),
            "detail": traceback.format_exc(),
        })


def find_viral_moment(transcript, duration_sec, model_path, clip_duration_sec=20):
    # type: (str, float, str, int) -> str
    """Backward-compatible single-moment entry point."""
    res_str = find_viral_moments(
        transcript, duration_sec, model_path, count=1, clip_duration_sec=clip_duration_sec
    )
    try:
        obj = json.loads(res_str)
        if obj.get("status") == "success" and obj.get("moments"):
            first = obj["moments"][0]
            first["status"] = "success"
            return json.dumps(first)
    except Exception:
        pass
    return res_str
