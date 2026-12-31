"""The list of live screen patches again, for what The Firmware Hub has now: python3 -I scripts/live-screen/lab/update.py [--keep] [--no-list]
(--no-list: everything but step 6, so that a build that is running keeps the list it started with. CAT=file: another catalogue than the lab's tmp/catalog.json. The lab itself: setup.sh.)

Only what is new is worked on, so it takes minutes: a release that was looked at stays as it was found.
 1. the catalogue (--keep: the one that is there) and the packages it has and we do not (get.py)
 2. where each new one paints and has its USB packets (sites/, probe/src/bin/addr.rs)
 3. the patched package and its recipe (relive.py with inject.py: live7/, tmp/recipes7.json)
 4. the test, original beside patched (probe/src/bin/livetest.rs: tmp/v8-fast.raw; the rules: first.py)
 5. a second look for those whose sound or display differed (second.py)
 6. which pass (pick.py), and the list in the app and online (scripts/live-screen/generate.py)
Nothing is committed or sent anywhere: live-screen/patches.txt is read by the app once it is pushed."""
import hashlib, json, os, shutil, subprocess, sys, time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import R, CAT, CRATE, HERE
WORKERS = int(os.environ.get('WORKERS', '6'))


def lines(name):
    out = []
    for l in (R / name).read_text().splitlines() if (R / name).exists() else []:
        try: out.append(json.loads(l))
        except ValueError: pass
    return out


def tool(name, sha, into, env=None, wait=400):
    """One line of a tool's answer about a package, added to a file."""
    try:
        p = subprocess.run(['nice', '-n', '10', str(R / 'tools' / name), str(R / f'fw/{sha}.fwsc')] + ([str(R / f'live7/{sha[:12]}.fwsc')] if name.startswith('livetest') else []),
                           capture_output=True, text=True, timeout=wait, env={**os.environ, **(env or {})})
        got = [x for x in p.stdout.splitlines() if x.startswith('{')]
        r = json.loads(got[-1]) if got else {'error': 'no answer ' + p.stderr[-80:]}
    except subprocess.TimeoutExpired:
        r = {'error': f'took longer than {wait} s'}
    r['sha'] = sha[:12]
    with (R / into).open('a') as f: f.write(json.dumps(r) + '\n')
    return r


def main():
    t0 = time.time()
    if '--keep' not in sys.argv:
        new = CAT.with_name('fetched.json')
        subprocess.run(['curl', '-sSfL', '--max-time', '90', '-o', str(new), 'https://thefirmwarehub.com/catalog.json'], check=True)
        if len(json.load(open(new))['firmwares']) < 300: raise SystemExit('the catalogue is not whole')
        if CAT.exists(): shutil.copy(CAT, CAT.with_name('before.json'))
        new.replace(CAT)
    before = {e['id']: e.get('sha256') for e in json.load(open(CAT.with_name('before.json')))['firmwares']} if CAT.with_name('before.json').exists() else {}
    cat = [e for e in json.load(open(CAT))['firmwares'] if 'm-vave-fm-1' in e['devices'] and e.get('sha256')]
    changed = [e for e in cat if before and before.get(e['id']) != e['sha256']]
    print(len(cat), 'in the catalogue;', len(changed), 'new since the last one:', ', '.join(f"{e['name']} {e.get('version')}" for e in changed)[:600], flush=True)
    print(subprocess.run([sys.executable, '-I', str(HERE / 'get.py'), str(CAT)], capture_output=True, text=True).stdout.strip()[-600:], flush=True)
    have = [e['sha256'] for e in cat if (R / f"fw/{e['sha256']}.fwsc").exists()]
    # ---- 2
    seen = {x['sha'][:12] for f in ('tmp/sites2.raw', 'tmp/sites-new.raw', 'tmp/sites-3.raw') for x in lines(f) if 'sha' in x}
    usb = {x['sha'][:12] for x in lines('tmp/addr.raw') if 'sha' in x}
    with ThreadPoolExecutor(WORKERS) as p:
        a = list(p.map(lambda s: tool('sites', s, 'tmp/sites-3.raw'), [s for s in have if s[:12] not in seen]))
        b = list(p.map(lambda s: tool('addr', s, 'tmp/addr.raw'), [s for s in have if s[:12] not in usb]))
    print(len(a), 'looked at for where they paint,', len(b), 'for their USB packets', flush=True)
    # ---- 3 (in another process: relive reads those files when it starts)
    code = '''
import json, sys
sys.path.insert(0, %r)
import relive
p = relive.R / 'tmp/recipes7.json'; d = json.load(open(p)) if p.exists() else {}; n = 0
for s in json.loads(sys.argv[1]):
    if s in d: continue
    r = relive.one(s); print(' ', s[:12], r[2], flush=True)
    if r[1]: d[s] = r[1]; n += 1
json.dump(d, open(p, 'w'), indent=0); print(n, 'new patched packages')
''' % str(HERE)
    print(subprocess.run([sys.executable, '-I', '-c', code, json.dumps(have)], capture_output=True, text=True).stdout.strip()[-1500:], flush=True)
    rec = json.load(open(R / 'tmp/recipes7.json'))
    # ---- 4
    tested = {x['sha'] for f in ('tmp/v7-fast.raw', 'tmp/v8-fast.raw') for x in lines(f) if 'sha' in x}
    todo = [s for s in have if s in rec and s[:12] not in tested]
    with ThreadPoolExecutor(WORKERS) as p: rows = list(p.map(lambda s: tool('livetest', s, 'tmp/v8-fast.raw', {'FM1_IN_PER_MS': '12'}, 500), todo))
    print(len(rows), 'tested', flush=True)
    # ---- 5
    import second
    from first import harm
    looked = second.read()
    again = [x['sha'] for f in ('tmp/v7-fast.raw', 'tmp/v8-fast.raw') for x in lines(f)
             if 'sha' in x and x['sha'] in {s[:12] for s in have} and x['sha'] not in looked and harm(x) in ('its sound differs', 'its own screen differs')]
    for h in dict.fromkeys(again):
        second.look(h); print(' second look:', h, second.verdict(second.read()[h]) or 'passes', flush=True)
    if '--no-list' in sys.argv: print(round(time.time() - t0), 's, list not written'); return
    # ---- 6
    print(subprocess.run([sys.executable, '-I', str(HERE / 'pick.py')], capture_output=True, text=True).stdout.strip()[:2500], flush=True)
    g = subprocess.run([sys.executable, '-I', str(CRATE / 'scripts/live-screen/generate.py'), str(CAT), str(R / 'tmp/passed7.json'), str(R / 'inj/live.bin'), str(R / 'tmp/refused7.json')], capture_output=True, text=True)
    print((g.stdout + g.stderr).strip()[-500:])
    passed = json.load(open(R / 'tmp/passed7.json')); refused = json.load(open(R / 'tmp/refused7.json'))
    import re
    sends = set(re.search(r'SENDS\s*=\s*"""(.*?)"""', (CRATE / 'core/src/commonMain/kotlin/fm1/core/Screens.kt').read_text(), re.S).group(1).split())
    for e in changed:
        s = e['sha256']
        print(f"  {e['name']} {e.get('version')}: " + ('live screen, tested' if s in passed else 'no: ' + refused[s] if s in refused else 'no file' if s not in have else 'sends its screen as it is' if e['id'] in sends else 'not on the list'))
    print(round(time.time() - t0), 's')


if __name__ == '__main__':
    main()
