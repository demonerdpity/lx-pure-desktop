#!/usr/bin/env python3
"""Fetch a pinned upstream source snapshot and extract only the compiler's inputs."""
from pathlib import Path, PurePosixPath
import hashlib
import io
import re
import tarfile
import urllib.request

root = Path(__file__).resolve().parents[1]
version, commit, sha = (root / "native/vendor/QUICKJS-SOURCE.txt").read_text().strip().split()
if not re.fullmatch(r"[a-f0-9]{40}", commit) or not re.fullmatch(r"[a-f0-9]{64}", sha):
    raise SystemExit("invalid pinned QuickJS source reference")
destination = root / "build" / "quickjs-source"
requested = {
    "dtoa.c", "dtoa.h", "gen/repl.c", "gen/standalone.c", "gen/function_source.c",
    "libregexp.c", "libregexp.h", "libregexp-opcode.h", "libunicode.c", "libunicode.h",
    "libunicode-table.h", "quickjs.c", "quickjs.h", "quickjs-opcode.h",
    "quickjs-atom.h", "cutils.h", "list.h", "smallest_ctype.h", "compat/msvc/complex.h",
}
# Root-level C headers and gen headers may be necessary on different architectures.
need = {"dtoa.c", "libregexp.c", "libunicode.c", "quickjs.c", "quickjs.h"}
with urllib.request.urlopen("https://codeload.github.com/quickjs-ng/quickjs/tar.gz/" + commit, timeout=25) as response:
    archive = response.read(10_000_001)
if len(archive) > 10_000_000 or hashlib.sha256(archive).hexdigest() != sha:
    raise SystemExit("QuickJS upstream archive SHA-256 mismatch")
extracted = set()
with tarfile.open(fileobj=io.BytesIO(archive), mode="r:gz") as tar:
    for item in tar.getmembers():
        fields = PurePosixPath(item.name).parts
        if len(fields) < 2 or fields[0] != "quickjs-" + commit or ".." in fields:
            continue
        rel = "/".join(fields[1:])
        if rel not in requested and not (len(fields) == 2 and rel.endswith(".h")):
            continue
        if not item.isfile() or item.size > 5_000_000:
            raise SystemExit("unsupported entry in QuickJS archive")
        content = tar.extractfile(item).read()
        target = destination.joinpath(*fields[1:])
        target.parent.mkdir(exist_ok=True, parents=True)
        target.write_bytes(content)
        extracted.add(rel)
if not need.issubset(extracted):
    raise SystemExit("pinned archive missing C compilation inputs")
print("Verified pinned QuickJS-NG", version, sha)
