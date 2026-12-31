"""The computer's side of `cable`: an emulated FM-1 on a USB cable. Installs packages the ordinary way and looks at the live screen."""
import subprocess
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from lab import R
ASK = bytes([0xF0, 0x7D, 0x4C, 0x56, 1, 0xF7])
UPGRADE = bytes([0xF0, 0x22, 0x24, 0x35, 0x7F, 0xF7])


def pack(cmd, body=b''):
    p = bytes([0, 0x59, cmd]) + len(body).to_bytes(3, 'little') + body
    p += bytes([~sum(body) & 255])
    n, o = int.from_bytes(p, 'little'), []
    for i in range((len(p) * 8 + 6) // 7):
        o.append(n >> 7 * i & 127)
    return bytes([0xF0, *o, 0xF7])


def unpack(m):
    if len(m) < 9 or m[0] != 0xF0 or m[-1] != 0xF7:
        return None
    n = 0
    for i, b in enumerate(m[1:-1]):
        n |= b << 7 * i
    p = n.to_bytes((len(m) - 2) * 7 // 8 + 1, 'little')
    ln = int.from_bytes(p[3:6], 'little')
    if p[:2] != b'\0\x59' or len(p) < 7 + ln or p[6 + ln] != ~sum(p[6:6 + ln]) & 255:
        return None
    return p[2], p[6:6 + ln]


class Stopped(Exception):
    pass


class Fm1:
    def __init__(self, base, env=None, log=False):
        self.p = subprocess.Popen(['nice', '-n', '15', str(R / 'tools/cable'), str(base)], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                  stderr=None if log else subprocess.DEVNULL, text=True, env=env)
        self.name, self.ms, self.starved, self.got, self.boots = None, 0, 0, [], []

    def cmd(self, line):
        try:
            self.p.stdin.write(line + '\n')
            self.p.stdin.flush()
        except BrokenPipeError:
            raise Stopped('the emulator ended') from None
        while True:
            a = self.p.stdout.readline().strip()
            if not a:
                raise Stopped('the emulator ended')
            if a[0] == 'm':
                self.got.append(bytes.fromhex(a[2:]))
            elif a[0] == 'u':
                self.name = a.split(' ', 2)[2]
                self.boots.append((self.ms, self.name))
            elif a[0] == 'x':
                self.name = None
            elif a[0] == 'a':
                self.loud = int(a.split()[1])
            elif a[0] == '!':
                raise Stopped(a[2:])
            else:
                self.ms, self.starved = map(int, a.split()[1:])
                return

    def run(self, ms):
        self.cmd(f'r {ms}')

    def send(self, b):
        self.cmd('s ' + b.hex())

    def take(self):
        g, self.got = self.got, []
        return g

    def identity(self):
        for _ in range(8):
            self.send(pack(0x11))
            self.run(250)
            for m in self.take():
                u = unpack(m)
                if u and u[0] == 0x11:
                    return u[1].split(b'\0')[0].decode('latin1')
        return None

    def close(self):
        self.p.stdin.close()
        self.p.wait()

    def install(self, pkg):
        """Both steps of an ordinary update. Returns what happened, or raises Stopped."""
        img = bytes(b for i, b in enumerate(pkg) if i >= 960 or i % 48 != 47)
        for step, final in ((1, 0xE0000000), (2, 0xF0000000)):
            if step == 2:
                for _ in range(100):
                    self.run(200)
                    if self.name and self.identity():
                        break
                else:
                    raise Stopped('the update loader did not appear')
            self.take()
            self.send(UPGRADE)
            quiet = 0
            done = False
            while not done:
                self.run(5)
                quiet += 5
                if quiet > 30000:
                    raise Stopped(f'step {step}: stopped asking')
                for m in self.take():
                    u = unpack(m)
                    if not u or u[0] != 0x30 or len(u[1]) != 8:
                        continue
                    quiet = 0
                    at, n = int.from_bytes(u[1][1:5], 'little'), int.from_bytes(u[1][5:8], 'little')
                    if at == final:
                        self.send(pack(0x30, u[1] + b'success\0'))
                        self.run(100)
                        done = True
                    elif at + n <= len(img):
                        self.send(pack(0x30, u[1] + img[at:at + n]))
                    else:
                        raise Stopped(f'step {step}: asked for {at:x}+{n}')
        for _ in range(150):
            self.run(200)
            if self.name:
                i = self.identity()
                if i and not i.startswith('ota-'):
                    return i
        raise Stopped('the firmware did not come back')


if __name__ == '__main__':
    u = Fm1(sys.argv[1], log=True)
    u.run(2500)
    print('runs', u.name, u.identity())
    for p in sys.argv[2:]:
        print('installed:', u.install(Path(p).read_bytes()), 'at', u.ms, 'ms', u.boots)
        n = 0
        for i in range(20):
            u.send(ASK)
            u.cmd(f'e {i % 7} 1')
            u.run(100)
            n += sum(m[:4] == ASK[:3] + b'\x57' for m in u.take())
        print('live screen messages:', n)
    u.close()
