"""Write synthetic, non-proprietary audio for the isolated Windows resource benchmark."""
from pathlib import Path
import struct
import sys
import wave

target=Path(sys.argv[1])
assert target.name=="gapless-bench-48k.wav" and target.parent.is_dir()
with wave.open(str(target),"wb") as audio:
    audio.setnchannels(2)
    audio.setsampwidth(2)
    audio.setframerate(48000)
    # Small, synthetic and bounded; silence is imposed again by the app's null device.
    one_second=b"".join(struct.pack("<hh", 20 if i%229<115 else -20, 20 if i%227<114 else -20)
                         for i in range(48000))
    for _ in range(35):
        audio.writeframes(one_second)
