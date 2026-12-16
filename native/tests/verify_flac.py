"""Platform-independent smoke for the exact native playback bridge, with no device or network."""
import argparse,ctypes as c,time,os
p=argparse.ArgumentParser()
p.add_argument('library');p.add_argument('audio');args=p.parse_args()
l=c.CDLL(os.path.abspath(args.library))
l.lx_audio_new.argtypes=[c.c_int];l.lx_audio_new.restype=c.c_void_p
for x in ('pause','play','rate','channels','length','position','ended','free'):
    f=getattr(l,'lx_audio_'+x);f.argtypes=[c.c_void_p]
for x in ('length','position'):getattr(l,'lx_audio_'+x).restype=c.c_int64
l.lx_audio_open.argtypes=[c.c_void_p,c.c_char_p]
l.lx_audio_seek.argtypes=[c.c_void_p,c.c_int64]
v=l.lx_audio_new(1);assert v,'silent audio engine could not open'
try:
    code=l.lx_audio_open(v,os.path.abspath(args.audio).encode());assert code==0,code
    info=(l.lx_audio_rate(v),l.lx_audio_channels(v),l.lx_audio_length(v))
    print('decoder metadata:',info,flush=True)
    assert info[0]==96000 and info[1]==2 and 7950<=info[2]<=8050,info
    assert l.lx_audio_play(v)==0
    time.sleep(.7)
    pos=l.lx_audio_position(v);assert 400<pos<1900,pos
    assert l.lx_audio_seek(v,3750)==0
    time.sleep(.25)
    pos2=l.lx_audio_position(v);assert 3600<pos2<4900,pos2
    assert l.lx_audio_pause(v)==0
    before=l.lx_audio_position(v);time.sleep(.35);assert abs(l.lx_audio_position(v)-before)<70
    assert l.lx_audio_play(v)==0
    time.sleep(.3);assert l.lx_audio_position(v)>before+100
    print('PASS FLAC engine: real decode 96 kHz stereo, progress, seek, pause and resume',pos,pos2)
finally:
    l.lx_audio_free(v)
