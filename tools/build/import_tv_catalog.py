"""Import pinned, data-only CleanYourTV profiles. No shell scripts are extracted or run."""
import hashlib
import json
import re
import tarfile
from dependencies import ROOT, pinned

REV = '1c3254d68d3f0e530de8d31e0076d179cd578ab9'
DIGEST = '480dd0bec5f6d592be789f86254155a2447ea053ebaa5295320a57d3069d4b2f'
URL = 'https://codeload.github.com/Gathin23/cleanyourtv/tar.gz/' + REV
OUT = ROOT / 'build/catalog/cleanyourtv'
NAME = re.compile(r'[a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+')

# Only interpret numbers directly attached to an Android or Google TV version.
# A Fire OS release, marketing year, screen resolution or firmware ID is not an API level.
VERSION = re.compile(r'\b(?:Android(?: TV)?|Google TV) (\d+(?:\.\d+)*(?:(?: and | / |, )\d+(?:\.\d+)*)?)(?![\w.])')
MIN_API = 24
APIS = {"4.4":19, "5":21, "5.0":21, "5.1":22, "6":23, "6.0":23, "7":24, "7.0":24, "7.1":25, "8":26, "8.0":26, "8.1":27, "9":28,
        "10":29, "11":30, "12":31, "13":33, "14":34}


def versions(text):
    result = set()
    for group in VERSION.findall(text):
        for token in re.split(' and | / |, ', group):
            value = '.'.join(token.split('.')[:2])
            if value not in APIS:
                raise ValueError(f"Review Android version {token!r} in {text!r}")
            result.add(APIS[value])
    return sorted(result)


def require(ok, msg):
    if not ok:
        raise ValueError(msg)

def packages(text):
    result = {}
    for row in text.splitlines():
        name = row.partition('#')[0].strip()
        if name:
            require(NAME.fullmatch(name), 'Invalid package '+name)
            result[name] = None
    return list(result)

def build(archive, directory):
    files = {}
    with tarfile.open(archive, 'r:gz') as src:
        for entry in src:
            path = entry.name.partition('/')[2]
            if not (path == 'LICENSE' or re.fullmatch(r'examples/[a-z0-9_-]+/(?:debloat.txt|tv.json)',path)):
                continue
            require(entry.isfile() and 0 < entry.size < 512000 and path not in files, path)
            files[path] = src.extractfile(entry).read().decode('utf-8-sig')
    profiles = sorted(path.split('/')[1] for path in files if path.endswith('/tv.json'))
    require(len(profiles) == 548 and len(files) == 2*len(profiles)+1, 'Incomplete source')
    brands, lines, unique = set(), [], set()
    devices = []
    for slug in profiles:
        prefix = f'examples/{slug}/'
        meta = json.loads(files[prefix+'tv.json'])
        text = files[prefix+'debloat.txt']
        releases = versions(meta['os']) or versions(text.splitlines()[0])
        require(releases, 'Review OS for '+slug)
        if max(releases) < MIN_API:
            del files[prefix+'tv.json'], files[prefix+'debloat.txt']
            continue
        pkgs = packages(text)
        title = ' '.join(meta['tv'].split())
        brands.add(meta['brand'])
        # Keep the full notes and all comments beside the compact searchable index.
        header = ' '.join(' '.join([meta['brand'], meta['os'], title, text.splitlines()[0].lstrip('# ')]).split())
        row = '\t'.join([slug,title,header,','.join(pkgs)])
        require(title and pkgs and len(row)<16384, slug)
        devices.append('\t'.join([slug,' '.join(meta['brand'].split()),' '.join(meta['os'].split())]))
        lines.append(row)
        unique.update(pkgs)
    require(len(unique)<4096,'Increase ModelIndex pool')
    files['devices.tsv'] = '\n'.join(devices)+'\n'
    files['index.txt'] = '\n'.join(lines)+'\n'
    files['catalog.json'] = json.dumps(dict(source=URL, sha256=DIGEST, revision=REV, profiles=len(lines), minApi=MIN_API,
        brands=len(brands), uniquePackages=len(unique),
        metadataSha256=hashlib.sha256(files['devices.tsv'].encode()).hexdigest(),
        indexSha256=hashlib.sha256(files['index.txt'].encode()).hexdigest()), indent=2)+'\n'
    license_file = ROOT / 'src/main/assets/cleanyourtv/LICENSE'
    require(files.pop('LICENSE').encode() == license_file.read_bytes(), 'Review the catalog license')
    for path, content in files.items():
        dest = directory / path
        dest.parent.mkdir(parents=True, exist_ok=True)
        dest.write_bytes(content.encode())
    print(f"Prepared {len(lines)} offline TV profiles")


if __name__ == '__main__':
    build(pinned(REV + '.tar.gz', URL, DIGEST), OUT)
