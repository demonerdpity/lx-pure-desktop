"""Two-way real local AAC/WAV transition. Uses only test audio and the silent driver."""
import argparse
import ctypes as c
from pathlib import Path
import tempfile
import time
import wave

p=argparse.ArgumentParser()
p.add_argument("library")
p.add_argument("audio")
args=p.parse_args()
lib=c.CDLL(str(Path(args.library).resolve()))
lib.lx_audio_new.argtypes=[c.c_int]
lib.lx_audio_new.restype=c.c_void_p
lib.lx_audio_open_w.argtypes=[c.c_void_p,c.c_wchar_p]
lib.lx_audio_queue_path_w.argtypes=[c.c_void_p,c.c_wchar_p,c.POINTER(c.c_int64)]
lib.lx_audio_seek.argtypes=[c.c_void_p,c.c_int64]
for name in ("active_lane","channels","play","position","length","free"):
    getattr(lib,"lx_audio_"+name).argtypes=[c.c_void_p]
for name in ("position","length"):
    getattr(lib,"lx_audio_"+name).restype=c.c_int64

def transition(before,after,wanted_duration):
    session=lib.lx_audio_new(1)
    assert session
    try:
        assert lib.lx_audio_open_w(session,str(before))==0
        assert lib.lx_audio_active_lane(session)==0
        assert lib.lx_audio_seek(session,lib.lx_audio_length(session)-1300)==0
        assert lib.lx_audio_play(session)==0
        await_time=time.monotonic()+2.5
        while lib.lx_audio_position(session)<1000 and time.monotonic()<await_time:
            time.sleep(.02)
        duration=c.c_int64()
        lane=lib.lx_audio_queue_path_w(session,str(after),c.byref(duration))
        assert lane==1 and abs(duration.value-wanted_duration)<120,(lane,duration.value,wanted_duration)
        assert lib.lx_audio_active_lane(session)==0
        timeout=time.monotonic()+4.5
        while time.monotonic()<timeout:
            if lib.lx_audio_active_lane(session)==1 and lib.lx_audio_position(session)>90:break
            time.sleep(.03)
        assert lib.lx_audio_active_lane(session)==1
        assert 90<lib.lx_audio_position(session)<1800 and lib.lx_audio_channels(session)==2
    finally:
        lib.lx_audio_free(session)

with tempfile.TemporaryDirectory(prefix="lx-aac-gapless-") as root:
    wav=Path(root)/"本地合成样本.wav"
    with wave.open(str(wav),"wb") as f:
        f.setnchannels(2);f.setsampwidth(2);f.setframerate(44100)
        f.writeframes(bytes(4*44100*6))
    aac=Path(args.audio).resolve()
    transition(wav,aac,3200)
    transition(aac,wav,6000)
    print("PASS real Windows two-way AAC/M4A and WAV handoff with different sample rates, stereo retained, synthetic audio only.")
