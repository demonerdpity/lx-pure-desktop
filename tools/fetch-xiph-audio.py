"""Fetch checksum-pinned upstream Xiph reference sources into the build directory."""
import hashlib
import io
from pathlib import Path
import tarfile
from urllib.request import urlopen

base=Path(__file__).resolve().parents[1]/"build"/"official-xiph"
base.mkdir(parents=True,exist_ok=True)
assets=(
    ("ogg","libogg-1.3.6","xz","5c8253428e181840cd20d41f3ca16557a9cc04bad4a3d04cce84808677fa1061"),
    ("vorbis","libvorbis-1.3.7","xz","b33cc4934322bcbf6efcbacf49e3ca01aadbea4114ec9589d1b1e9d20f72954b"),
    ("opus","opus-1.6.1","gz","6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1"),
    ("opus","opusfile-0.12","gz","118d8601c12dd6a44f52423e68ca9083cc9f2bfe72da7a8c1acb22a80ae3550b"),
)
for family,name,compression,expected in assets:
    archive=base/(name+".tar."+compression)
    data=archive.read_bytes() if archive.is_file() else b""
    if hashlib.sha256(data).hexdigest()!=expected:
        with urlopen(f"https://downloads.xiph.org/releases/{family}/{archive.name}",timeout=30) as response:
            data=response.read(24_000_001)
        if hashlib.sha256(data).hexdigest()!=expected:
            raise RuntimeError(f"{name}: size or SHA-256 did not match the published checksum")
        archive.write_bytes(data)
    with tarfile.open(fileobj=io.BytesIO(data),mode="r:*") as bundle:
        for member in bundle.getmembers():
            if member.name.split("/")[0]!=name:
                raise RuntimeError("Unexpected archive root")
        bundle.extractall(base,filter="data")
    print(f"Verified official {name} {expected}")
