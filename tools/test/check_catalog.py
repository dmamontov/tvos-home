"""Read the packaged catalog, including the comments the user will actually see."""
import hashlib
import json
from pathlib import Path
import sys
from zipfile import ZipFile

if __name__ == "__main__":
    sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools/build"))
from import_tv_catalog import packages, REV, DIGEST, MIN_API, versions

def check(apk):
    with ZipFile(apk) as z:
        def read(p):
            return z.read('assets/cleanyourtv/'+p)
        meta=json.loads(read('catalog.json'))
        assert meta["minApi"] == MIN_API
        index=read('index.txt')
        assert meta['revision']==REV and meta['sha256']==DIGEST
        assert hashlib.sha256(index).hexdigest()==meta['indexSha256']
        metadata=read('devices.tsv')
        assert hashlib.sha256(metadata).hexdigest()==meta['metadataSha256']
        records={slug:(brand,os) for slug,brand,os in (line.split('\t') for line in metadata.decode().splitlines())}
        ids=set()
        brands=set()
        all_names=set()
        for line in index.decode().splitlines():
            slug,title,header,values=line.split('\t')
            assert slug not in ids
            ids.add(slug)
            base='examples/'+slug+'/'
            info=json.loads(read(base+'tv.json'))
            assert title==' '.join(info['tv'].split())
            text=read(base+'debloat.txt').decode()
            assert max(versions(info['os']) or versions(text.splitlines()[0]))>=MIN_API,slug
            names=packages(text)
            assert values.split(',')==names,slug
            assert records[slug]==(' '.join(info['brand'].split()),' '.join(info['os'].split()))
            brands.add(info['brand'])
            all_names.update(names)
        assert {p.split('/')[3] for p in z.namelist() if p.startswith('assets/cleanyourtv/examples/')} == ids
        assert len(ids)==meta['profiles'] and len(brands)==meta['brands']
        assert len(all_names)==meta['uniquePackages']
        assert len([p for p in z.namelist() if p.startswith('assets/cleanyourtv/examples/') and p.endswith('/debloat.txt')])==len(ids)
        assert b'Copyright' in read('LICENSE')
        print('Packaged TV catalog OK',len(ids),len(brands),len(all_names))
if __name__=='__main__':
    check(Path(sys.argv[1]))
