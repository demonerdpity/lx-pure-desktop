"""Real Windows Media Foundation decode of a generated, unprotected AAC/M4A fixture."""
import argparse
import ctypes as c
from pathlib import Path
import time

p = argparse.ArgumentParser()
p.add_argument("library")
p.add_argument("audio")
x = p.parse_args()
l = c.CDLL(str(Path(x.library).resolve()))
l.lx_audio_new.argtypes = [c.c_int]
l.lx_audio_new.restype = c.c_void_p
for suffix in ("pause", "play", "rate", "channels", "length", "position", "ended", "free"):
    getattr(l, "lx_audio_" + suffix).argtypes = [c.c_void_p]
for suffix in ("length", "position"):
    getattr(l, "lx_audio_" + suffix).restype = c.c_int64
l.lx_audio_open_w.argtypes = [c.c_void_p, c.c_wchar_p]
l.lx_audio_seek.argtypes = [c.c_void_p, c.c_int64]

v = l.lx_audio_new(1)
assert v, "silent audio engine could not start"
try:
    result = l.lx_audio_open_w(v, str(Path(x.audio).resolve()))
    assert result == 0, f"Media Foundation failed with code {result}"
    tracks = (l.lx_audio_rate(v), l.lx_audio_channels(v), l.lx_audio_length(v))
    print("AAC decoder metadata", tracks, flush=True)
    assert tracks[:2] == (48000, 2) and 3000 <= tracks[2] <= 3400, tracks
    assert l.lx_audio_play(v) == 0
    time.sleep(0.48)
    assert 220 < l.lx_audio_position(v) < 1800
    assert l.lx_audio_seek(v, 1550) == 0
    time.sleep(0.28)
    sample = l.lx_audio_position(v)
    assert 1480 <= sample <= 2450, sample
    assert l.lx_audio_pause(v) == 0
    before=l.lx_audio_position(v)
    time.sleep(0.28)
    assert abs(l.lx_audio_position(v)-before) < 70
    assert l.lx_audio_play(v) == 0
    time.sleep(0.28)
    assert l.lx_audio_position(v) > before+100
    print("PASS real Windows AAC/M4A decode, Unicode path, progress, seek, pause and resume", flush=True)
finally:
    l.lx_audio_free(v)
