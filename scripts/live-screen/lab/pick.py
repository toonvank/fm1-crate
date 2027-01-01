"""Which patched firmwares pass: tmp/v7-fast.raw (livetest7, 12 USB packets per ms, what a port does). Writes tmp/passed7.json for generate.py and says why the
rest did not. The rules are first.py's."""
import collections, json, sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent))
from first import harm, picture, CAT
from second import verdict
import watched
from lab import R, CRATE
# (tmp/v8-fast.raw: tried again with a display that takes no pixels from what is clocked for a read, as a real one does not)
rows = [json.loads(l) for f in ('tmp/v7-fast.raw', 'tmp/v8-fast.raw') if (R / f).exists() for l in (R / f).read_text().splitlines() if l.startswith('{')]
# Sound or display that differed from four originals: many more runs of each say whether that was chance (second.py)
import second as second_look
second = second_look.read()
def harm2(r):
    w = harm(r)
    return verdict(second[r['sha']]) if w in ('its sound differs', 'its own screen differs') and r['sha'] in second else w
rec = json.load(open(R / 'tmp/recipes7.json')); full = {k[:12]: k for k in rec}
cat = {(e.get('sha256') or '')[:12]: e for e in CAT}
passed, no, refused = {}, collections.defaultdict(list), {}
seen = watched.state(); unseen = []
CODE = {'stopped in the emulator, or did not finish': 'stops', 'takes its USB port away from the computer': 'usb', 'more sound dropouts, even unwatched': 'dropouts',
        'more than 1% sound dropouts while watched': 'dropouts-watched', 'its own screen differs': 'screen', 'its sound differs': 'sound', 'redrew nothing in the test': 'nothing',
        'no picture': 'silent', 'less than half of the screen seen': 'little', 'picture not right': 'wrong', 'goes on sending after the viewer is closed': 'goes-on'}
import re
# (they need no patch: Screens.kt)
SENDS = set(re.search(r'SENDS\s*=\s*"""(.*?)"""', (CRATE / 'core/src/commonMain/kotlin/fm1/core/Screens.kt').read_text(), re.S).group(1).split())
for r in {r['sha']: r for r in rows}.values():
    w = harm2(r) or picture(r); e = cat.get(r['sha'], {'name': r['sha'], 'id': r['sha']})
    if w in CODE: refused[full[r['sha']]] = CODE[w]
    if not w and e['id'] in SENDS: w = 'sends its screen by itself already'
    # (Crate changes only packages with Felucca's update loader: FirmwarePackage.ownLoader)
    if not w and b'FELUCCA-LOADER-1' not in (R / f"fw/{full[r['sha']]}.fwsc").read_bytes(): w = "brings M-VAVE's own update loader"
    if w: no[w].append(f"{e['name']} ({e.get('installs')}, {r['sha'][:6]})")
    else:
        k = full[r['sha']]
        # (what a viewer does to it that livetest does not see: watched.py, which takes hours and is run by itself. One that was not looked at yet
        # gets no letter for it, and is counted below)
        w2 = watched.letters(r['sha'], seen)
        if w2 is None: unseen.append(r['sha'])
        passed[k] = [rec[k][0], rec[k][1], ('m' if not r['own_same'] and r['own_ctl'] else '') + ('p' if r['more'] < .8 else '') + (w2 or '')]
json.dump(passed, open(R / 'tmp/passed7.json', 'w'))
# ---- no place for it at all: said at once too
import relive
# ('no USB addresses' is not among them: that one was never looked at, tools/addr)
WHY = {'no room': 'room', 'no USB-MIDI traffic': 'no-usb', 'MIDI on endpoint [0, 0]': 'no-usb', 'address in no register': 'paints', 'no transfers': 'paints', 'no room for the jump': 'paints'}
for e in CAT:
    s = e.get('sha256') or ''; f = R / f'fw/{s}.fwsc'
    if s and s not in rec and 'm-vave-fm-1' in e['devices'] and f.exists() and b'FELUCCA-LOADER-1' in f.read_bytes():
        w = relive.one(s)[2]
        if w in WHY: refused[s] = WHY[w]; no['no place: ' + w].append(f"{e['name']} ({e.get('installs')})")
json.dump(refused, open(R / 'tmp/refused7.json', 'w'))
print(len(rows), 'tested,', len(passed), 'pass;', sum('m' in v[2] for v in passed.values()), 'lose notes while watched,', sum('p' in v[2] for v in passed.values()), 'come in parts,',
      sum('h' in v[2] for v in passed.values()), 'are held up while watched,', sum('s' in v[2] for v in passed.values()), 'can sound different then')
if unseen: print(len(unseen), 'not looked at while watched yet, or not on enough clocks (watched.py):', ' '.join(unseen)[:300])
for w, names in sorted(no.items(), key=lambda x: -len(x[1])): print(f'{len(names):4} {w}: {", ".join(sorted(names))[:700]}')
