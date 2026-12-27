"""Run from project root with the directory containing the verified upstream tarballs."""
import sys, tarfile, hashlib, pathlib, gzip, struct, shutil
src = pathlib.Path(sys.argv[1])
assets = pathlib.Path('app/src/main/assets/ubuntu')
assets.mkdir(parents=True, exist_ok=True)
def checked(name, digest):
    path = src / name
    assert hashlib.sha256(path.read_bytes()).hexdigest() == digest
    return tarfile.open(path)
base = checked('ubuntu.tar.gz', '04207713ece899c3740823d33690441ad3a7f0ded1101aca744e2b0f37ac7ff2')
cli = checked('oc.tar.gz','0dfa90d9c80b232d017b6d14432306e47ed491eb9e99efdf2a8c2b4e261ee184')
with gzip.open(assets/'arm64.ubimg','wb',compresslevel=2) as dest:
    links = []
    def emit(path, item, source):
        assert not path.startswith('/') and '..' not in path.split('/')
        key = path.encode()
        kind = 1 if item.isdir() else 2 if item.issym() else 3 if item.mode & 0o111 else 4
        data = item.linkname.encode() if item.issym() else b''
        stream = source.extractfile(item) if kind >= 3 else None
        size = stream.seek(0,2) if stream else len(data)
        dest.write(struct.pack('>BHI', kind, len(key), size) + key)
        if stream:
            stream.seek(0)
            shutil.copyfileobj(stream,dest,1024*256)
        else: dest.write(data)
    for item in base:
        if item.issym(): links.append(item)
        else: emit(item.name,item,base)
    emit('usr/local/bin/opencode',cli.getmember('opencode'),cli)
    for item in links: emit(item.name,item,base)
    dest.write(bytes([0]))
