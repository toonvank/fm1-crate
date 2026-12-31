"""A second look at patched firmwares that the first one refused because their sound or their own display differed: second.py HASH.. (12 characters each).

The first look plays the original on four clocks and the patched one once. A firmware whose sound or display depends on the moment then differs from its four
originals by chance: an animation, a random generator fed by a timer, a key that falls on the edge of a scan. Without a viewer the patch does one thing to a
firmware: each transfer to its display takes a few instructions longer. So the question is whether the patched one does anything that the original, played
the same way at a slightly other moment, never does.

Both are played 150 times (PLAN): on clocks 200 kHz and 75 kHz apart (240.000 .. 235.275 MHz: less than 2%), and on the same clock with the hands 1 to 63 ms
later. It takes both kinds. Tonitor gives the same sound whenever the hands begin and another one on every clock; Hexagon-78 the other way round: one of five
sounds depending on the millisecond, and patched it does what the original does 3 ms later. Which of its sounds a firmware makes in a given run is therefore
not compared, only whether the original makes it too. Results: tmp/second8.raw, a line each. The rules are in verdict(), and pick.py uses them.

What came of it (2026-12-31) is at the end of this file."""
import json, os, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import R
OUT = R / 'tmp/second8.raw'
PLAN = '24:200:0,64:75:0,64:0:1'      # runs : kHz less each time : ms later each time
# For one that differs from all of those: is it the patch, or were 143 runs too few to know the original? Some 330 more of the original alone.
PLAN_O = '190:25:0,200:0:1,64:75:3'


def read():
    return {r['sha']: r for r in map(json.loads, OUT.read_text().splitlines())} if OUT.exists() else {}


def strange(r):
    """The patched runs that sound like no run of the original: more than 15% from the nearest."""
    return [v for v in r['rms_p'] if min(abs(v - x) - max(.15 * x, 3) for x in r['rms']) > 0]


def verdict(r):
    """None, or what the patch changes."""
    if r['n'][0] < r.get('runs_o', r['runs']) or r['n'][1] < r['runs']:
        return 'stopped in the emulator, or did not finish'
    if max(r['starved_p']) > max(r['starved']):
        return 'more sound dropouts, even unwatched'
    if strange(r):
        return 'its sound differs'
    # its display at the end: each patched run as near to one of the original's as those are to each other
    if min(r['with']) < min(min(r['own']) - .05, .95):
        return 'its own screen differs'
    return None


def play(h, more):
    f = next(R.glob(f'fw/{h}*.fwsc'))
    out = subprocess.run([R / 'tools/vary', '-', '0', f, R / f'live7/{h}.fwsc'], env={'PLAN': PLAN, 'PAR': os.environ.get('PAR', '8'), **({'PLAN_O': PLAN_O} if more else {})}, capture_output=True, text=True).stdout.strip()
    with OUT.open('a') as o: o.write(out + '\n')


def look(h):
    """Played, and added to the file (the last line of a firmware counts). Not twice."""
    if h not in read(): play(h, False)
    r = read()[h]
    if verdict(r) in ('its sound differs', 'its own screen differs') and r.get('runs_o', r['runs']) == r['runs']: play(h, True)


def say(h):
    r = read()[h]; o, p = r['rms'], r['rms_p']
    return f"{h} {verdict(r) or 'passes'} | {r['n'][0]} runs, patched {r['n'][1]} | sound {min(o)}..{max(o)}, patched {min(p)}..{max(p)}, {len(strange(r))} like none of its own | display: its own at least {min(r['own'])} like another, patched {min(r['with'])}"


def main():
    with ThreadPoolExecutor(int(os.environ.get('AT_ONCE', '2'))) as p: list(p.map(look, sys.argv[1:]))
    for h in sys.argv[1:]: print(say(h), flush=True)


if __name__ == '__main__':
    main()
