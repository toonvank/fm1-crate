"""The rules of the first look: a line of livetest's (the original on four clocks, the patched one once, then both with a viewer) says what is wrong, or nothing.
Crate's own test on a phone is these rules again (emu/src/screen.rs: check). What differs here in sound or display gets a second look (second.py)."""
import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import CAT as CATALOG

CAT = json.load(open(CATALOG))['firmwares']


def harm(r):
    """What the patch must never do to the firmware itself, viewer or not."""
    if 'error' in r:
        return 'stopped in the emulator, or did not finish'
    if not r['usb_on']:
        return 'takes its USB port away from the computer'
    if r['starved'][2] > max(r['starved'][:2]):
        return 'more sound dropouts, even unwatched'
    # (COLD NEON, the only one of 652. It paints 500 times a second and has no time to spare: a sender that sent no pixels at all, only asked the USB
    # controller each time whether a viewer is there, still cost it 325 halves of sound in the test. Sending in slices does not help. 2026-12-31)
    if r['starved_live'][1] - r['starved_live'][0] > 17:
        return 'more than 1% sound dropouts while watched'
    if r['screen'] < min(r['screen_ctl'] - .05, .95):
        return 'its own screen differs'
    lo, hi = min(r['rms']), max(r['rms'])
    if not lo - max(.15 * lo, 1.5 * (hi - lo), 3) <= r['rms_p'] <= hi + max(.15 * hi, 1.5 * (hi - lo), 3):
        return 'its sound differs'


def picture(r):
    if r['xfers'] == 0:
        return 'redrew nothing in the test'
    if not r['msgs']:
        return 'no picture'
    if r['more'] < .5:
        return 'less than half of the screen seen'
    # (a firmware that paints its next picture over the one on its way gives mixed ones: right again as soon as it stands still)
    if r['bad'] or r['exact'] < .99 and not (r['last'] >= .99 and r['match'] >= .98):
        return 'picture not right'
    if r['bye_ms'] >= 1500:
        return 'goes on sending after the viewer is closed'
