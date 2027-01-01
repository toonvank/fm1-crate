#!/usr/bin/env python3
"""What a patched firmware sends a viewer while it is played in the emulator, and its display at a moment when all of it has arrived:

  python3 -I session.py PATCHED.fwsc DIR [quiet]     writes DIR/stream.syx, DIR/screen.bin and DIR/screen.png

scripts/usb-smoke.py --mirror DIR then has Crate's own viewer show that stream in a browser and compares every pixel; with --shots it is the
picture in the README. `quiet` turns the knobs only, and stays on the firmware's first page.

decode() is Crate's AddOn.apply (Mirror.kt) once more, to know when the picture sent is the display: a firmware that animates is never done."""
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from cable import ASK, Fm1
from e2e import LIVE, poke

KEYS = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8]
S = 240


def decode(msgs):
    px = [0] * (S * S)
    lo, hi, last = [0, 0], [S - 1, S - 1], [0] * 8
    command = total = nxt = cur = left = newest = 0
    half, second = -1, False

    def byte(v):
        nonlocal half, cur, left
        if half < 0:
            half = v
            return
        c, half = half << 8 | v, -1
        if left <= 0:
            return
        w = hi[0] - lo[0] + 1
        x, y = lo[0] + cur % w, lo[1] + cur // w
        if x < S and y < S:
            px[y * S + x] = c
        cur += 1
        left -= 1

    for m in msgs:
        end = len(m) - 1
        n21 = lambda i: m[i] | m[i + 1] << 7 | m[i + 2] << 14
        head = n21(4)
        at, i = head & 0x7FFFF, 7
        if at == 0:
            if end < 10:
                continue
            total, nxt, i = n21(7), 0, 10
        if at < nxt:
            continue
        if at > nxt:                                    # a message got lost
            gone = (at - nxt) // 2
            cur, left, nxt = cur + gone, max(0, left - gone), at
        if head & 1 << 20:                              # bytes as the firmware gave them to its display: commands and their arguments
            b = [m[i + 2 * k] | (m[i + 2 * k + 1] & 1) << 7 for k in range((end - i) // 2)]
            nxt += len(b)
            window = len(b) == 4 and total == 4 and (b[0] << 8 | b[1], b[2] << 8 | b[3])
            opens = False
            if not b:
                pass
            elif head & 1 << 19:
                command, second, opens = b[-1], False, b[-1] == 0x2C
            elif command in (0x2A, 0x2B):
                if window:
                    lo[command - 0x2A], hi[command - 0x2A] = window
            elif window and left == 0:                  # a driver whose commands go another way: columns, then rows
                lo[second], hi[second] = window
                second = not second
                opens = not second
            else:
                for v in b:
                    byte(v)
            if opens:
                cur, half, left = 0, -1, max(0, hi[0] - lo[0] + 1) * max(0, hi[1] - lo[1] + 1)
            continue
        if at == 0:
            last, newest, second = [0] * 8, 0, False
        while i < end:                                  # pixels: runs of a colour, the last eight colours by number
            op = m[i]
            i += 1
            if op >= 64:
                colour, n = last[op >> 3 & 7], op & 7
                more = n == 7
            else:
                if i + 2 > end:
                    break
                colour = (op & 3) << 14 | m[i] << 7 | m[i + 1]
                i += 2
                last[newest & 7] = colour
                newest += 1
                n = op >> 2
                more = n == 15
            if more:
                if i + 2 > end:
                    break
                n += m[i] | m[i + 1] << 7
                i += 2
            nxt += (n + 1) * 2
            for _ in range(n + 1):
                byte(colour & 255)
                byte(colour >> 8)
    return px


def main():
    out = Path(sys.argv[2])
    out.mkdir(parents=True, exist_ok=True)
    quiet = sys.argv[3:] == ['quiet']
    u = Fm1(Path(sys.argv[1]))
    u.run(2500)
    u.take()
    stream, f, off = [], out / 'fb.565', None
    for i in range(400):
        if i % 3 == 0:
            u.send(ASK)
        if i < 60:
            poke(u, i)
            if i % 5 == 0 and not quiet:
                u.cmd(f'k {KEYS[i // 5 % 16]} {i // 5 % 2}')
        u.run(100 if i < 60 else 20)
        stream += [m for m in u.take() if m[:4] == LIVE]
        if i >= 70:
            u.cmd(f'p {f}')
            want = [v for v, in struct.iter_unpack('<H', f.read_bytes())]
            off = sum(a != b for a, b in zip(decode(stream), want))
            if off == 0:
                break
    f.unlink()
    u.close()
    if off:
        sys.exit(f'{off} pixels of the display never arrived')
    (out / 'stream.syx').write_bytes(b''.join(stream))
    (out / 'screen.bin').write_bytes(b''.join(struct.pack('>H', v) for v in want))
    try:
        from PIL import Image
        im = Image.new('RGB', (S, S))
        im.putdata([((v >> 11) * 255 // 31, (v >> 5 & 63) * 255 // 63, (v & 31) * 255 // 31) for v in want])
        im.resize((2 * S, 2 * S), Image.NEAREST).save(out / 'screen.png')
    except ImportError:
        pass
    print(f'{len(stream)} messages, {sum(map(len, stream))} bytes: the picture sent is the display, {len(set(want))} colours, {sum(v != 0 for v in want)} pixels lit')


if __name__ == '__main__':
    main()
