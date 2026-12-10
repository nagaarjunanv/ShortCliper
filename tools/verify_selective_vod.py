"""Offline contract test for the selective VOD downloader integration."""
import json, os, sys, tempfile, types

stub = types.ModuleType('yt_dlp')
class DummyYDL: pass
stub.YoutubeDL = DummyYDL
sys.modules['yt_dlp'] = stub
sys.path.insert(0, os.path.join(os.path.dirname(__file__), '..', 'app', 'src', 'main', 'python'))
from foundation import clipper_engine
from foundation_adapter import download_selected_windows

calls = {}
original_download = clipper_engine._download_video

def fake_download(url, out_path, initial_info=None, moments=None, clip_duration=20.0,
                  force_windowed=False, target_height=1080, audio_lang='original', orig_lang=''):
    calls['force_windowed'] = force_windowed
    calls['target_height'] = target_height
    calls['audio_lang'] = audio_lang
    for i, moment in enumerate(moments or []):
        path = os.path.join(os.path.dirname(out_path), 'synthetic_window_%d.mp4' % i)
        with open(path, 'wb') as f: f.write(b'0' * 50000)
        moment['window_video_path'] = path
        moment['window_audio_path'] = ''
        moment['video_trim_start_ms'] = 0
        moment['audio_trim_start_ms'] = 0
        moment['offset_in_snippet'] = 1.25
    return (None, '', '', True, None)

try:
    clipper_engine._MEM_INFO_CACHE['https://www.youtube.com/watch?v=abcdefghijk'] = {
        'ts': __import__('time').time(),
        'info': {'id':'abcdefghijk','duration':3600,'language':'en','formats':[]},
        'duration':3600,'title':'Synthetic VOD','channel':'Test','detected_language':'en'
    }
    clipper_engine._download_video = fake_download
    with tempfile.TemporaryDirectory() as td:
        result = json.loads(download_selected_windows(
            'https://www.youtube.com/watch?v=abcdefghijk', td,
            json.dumps([{'start_sec':120,'end_sec':150},{'start_sec':600,'end_sec':630}]),
            30, 720, 'original'
        ))
        assert result['status'] == 'success', result
        assert result['windowed_mode'] is True, result
        assert len(result['clips']) == 2, result
        assert all(os.path.isfile(c['window_video_path']) for c in result['clips'])
        assert calls['force_windowed'] is True, calls
        assert calls['target_height'] == 720 and calls['audio_lang'] == 'original', calls
        assert result['clips'][0]['offset_in_snippet'] == 1.25
finally:
    clipper_engine._download_video = original_download
    clipper_engine._MEM_INFO_CACHE.pop('https://www.youtube.com/watch?v=abcdefghijk', None)

print('PASS: VOD selected-window adapter requests windowed download and returns per-clip files + source offsets')
