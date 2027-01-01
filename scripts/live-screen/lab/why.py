#!/usr/bin/env python3
"""The firmwares whose full install (e2e.py) did not come out clean, each with what tells whether that is the patch:

  no picture in its three seconds     -> the patched one again, asked for 15 s with more keys; if still none: does the display change at all, and does
                                         the original's?
  it did not come back, or would not  -> the same steps with the original
  make way for the original

  it came through, but the flash is   -> the original in the patched one's place, all the same steps (e2e.one with control): a firmware that
  not the package, the display is        writes into its own image, starts playing by what it saved, or draws something else each time does
  not the original's, or it is louder    that without a patch too
  or softer

  python3 -I why.py WORKERS            reads tmp/e2e7.raw, writes tmp/e2e-why.raw, and says which ones are left: those are the patch's.
"""
import hashlib
import json
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cable import ASK, Fm1, R, Stopped, pack
from e2e import BASE, LIVE, OTHER, poke
from e2e import one as whole

KEYS = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8]
OUT = R / 'tmp/e2e-why.raw'


def played(u, f):
    """15 s with a viewer and all kinds of keys: live messages in each 3 s, and how many different pictures the display had."""
    msgs, pics = [], set()
    for i in range(150):
        if i % 3 == 0:
            u.send(ASK)
        poke(u, i)
        if i % 5 == 0:
            u.cmd(f'k {KEYS[i // 5 % 16]} {i // 5 % 2}')
        u.run(100)
        if i % 10 == 9:
            u.cmd(f'p {f}')
            pics.add(hashlib.sha1(f.read_bytes()).hexdigest())
        if i % 30 == 29:
            msgs.append(sum(m[:4] == LIVE for m in u.take()))
    f.unlink()
    return msgs, len(pics)


def apart(a, b):
    return abs(a - b) / max(a, b, 1)


def odd(r):
    """What a full install that came through still has to explain."""
    if r.get('error') or r.get('at') != 'done':
        return []
    return (['flash'] * (r['written'][0] != r['written'][1]) + ['display'] * (r['same'] < .9) + ['loudness'] * (apart(*r['loud']) > .15))


def one(job):
    r, sha = job
    h = r['sha']
    if odd(r) and r.get('msgs'):
        c = whole(sha, control=True)
        out = {'sha': h, 'was': ', '.join(odd(r)), 'patched': [r['written'], r['same'], r['loud']], 'original': [c.get('written'), c.get('same'), c.get('loud')]}
        if c.get('at') != 'done':
            out['error'] = c.get('error') or c.get('at')
        else:
            # the original does it as much: as many blocks of its own written over, a display as different, and as much louder or softer
            out['patch'] = ('flash' in odd(r) and c['written'][1] - c['written'][0] < (r['written'][1] - r['written'][0]) * .8
                            or 'display' in odd(r) and c['same'] > max(.9, r['same'] + .15)
                            or 'loudness' in odd(r) and apart(*c['loud']) < apart(*r['loud']) / 2 and apart(*c['loud']) <= .15)
        with OUT.open('a') as f:
            f.write(json.dumps(out) + '\n')
        return out
    original, patched = (R / f'fw/{sha}.fwsc').read_bytes(), (R / f'live7/{h}.fwsc').read_bytes()
    out = {'sha': h, 'was': r.get('error') or f"msgs {r.get('msgs')}, unasked {r.get('silent')}"}
    base = OTHER if h == BASE.name[:12] else BASE
    u = Fm1(base)
    try:
        u.run(2500)
        if not r.get('error'):
            out['id'] = u.install(patched)
            u.run(1500)
            u.take()
            out['msgs'], out['pictures'] = played(u, R / f'tmp/w/{h}.why.565')
            if not any(out['msgs']):
                u.close()
                u = Fm1(base)
                u.run(2500)
                u.install(original)
                u.run(1500)
                u.take()
                out['original pictures'] = played(u, R / f'tmp/w/{h}.why.565')[1]
            out['patch'] = not any(out['msgs']) and (out['pictures'] > 1 or out['original pictures'] > 1)
        elif r.get('at') == 'install':
            try:
                out['original'] = u.install(original)
            except Stopped as e:
                out['original'] = 'stopped: ' + str(e)[:80]
            out['patch'] = not out['original'].startswith('stopped')
        else:
            out['original'] = u.install(original)
            u.run(1500)
            u.take()
            for i in range(30):
                poke(u, i)
                u.run(100)
            u.send(pack(0x11))
            u.run(1500)
            try:
                out['original again'] = u.install(original)
            except Stopped as e:
                out['original again'] = 'stopped: ' + str(e)[:80]
            out['patch'] = not out['original again'].startswith('stopped')
    except Stopped as e:
        out['error'] = str(e)[:120]
    except Exception as e:
        out['error'] = type(e).__name__ + ' ' + str(e)[:120]
    try:
        u.close()
    except Exception:
        pass
    with OUT.open('a') as f:
        f.write(json.dumps(out) + '\n')
    return out


def main():
    rows = []
    for line in (R / 'tmp/e2e7.raw').read_text().splitlines():
        try:
            rows.append(json.loads(line))
        except ValueError:
            pass
    full = {s[:12]: s for s in json.load(open(R / 'tmp/passed7.json'))}
    done = {json.loads(x)['sha'] for x in OUT.read_text().splitlines()} if OUT.exists() else set()
    bad = [r for r in rows if r['sha'] in full and (r.get('error') or r.get('at') != 'done' or r.get('silent', 0) > 0 or r.get('msgs', 1) == 0 or odd(r))]
    with ThreadPoolExecutor(int(sys.argv[1])) as p:
        list(p.map(one, [(r, full[r['sha']]) for r in bad if r['sha'] not in done]))
    out = [json.loads(x) for x in OUT.read_text().splitlines()] if OUT.exists() else []
    left = [o for o in out if o.get('patch') is not False]
    print(len(rows), 'installed;', len(bad), 'not clean;', len(left), 'of those not explained by the original doing the same or by tamer keys:')
    for o in left:
        print(' ', o)


if __name__ == '__main__':
    main()
