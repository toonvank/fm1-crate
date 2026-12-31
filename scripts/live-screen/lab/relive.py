"""Patch every firmware of the catalogue again: live/<sha12>.fwsc and its recipe in tmp/recipes7.json. relive.py CATALOG
A package that exists already must come out the same."""
import collections, hashlib, json, sys
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
import inject
from lab import R
stub = (R / 'inj/live.bin').read_bytes()
sites = {}
for f in ('tmp/sites2.raw', 'tmp/sites-new.raw', 'tmp/sites-3.raw'):
    for l in (R / f).read_text().splitlines() if (R / f).exists() else []:
        try: x = json.loads(l); sites[x['sha'][:12]] = x
        except ValueError: pass
usb = {}
for l in (R / 'tmp/addr.raw').read_text().splitlines() if (R / 'tmp/addr.raw').exists() else []:
    try: x = json.loads(l); usb[x['sha']] = x
    except ValueError: pass
def one(sha):
    h = sha[:12]; out = R / f'live7/{h}.fwsc'; tmp = R / f'tmp/w/{h}.fwsc'
    try:
        if h not in sites: raise inject.No('not analysed')
        if 'error' in sites[h]: raise inject.No('emulator: ' + sites[h]['error'][:40])
        if 'eps' not in usb.get(h, {}): raise inject.No('no USB addresses')
        _, _, rec = inject.main(R / f'fw/{sha}.fwsc', tmp, {**sites[h], 'usb': usb[h]}, stub)
    except inject.No as x: return sha, None, str(x)
    except Exception as x: return sha, None, 'BUG ' + type(x).__name__ + ' ' + str(x)[:60]
    was = out.read_bytes() if out.exists() else None; new = tmp.read_bytes(); w = 'new' if was is None else 'same' if was == new else 'differs'
    if w == 'new': tmp.rename(out)
    else: tmp.unlink()
    return sha, [hashlib.sha256(new).hexdigest(), rec], w
if __name__ == '__main__':
    shas = [e['sha256'] for e in json.load(open(sys.argv[1]))['firmwares'] if 'm-vave-fm-1' in e['devices'] and e.get('sha256') and (R / f"fw/{e['sha256']}.fwsc").exists()]
    with ProcessPoolExecutor(6) as p: r = list(p.map(one, shas, chunksize=8))
    print(collections.Counter(w for _, _, w in r).most_common())
    print(collections.Counter(w for _, x, w in r if not x).most_common(12))
    (R / 'tmp/w/v7/run.txt').write_text(''.join(s + '\n' for s, x, _ in r if x))
    json.dump({s: x for s, x, _ in r if x}, open(R / 'tmp/recipes7.json', 'w'), indent=0)
