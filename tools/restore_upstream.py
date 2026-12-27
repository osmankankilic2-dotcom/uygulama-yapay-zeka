"""İsteğe bağlı üçüncü taraf kaynak arşivlerini özgün sürümleriyle indirir."""
from pathlib import Path
from urllib.request import urlopen
from hashlib import sha256

archives = {
    'proot.zip': ('https://github.com/termux/proot/archive/v5.1.107.105.zip', 'd41ccba799f2998b19f13b89cf1bcc756cdd1f264f8d74f41fbf6bcf77990971'),
    'talloc.tar.gz': ('https://www.samba.org/ftp/talloc/talloc-2.6.0.tar.gz', '26e4cfaaf37ef924b453079fcc08ef5deb612caf6579b11fe29ebedd6f60d93d')
}
for name, (url, expected) in archives.items():
    target = Path(__file__).resolve().parent / 'upstream' / name
    data = target.read_bytes() if target.exists() else urlopen(url, timeout=60).read()
    if sha256(data).hexdigest() != expected:
        raise ValueError(f'{name} SHA-256 doğrulaması başarısız')
    if not target.exists():
        target.write_bytes(data)
    print(name, 'doğrulandı')
