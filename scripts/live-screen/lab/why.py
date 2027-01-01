#!/usr/bin/env python3
"""The firmwares whose full install (e2e.py) did not come out clean, each with what tells whether that is the patch:

  no picture in its three seconds     -> the patched one again, asked for 15 s with more keys; if still none: does the display change at all, and does
                                         the original's?
  it did not come back, or would not  -> the same steps with the original
  make way for the original

  it came through, but the flash is   -> the original in the patched one's place, all the same steps (e2e.one with control): a firmware that
  not the package, the display is        writes into its own image, starts playing by what it saved, or draws something else each time does
  not the original's, or it is louder    that without a patch too. If one such run does not show it: seven more with the hands 1 to 21 ms later
  or softer                              (VESPER is one of two loudnesses depending on the millisecond). If none of those is like the patched
                                         run: both once more on an idle port. e2e.py's emulator takes one packet a millisecond, a poor port,
                                         and a firmware that paints without pause is held up by its viewer there (h1: it loses knob turns).

  python3 -I why.py WORKERS            reads tmp/e2e7.raw, writes tmp/e2e-why.raw, and says which ones are left: those are the patch's.
"""
import hashlib
import json
import os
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


LATE = (1, 2, 3, 5, 8, 13, 21)
FAST = {**os.environ, 'FM1_IN_PER_MS': '12'}


def unlike(r, originals):
    """What a run of the patched one has that no run of the original has: blocks of its own flash written over, a display that is not the one
    it had before, a loudness (first unwatched, then of the original put back) more than 15% from the nearest."""
    over = lambda x: x['written'][1] - x['written'][0]
    return (['flash'] * (over(r) > 1.25 * max(map(over, originals)))
            + ['display'] * (r['same'] < .9 and r['same'] < min(c['same'] for c in originals) - .1)
            + ['loudness'] * any(min(apart(r['loud'][k], c['loud'][k]) for c in originals) > .15 for k in (0, 1)))


def one(job):
    r, sha = job
    h = r['sha']
    if odd(r) and r.get('msgs'):
        out = {'sha': h, 'v': 2, 'was': ', '.join(odd(r)), 'patched': [r['written'], r['same'], r['loud']]}
        originals = []
        for late in (0,) + LATE:
            c = whole(sha, control=True, late=late)
            if c.get('at') != 'done':
                out['error'] = c.get('error') or c.get('at')
                break
            originals.append(c)
            if not unlike(r, originals):
                break
        if 'error' not in out:
            out['originals'] = [[c['written'], c['same'], c['loud']] for c in originals]
            out['unlike'] = unlike(r, originals)
            out['patch'] = bool(out['unlike'])
            if out['patch']:
                a, b = whole(sha, env=FAST), whole(sha, control=True, env=FAST)
                if a.get('at') == 'done' and b.get('at') == 'done':
                    out['idle port'] = [[a['written'], a['same'], a['loud']], [b['written'], b['same'], b['loud']]]
                    if not unlike(a, [b]):
                        out['patch'], out['port'] = False, True
                else:
                    out['error'] = 'on an idle port: ' + str(a.get('error') or b.get('error') or a.get('at'))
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
    was = [json.loads(x) for x in OUT.read_text().splitlines()] if OUT.exists() else []
    done = {o['sha'] for o in was if o.get('patch') is False or o.get('v') == 2}
    bad = [r for r in rows if r['sha'] in full and (r.get('error') or r.get('at') != 'done' or r.get('silent', 0) > 0 or r.get('msgs', 1) == 0 or odd(r))]
    with ThreadPoolExecutor(int(sys.argv[1])) as p:
        list(p.map(one, [(r, full[r['sha']]) for r in bad if r['sha'] not in done]))
    out = {o['sha']: o for o in (json.loads(x) for x in OUT.read_text().splitlines())} if OUT.exists() else {}      # (the last word on each)
    left = [o for o in out.values() if o.get('patch') is not False]
    port = [o['sha'] for o in out.values() if o.get('port')]
    print(len(rows), 'installed;', len(bad), 'not clean;', len(left), 'of those not explained by the original doing the same or by tamer keys:')
    for o in left:
        print(' ', o)
    print(len(port), 'differ only on a poor port, where their viewer holds them up:', ' '.join(port))


if __name__ == '__main__':
    main()
