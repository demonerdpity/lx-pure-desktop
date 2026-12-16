"""Retrieve the exact public miniaudio header used by the allowlisted local/CI build."""
import hashlib,pathlib,urllib.request
repo=pathlib.Path(__file__).resolve().parents[1]
target=repo/'native/vendor/miniaudio.h'
commit='9634bedb5b5a2ca38c1ee7108a9358a4e233f14d'
expected='ac7af4de748b7e26b777f37e01cee313a308a7296a3eb080e2906b320cc55c89'
if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest()==expected:
    print('Pinned miniaudio source already verified')
else:
    url=f'https://raw.githubusercontent.com/mackron/miniaudio/{commit}/miniaudio.h'
    with urllib.request.urlopen(url,timeout=35) as f: data=f.read(5*1024*1024)
    assert hashlib.sha256(data).hexdigest()==expected,'unexpected miniaudio file'
    target.parent.mkdir(parents=True,exist_ok=True)
    target.write_bytes(data)
    print('Verified pinned miniaudio source',commit)
