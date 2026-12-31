"""Download what the catalogue has and we do not: get.py CATALOG. From the hub itself, as Crate does; checked by size and hash."""
import hashlib, json, subprocess, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import R
got = []
for e in json.load(open(sys.argv[1]))['firmwares']:
    h = e.get('sha256') or ''
    # (also what has its own installer page: the list has a patch for whoever picks such a file)
    if 'm-vave-fm-1' not in e['devices'] or not h or e.get('linkOnly') or (R / f'fw/{h}.fwsc').exists(): continue
    if not (e.get('pkg') or '').startswith('fw/'): print('no file', e['id']); continue
    t = R / f'tmp/w/{h}.part'
    r = subprocess.run(['curl', '-sSfL', '--max-time', '60', '--max-filesize', '2000000', '-o', str(t), '--', 'https://thefirmwarehub.com/' + e['pkg'].replace('+', '%2B')], capture_output=True, text=True)
    if r.returncode or hashlib.sha256(t.read_bytes()).hexdigest() != h: print('failed', e['id'], r.stderr.strip()[:100]); continue
    t.rename(R / f'fw/{h}.fwsc'); got.append(h); print('ok', e['id'])
(R / 'tmp/got.txt').write_text('\n'.join(got) + '\n')
