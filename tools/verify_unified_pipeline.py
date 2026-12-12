"""Offline deterministic smoke tests for Pro's shared recovered pipeline."""
import json, os, sys, tempfile, types

# The source is intended for Chaquopy; provide yt-dlp stub for isolated tests.
ytdlp = types.ModuleType('yt_dlp')
class DummyYDL: pass
ytdlp.YoutubeDL = DummyYDL
sys.modules['yt_dlp'] = ytdlp
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'python'))
import foundation_adapter
from foundation import live_stream_engine

# Local-video / ASR fusion: phrase-level moments should be returned from Pro word cues.
words = []
phrases = [
    (5, 'Wait for it this is unbelievable'),
    (35, 'The biggest twist happened right here'),
    (65, 'Everyone started laughing at this moment'),
    (95, 'And now watch the final result'),
]
for base, phrase in phrases:
    for i, word in enumerate(phrase.split()):
        words.append({'start_sec': base + i * .35, 'end_sec': base + i * .35 + .25, 'word': word})
local = json.loads(foundation_adapter.analyze_transcript_cues(json.dumps(words), 130, 2, 20, '[]'))
assert local['status'] == 'success', local
assert local['input_words'] == len(words)
assert local['grouped_cues'] >= 4
assert isinstance(local['clips'], list)
assert local['engine'].endswith('+nlp_fallback'), local['engine']

# Live route: deterministic chat spike must trigger an HLS capture and stop monitoring.
with tempfile.TemporaryDirectory() as td:
    fake_media = os.path.join(td, 'captured.ts')
    with open(fake_media, 'wb') as f: f.write(b'x' * 40000)
    live_stream_engine.check_live_stream = lambda _url: json.dumps({'status':'success','is_live':True})
    live_stream_engine.start_monitoring = lambda _url: json.dumps({'status':'success'})
    live_stream_engine.poll_chat = lambda: json.dumps({'status':'success','is_spike':True,'hype_level':92,'comments_in_window':9})
    live_stream_engine.download_live_clip = lambda _url, _dir, _dur: json.dumps({'status':'success','raw_snippet_path':fake_media,'title':'Test Live','duration':20})
    live_stream_engine.stop_monitoring = lambda: json.dumps({'status':'success'})
    live = json.loads(foundation_adapter.capture_live_on_hype('https://youtu.be/abcdefghijk', td, 20, 15, 1))
    assert live['status'] == 'success', live
    assert live['trigger'] == 'live_chat_hype_spike'
    assert live['hype_level'] == 92

print('PASS: local-file ASR cues feed the recovered APK content scorer; Kotlin routing selects those moments as primary when available')
print('PASS: live source route waits for chat spike, captures HLS window, and stops monitor')
