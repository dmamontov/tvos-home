"""Cache build inputs only after verifying the pinned SHA-256 digest."""
import hashlib
from pathlib import Path
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[2]
CACHE = ROOT / 'builds' / 'dependencies'


def pinned(name, url, expected):
    CACHE.mkdir(parents=True, exist_ok=True)
    target = CACHE / name
    if not target.exists():
        with tempfile.TemporaryDirectory(dir=CACHE) as temp:
            path = Path(temp) / name
            subprocess.run(['curl', '-fsSL', '--proto', '=https', '--retry', '2', '-o', str(path), url], check=True)
            if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
                raise ValueError('Unexpected download: ' + name)
            path.replace(target)
    if hashlib.sha256(target.read_bytes()).hexdigest() != expected:
        raise ValueError('Unexpected cached dependency: ' + name)
    return target
