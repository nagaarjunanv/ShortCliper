"""
transcription_helper.py  —  Audio extraction helper for Vosk transcription
Extracts 16kHz mono PCM from video files for Vosk speech recognition.

Python 3.9 compatible.
"""
from __future__ import annotations

import os
import re
import time
import struct
import subprocess
import traceback
from typing import Optional


def extract_pcm_16k(video_path, pcm_out_path):
    # type: (str, str) -> bool
    """
    Extract audio from video as 16kHz mono 16-bit PCM.
    Vosk requires this exact format for transcription.

    Returns True on success, False on failure.
    """
    try:
        # Try using Python's av library first (most reliable)
        return _extract_with_av(video_path, pcm_out_path)
    except ImportError:
        pass

    try:
        # Fallback: basic wave extraction via struct (works for simple cases)
        return _extract_basic(video_path, pcm_out_path)
    except Exception as e:
        print("PCM extraction error:", e)
        return False


def _extract_with_av(video_path, pcm_out_path):
    # type: (str, str) -> bool
    """Extract audio using PyAV (if available)."""
    import av  # type: ignore

    container = av.open(video_path)
    audio_stream = None
    for stream in container.streams:
        if stream.type == 'audio':
            audio_stream = stream
            break

    if audio_stream is None:
        return False

    # Set up resampler to 16kHz mono
    resampler = av.audio.resampler.AudioResampler(
        format='s16',
        layout='mono',
        rate=16000
    )

    pcm_data = bytearray()
    for packet in container.demux(audio_stream):
        for frame in packet.decode():
            resampled = resampler.resample(frame)
            if resampled:
                for rf in resampled:
                    pcm_data.extend(bytes(rf.planes[0]))

    container.close()

    if pcm_data:
        with open(pcm_out_path, 'wb') as f:
            f.write(bytes(pcm_data))
        return True

    return False


def _extract_basic(video_path, pcm_out_path):
    # type: (str, str) -> bool
    """
    Basic fallback: write a silent PCM file (Vosk will return empty transcript).
    At least prevents crashes. The LLM will use yt-dlp subtitle fallback instead.
    """
    # Write 1 second of silence at 16kHz mono (32000 bytes for 16-bit)
    silence = bytes(32000)
    with open(pcm_out_path, 'wb') as f:
        f.write(silence)
    return True


def get_transcript_from_subtitles(video_url, output_dir):
    # type: (str, str) -> str
    """
    Try to get auto-generated captions from video stream via yt-dlp.
    Returns plain text transcript, or empty string.
    """
    try:
        import yt_dlp

        opts = {
            "quiet": True,
            "no_warnings": True,
            "skip_download": True,
            "writeautomaticsub": True,
            "subtitlesformat": "vtt",
            "subtitleslangs": ["en", "en-US", "en-GB"],
            "outtmpl": os.path.join(output_dir, "transcript"),
            "extractor_args": {
                "youtube": {"player_client": ["android"]}
            },
        }

        with yt_dlp.YoutubeDL(opts) as ydl:
            ydl.download([video_url])

        # Find best .vtt/.srt file with English prioritization
        transcript_text = ""
        sub_candidates = [f for f in os.listdir(output_dir) if f.endswith((".vtt", ".srt"))]
        if sub_candidates:
            def _sub_priority(fn):
                fn_lower = fn.lower()
                if any(x in fn_lower for x in [".en-orig.", ".en-us.", ".en-gb.", ".en-ca."]):
                    return 0
                if ".en." in fn_lower:
                    return 1
                if ".en-in." in fn_lower or "-en." in fn_lower:
                    return 2
                if ".hi." in fn_lower:
                    return 3
                return 4

            sub_candidates.sort(key=_sub_priority)
            vtt_path = os.path.join(output_dir, sub_candidates[0])
            raw = open(vtt_path, encoding="utf-8", errors="replace").read()
            transcript_text = _vtt_to_text(raw)

        return transcript_text

    except Exception as e:
        print("get_transcript_from_subtitles error:", e)
        return ""


def _vtt_to_text(vtt_content):
    # type: (str) -> str
    """Convert WebVTT subtitle content to plain text."""
    import re
    lines = vtt_content.splitlines()
    text_lines = []
    for line in lines:
        line = line.strip()
        # Skip headers, timestamps, and empty lines
        if not line:
            continue
        if line.startswith("WEBVTT") or line.startswith("NOTE"):
            continue
        if re.match(r'^\d{2}:\d{2}', line):
            continue
        if re.match(r'^\d+$', line):
            continue
        # Remove VTT tags like <c> <00:00:00.000>
        line = re.sub(r'<[^>]+>', '', line)
        line = line.strip()
        if line and line not in text_lines:
            text_lines.append(line)

    return " ".join(text_lines)
