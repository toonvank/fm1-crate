"""The whole way, in the emulator, for patched firmwares: e2e.py LIST.txt WORKERS. LIST: hashes of originals. Results in tmp/e2e7.raw.

For each: an FM-1 with another firmware takes the patched package (its own update code, the real update loader, a restart from the flash), says who it is,
shows its screen when asked and stays silent when not; then it takes its own original back the same way, which only works if the patched one still updates."""
import json
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cable import ASK, Fm1, R, Stopped, pack

OUT = R / 'tmp/e2e7.raw'
BASE = R / 'fw/69cb5eb5ea1325f9f7e84b7d43abd13d8fac598d19248c701d3459921882e93a.fwsc'      # KMEN, or for KMEN itself:
OTHER = R / 'fw/0815ac61d3bcc639caefda7a25b7162201c4e3d10baa72ce929ca4930d5b460d.fwsc'
LIVE = bytes([0xF0, 0x7D, 0x4C, 0x57])


def poke(u, i):
    u.cmd(f'e {i % 7} 1')
    if i % 4 == 0:
        u.cmd('k 21 1')
    if i % 4 == 2:
        u.cmd('k 21 0')


def look(u, name):
    """The same three seconds of playing: the display before, during and after, and how loud it was."""
    f = R / f'tmp/w/{name}.565'
    u.cmd('a')
    out = []
    for i in range(30):
        if i % 10 == 0:
            u.cmd(f'p {f}')
            out.append(f.read_bytes())
        poke(u, i)
        u.run(100)
    u.cmd('a')
    f.unlink()
    u.take()
    return out, u.loud


def same(a, b):
    return round(max(sum(a[i:i + 2] == b[i:i + 2] for i in range(0, 115200, 8)) / 14400 for a, b in zip(a, b)), 4)


def one(sha, control=False, late=0, env=None):
    """control: the original in the patched one's place, all the same steps. What comes out different then too is not the patch's.
    late: the hands begin so many ms later. A firmware whose sound depends on the moment shows that here, with no patch involved.
    env: for the emulator. It takes one packet a millisecond from the FM-1, a poor port; FM1_IN_PER_MS=12 is an idle one."""
    original, patched = R / f'fw/{sha}.fwsc', R / f'live7/{sha[:12]}.fwsc'
    if control:
        patched = original
    r = {'sha': sha[:12]}
    t = time.time()
    u = Fm1(OTHER if sha[:12] == BASE.name[:12] else BASE, env=env)
    try:
        r['at'] = 'start'
        u.run(2500)
        r['at'] = 'install'
        r['id'] = u.install(patched.read_bytes())
        r['at'] = 'flash'
        tag = sha[:12] + 'c' * control + str(late or '') + 'f' * bool(env)
        f = R / f'tmp/w/{tag}.nor'
        u.cmd(f'f {f}')
        flash = f.read_bytes()
        f.unlink()
        raw = patched.read_bytes()
        image = bytes(b for i, b in enumerate(raw) if i >= 960 or i % 48 != 47)[0x400:]
        n = raw.find(b'FELUCCA-LOADER-1') - 0x44C - 0x414
        r['written'] = sum(flash[i:i + 4096] == image[i:i + 4096] for i in range(0x4000, n, 4096)), len(range(0x4000, n, 4096))
        r['at'] = 'live'
        u.run(1500 + late)
        u.take()
        seen, loud = look(u, tag)
        for i in range(10):
            poke(u, i)
            u.run(100)
        r['silent'] = sum(m[:4] == LIVE for m in u.take())
        for i in range(30):
            if i % 3 == 0:
                u.send(ASK)
            poke(u, i)
            u.run(100)
        r['msgs'] = sum(m[:4] == LIVE for m in u.take())
        u.send(pack(0x11))
        u.run(1500)
        r['at'] = 'back'
        r['back'] = u.install(original.read_bytes())
        u.run(1500)
        u.take()
        first, was = look(u, tag)
        r['same'], r['loud'] = same(seen, first), [was, loud]
        for i in range(8):
            u.send(ASK)
            poke(u, i)
            u.run(100)
        r['after'] = sum(m[:4] == LIVE for m in u.take())
        r['at'] = 'done'
    except Stopped as e:
        r['error'] = str(e)[:160]
    except Exception as e:
        r['error'] = type(e).__name__ + ' ' + str(e)[:160]
    try:
        u.close()
    except Exception:
        pass
    r['took'] = round(time.time() - t, 1)
    return r


def main():
    done = {json.loads(x)['sha'] for x in OUT.read_text().splitlines()} if OUT.exists() else set()
    todo = [x.strip() for x in open(sys.argv[1]) if x.strip() and x.strip()[:12] not in done]
    lock, n, t0 = threading.Lock(), [0], time.time()

    def run(sha):
        r = one(sha)
        with lock:
            n[0] += 1
            with OUT.open('a') as f:
                f.write(json.dumps(r) + '\n')
            if n[0] % 40 == 0:
                print(n[0], 'of', len(todo), round(time.time() - t0), 's', flush=True)
    with ThreadPoolExecutor(int(sys.argv[2])) as p:
        list(p.map(run, todo))
    print(n[0], 'done in', round(time.time() - t0), 's')


if __name__ == '__main__':
    main()
