#!/usr/bin/env python3
"""What a viewer does to a patched firmware that the first look does not see: python3 -I watched.py [WORKERS] [--known]

The part that sends the screen waits for the computer to take each packet. A firmware that paints without pause is therefore held up while it is
watched: its own display gets slower, and with some of them the sound changes, because they do part of their sound between two pictures.
livetest counts dry spells and lost MIDI notes while watched; this plays longer and harder (tools/held: two ways, eight seconds each, both the
original and the patched one asked as a viewer asks, on an idle port: FM1_IN_PER_MS=12) and compares loudness and transfers to the display.

  1. once each                                   tmp/held-12.raw
  2. loudness more than 15% apart (25% in the    tmp/held-12-clocks.raw
     second half): the original on 12 more
     clocks. Many firmwares are one of several
     sounds depending on the moment (MAKU: 803
     on one clock, 394 on twelve others).
  3. still like no run of the original: 48       tmp/held-12-more.raw
     more clocks

letters(): 'h', its own display makes less than 70% of its transfers while watched; 's', its loudness is like no run of the original. pick.py puts
them in the list, and Crate says both before it installs. --known: only steps 2 and 3, for what step 1 has.

It takes about five minutes a firmware, so update.py does not run it: run it by itself after an update, then pick.py and generate.py again. A firmware
it has not looked at has neither letter, which says nothing about it. All of this is the emulator's word: no FM-1 was listened to while watched."""
import json
import os
import subprocess
import sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import R

FILES = [R / 'tmp/held-12.raw', R / 'tmp/held-12-clocks.raw', R / 'tmp/held-12-more.raw']
CLOCKS = [None, '12', '48']


def rows(p):
    d = {}
    for line in p.read_text().splitlines() if p.exists() else []:
        try:
            r = json.loads(line)
        except ValueError:
            continue
        if 'error' not in r and 'sha' in r:
            d[r['sha']] = r
    return d


def apart(a, b):
    return abs(a - b) / max(a, b) if max(a, b) >= 40 else 0


def unlike(r):
    """Where the watched one's loudness is like no run of the original: (way of playing, whole or second half, how far from the nearest)."""
    out = []
    for k in ('play', 'poke'):
        for what, far in (('rms', .15), ('late', .25)):
            originals = [r[k][what][0]] + r[k].get('clocks', {}).get(what, [])
            near = min(apart(o, r[k][what][1]) for o in originals)
            if near > far:
                out.append((k, what, round(near, 2)))
    return out


def share(r):
    """The transfers to its own display it still makes while watched, as a share of the original's: the lower of two ways of playing."""
    return min(r[k]['xfers'][1] / r[k]['xfers'][0] if r[k]['xfers'][0] else 1 for k in ('play', 'poke'))


def held(sha, step):
    env = {**os.environ, 'FM1_IN_PER_MS': '12'}
    if CLOCKS[step]:
        env['CLOCKS'] = CLOCKS[step]
    try:
        p = subprocess.run(['nice', '-n', '10', str(R / 'tools/held'), str(R / f'fw/{sha}.fwsc'), str(R / f'live7/{sha[:12]}.fwsc')],
                           capture_output=True, text=True, timeout=6 * 3600, env=env)
        got = [x for x in p.stdout.splitlines() if x.startswith('{')]
        line = got[-1] if got else json.dumps({'sha': sha[:12], 'error': 'no answer ' + p.stderr[-80:]})
    except subprocess.TimeoutExpired:
        line = json.dumps({'sha': sha[:12], 'error': 'took longer than six hours'})
    with FILES[step].open('a') as f:
        f.write(line + '\n')


def state():
    return [rows(f) for f in FILES]


def letters(sha12, s=None):
    """'' / 'h' / 's' / 'hs' for a firmware that was looked at; None for one that was not (yet)."""
    a, b, c = s or state()
    r = a.get(sha12)
    if r is None:
        return None
    if unlike(r):
        r2 = c.get(sha12) or b.get(sha12)
        if r2 is None or (unlike(r2) and sha12 not in c):
            return None
        sound = bool(unlike(r2))
    else:
        sound = False
    return 'h' * (share(r) < .7) + 's' * sound


def main(workers=4, known=False):
    full = {k[:12]: k for k in json.load(open(R / 'tmp/recipes7.json')) if (R / f'live7/{k[:12]}.fwsc').exists()}
    with ThreadPoolExecutor(workers) as p:
        a, b, c = state()
        if not known:
            list(p.map(lambda h: held(full[h], 0), [h for h in full if h not in a]))
        a = rows(FILES[0])
        list(p.map(lambda h: held(full[h], 1), [h for h, r in a.items() if h in full and unlike(r) and h not in b]))
        b = rows(FILES[1])
        list(p.map(lambda h: held(full[h], 2), [h for h, r in b.items() if h in full and unlike(r) and h not in c]))
    s = state()
    got = {h: letters(h, s) for h in full}
    print(len(full), 'patched;', sum(v is not None for v in got.values()), 'looked at;', sum('h' in (v or '') for v in got.values()), 'held up (less than 70% of their transfers);',
          sum('s' in (v or '') for v in got.values()), 'sound like no run of their original while watched:')
    for h, v in got.items():
        if v and 's' in v:
            r = s[2].get(h) or s[1][h]
            print(' ', h, f'{share(s[0][h]):.2f}', unlike(r), {k: (r[k]['rms'], sorted([r[k]['rms'][0]] + r[k]['clocks']['rms'])[::max(1, len(r[k]['clocks']['rms']) // 6)]) for k in ('play', 'poke')})


if __name__ == '__main__':
    a = [x for x in sys.argv[1:] if x != '--known']
    main(int(a[0]) if a else 4, '--known' in sys.argv)
