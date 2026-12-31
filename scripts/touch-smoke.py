#!/usr/bin/env python3
"""Touch on the screen of a running firmware, in the web version, after :web:jsBrowserDistribution. Requires Python Playwright.

touch-smoke.py FIRMWARE.fwsc [--shots DIR] STEP...   A step is tap:X,Y  drag:X,Y,X,Y  hold:X,Y  in screen pixels (0 to 240), wait:MS, or keys:adg for five seconds of PLAY with that chord.
Prints what each step turned and pressed, and how long the first answer took. No network and no physical devices."""
import argparse
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread

from playwright.sync_api import sync_playwright

WEB = Path(__file__).resolve().parents[1] / "web/build/dist/js/productionExecutable"
SPY = """
window.did = []; window.audio = [];
window.seen = [];
const Node = window.AudioWorkletNode;
window.AudioWorkletNode = class extends Node {
  constructor(...a) {
    super(...a); let mhz = 0, drops = 0; const t0 = performance.now(), room = `${Math.round(a[0].baseLatency * 1000)} ms`;
    this.port.addEventListener('message', e => {
      const m = e.data; if (m.type !== 'frame') return;
      if (m.mhz !== mhz || m.drops !== drops) { mhz = m.mhz; drops = m.drops; seen.push(`${((performance.now() - t0) / 1000).toFixed(1)}s ${mhz} MHz, ${drops} drops, room ${room}`); }
    });
  }
};
const post = MessagePort.prototype.postMessage;
MessagePort.prototype.postMessage = function (m, ...a) {
  if (m?.type === 'key') did.push([performance.now(), `${m.down ? 'down' : 'up'} ${m.id}`]);
  if (m?.type === 'enc') did.push([performance.now(), `turn ${m.enc} ${m.clicks}`]);
  return post.call(this, m, ...a);
};
"""


class Quiet(SimpleHTTPRequestHandler):
    def log_message(self, *_):
        pass


def main():
    a = argparse.ArgumentParser(description=__doc__)
    a.add_argument("firmware", type=Path)
    a.add_argument("steps", nargs="*")
    a.add_argument("--shots", type=Path)
    a = a.parse_args()
    server = ThreadingHTTPServer(("127.0.0.1", 0), partial(Quiet, directory=str(WEB)))
    Thread(target=server.serve_forever, daemon=True).start()
    with sync_playwright() as p:
        browser = p.chromium.launch(channel="chrome", args=["--autoplay-policy=no-user-gesture-required", "--mute-audio"])
        page = browser.new_page(viewport={"width": 1200, "height": 900})
        said = []
        page.on("console", lambda m: said.append(m.text) if m.type in ("error", "warning") or m.text.startswith("touch:") else None)
        page.on("pageerror", lambda e: said.append(str(e)))
        page.route("https://**", lambda r: r.abort())
        page.add_init_script(SPY)
        page.goto(f"http://127.0.0.1:{server.server_port}/#/unit")
        with page.expect_file_chooser() as chooser:
            page.get_by_text("Try a .fwsc file", exact=True).click()
        chooser.value.set_files(a.firmware)
        page.locator(".screen canvas").wait_for()
        page.wait_for_timeout(9000)
        box = page.locator(".screen canvas").bounding_box()
        at = lambda x, y: (box["x"] + x * box["width"] / 240, box["y"] + y * box["height"] / 240)
        shot = lambda n: a.shots and page.locator(".unit").screenshot(path=str(a.shots / f"{n}.png"))
        shot("0")
        for n, step in enumerate(a.steps, 1):
            kind, _, v = step.partition(":")
            if kind == "keys":
                page.keyboard.press("Space", delay=80)
                for _ in range(10):
                    for k in v: page.keyboard.down(k)
                    page.wait_for_timeout(330)
                    for k in v: page.keyboard.up(k)
                    page.wait_for_timeout(170)
                continue
            v = [float(x) for x in v.split(",")]
            page.evaluate("did.length = 0; window.t0 = performance.now()")
            if kind == "wait":
                page.wait_for_timeout(v[0])
                continue
            page.mouse.move(*at(*v[:2]))
            page.mouse.down()
            if kind == "drag":
                page.mouse.move(*at(*v[2:]), steps=12)
                page.wait_for_timeout(700)
                shot(f"{n}-during")
            if kind == "hold":
                page.wait_for_timeout(1000)
                shot(f"{n}-during")
            page.mouse.up()
            page.wait_for_timeout(1500)
            did = page.evaluate("did.map(([t, s]) => [Math.round(t - t0), s])")
            print(f"{step:<24} {did[0][0] if did else '-':>5} ms  " + ", ".join(s for _, s in did))
            shot(str(n))
            page.wait_for_timeout(1500)
        print("load:", page.locator(".head p").first.inner_text(), " console:", [s for s in said if "ERR_FAILED" not in s][-5:])
        print("clock:", page.evaluate("window.seen"))
        browser.close()


if __name__ == "__main__":
    main()
