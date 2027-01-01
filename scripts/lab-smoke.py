#!/usr/bin/env python3
"""Browser test of the live screen switch on the install dialog, after :web:jsBrowserDistribution, with a simulated FM-1.
Requires Python Playwright and a Chrome with WebAssembly.

  lab-smoke.py --chrome CHROME [--yes ORIGINAL.fwsc TESTED.fwsc] [--no FILE.fwsc PRODUCT WORDS] [--listed ORIGINAL.fwsc TESTED.fwsc]

--yes: "Try it", where Crate makes a live screen itself (emu/web, emu/lab.js). ORIGINAL must be on live-screen/patches.txt, which is served here without
it, so that the page has to work it out; TESTED: what the list has as its result.
--no: one that has to be refused, the product it reports (FM-1_909), and what the page must say.
--listed: one that stays on the list: the switch is there at once, off, and switched on the tested package is what gets installed.
No physical devices or network.
"""
import argparse
import base64
from functools import partial
import hashlib
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import importlib.util
import json
from pathlib import Path
from threading import Thread
import time

from playwright.sync_api import sync_playwright

ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "web/build/dist/js/productionExecutable"
spec = importlib.util.spec_from_file_location("usb_smoke", ROOT / "scripts/usb-smoke.py")
smoke = importlib.util.module_from_spec(spec); spec.loader.exec_module(smoke)


def main(args):
    class Files(SimpleHTTPRequestHandler):
        def log_message(self, *a):
            pass

    server = ThreadingHTTPServer(("127.0.0.1", 0), partial(Files, directory=str(WEB)))
    Thread(target=server.serve_forever, daemon=True).start()
    origin = f"http://127.0.0.1:{server.server_port}"
    lines = (ROOT / "live-screen/patches.txt").read_text().splitlines()
    files = {}; drop = set()
    catalog = json.loads((ROOT / "core/src/jvmTest/resources/catalog-sample.json").read_text())
    add = lambda id, name, product, version, b: catalog["firmwares"].append(dict(id=id, name=name, product=product, devices=["m-vave-fm-1"], author="someone",
        kind="synth", color="#ACFF00", version=version, chip="any", pkg=f"fw/{id}.fwsc", size=len(b), sha256=hashlib.sha256(b).hexdigest(), repo="someone/" + id, asset="1"))
    if args.yes:
        original, tested = [p.read_bytes() for p in args.yes]
        sha, result = [hashlib.sha256(b).hexdigest() for b in (original, tested)]
        mine = [l.split() for l in lines[2:] if not l.startswith("no ") and l.split()[3] == sha and len(l.split()) > 6]
        assert mine and mine[0][4] == result, "the list does not have these two"
        entry, version, product = mine[0][:3]
        files["one"] = original; add("one", "ONE", product, version, original); drop.add(sha)
    if args.no:
        other = Path(args.no[0]).read_bytes()
        files["two"] = other
        add("two", "TWO", args.no[1], "1", other)
        drop.add(hashlib.sha256(other).hexdigest())
    if args.listed:
        plain, known = [p.read_bytes() for p in args.listed]
        row = next(l.split() for l in lines[2:] if not l.startswith("no ") and len(l.split()) > 6 and l.split()[3] == hashlib.sha256(plain).hexdigest())
        assert row[4] == hashlib.sha256(known).hexdigest() and row[3] not in drop, "the list does not have these two"
        files[row[0]] = plain; add(row[0], "LISTED", row[2], row[1], plain)
    # The list, newer than the app's own and without these: nobody tried them.
    head = lines[0].split()
    served = "\n".join([" ".join(head[:3] + [str(int(head[3]) + 10**6)]), lines[1]] + [l for l in lines[2:] if not drop & set(l.split())]) + "\n"

    def serve(route):
        url = route.request.url
        if url.startswith(origin + "/"):
            return route.continue_()
        if url.endswith("/catalog.json"):
            return route.fulfill(json=catalog, headers={"Access-Control-Allow-Origin": "*"})
        if url.endswith("/live-screen/patches.txt"):
            return route.fulfill(body=served, headers={"Access-Control-Allow-Origin": "*"})
        for id, b in files.items():
            if url.endswith(f"/fw/{id}.fwsc"):
                return route.fulfill(body=b, headers={"Access-Control-Allow-Origin": "*"})
        route.abort()

    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=args.chrome, args=["--mute-audio"])
        page = browser.new_context(color_scheme="dark").new_page()
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.on("console", lambda m: m.type in ("warning", "error") and "live screen" in m.text and print("page:", m.text, flush=True))
        page.route("**/*", serve)
        page.add_init_script(smoke.PORTS)
        if args.cores:
            page.add_init_script(f"Object.defineProperty(Navigator.prototype, 'hardwareConcurrency', {{get: () => {args.cores}}})")
        page.set_default_timeout(args.wait * 1000); page.set_default_navigation_timeout(args.wait * 1000)
        # (the page behind has a "Try it" of its own: that one plays the firmware)
        button = lambda name: page.locator("dialog.install" if name == "Try it" else "body").get_by_role("button", name=name, exact=True)
        workers = lambda: [w.url.rsplit("/", 1)[-1] for w in page.workers]

        def ask(id, action="Install on my FM-1"):
            page.goto(origin + f"/index.html#/fw/{id}")
            button("Install").click()
            button(action).wait_for()

        def far():
            return int(page.locator("dialog.install .bar").get_attribute("aria-valuenow") or 0)

        if args.yes:
            ask("one")
            assert page.locator("dialog.install input[type=checkbox]").count() == 0
            # Stopping ends the work, and it can be asked again.
            button("Try it").click()
            page.get_by_text("Working out where it paints its screen", exact=True).wait_for()
            page.wait_for_function("() => +document.querySelector('dialog.install .bar')?.getAttribute('aria-valuenow') > 0", timeout=60000)
            assert "lab.js" in workers()
            button("Cancel").click()
            page.wait_for_function("() => !document.querySelector('dialog.install')")
            deadline = time.monotonic() + 5
            while "lab.js" in workers() and time.monotonic() < deadline:
                page.wait_for_timeout(100)
            assert "lab.js" not in workers(), workers()
            print("Cancel: the worker ended", flush=True)

            ask("one")
            start = time.monotonic(); seen = [0]; texts = []
            button("Try it").click()
            while not page.locator("dialog.install input[type=checkbox]").count():
                assert time.monotonic() - start < args.limit, f"still at {seen[-1]}% after {args.limit} s"
                if page.locator("dialog.install .bar").count():
                    try:
                        now = far(); text = page.locator("dialog.install p").first.inner_text(timeout=500)
                    except Exception:
                        continue
                    assert now >= seen[-1], (now, seen[-1])
                    if now != seen[-1]: seen.append(now)
                    if text not in texts: texts.append(text)
                page.wait_for_timeout(250)
            took = time.monotonic() - start
            assert texts == ["Working out where it paints its screen", "Trying it out in Crate's emulator"], texts
            assert len(seen) > 8, seen
            box = page.locator("dialog.install input[type=checkbox]")
            assert box.count() == 1 and box.is_checked() and not button("Try it").count()
            page.get_by_text("Nobody else", exact=False).first.wait_for()
            kept = page.evaluate("localStorage['crate.screens']")
            assert kept and sha in kept and result in kept, kept
            print(f"Try it: made in {took:.0f} s, {len(seen)} steps of progress, the result is the tested one ({result[:12]})", flush=True)

            # What goes to the FM-1 is exactly the tested package.
            page.evaluate("""([file, product]) => { window.files = [file]; window.becomes = [product.slice(0, 8)]; window.longCode = product; }""",
                          [base64.b64encode(tested).decode(), product])
            button("Install with live screen").click()
            page.wait_for_function("() => stats.writes.length === 1", timeout=120000)
            page.wait_for_function("p => JSON.parse(localStorage['crate.library'] || '{}').history?.at(-1)?.sha256 === p", arg=result, timeout=30000)
            # (asked twice for one write: the firmware makes way for its loader, the loader takes the package)
            got = page.evaluate("({errors: stats.errors, upgrades: stats.upgrades, writes: stats.writes})")
            assert got == {"errors": [], "upgrades": 2, "writes": [product[:8]]}, got
            print("Install: the simulated FM-1 got the tested bytes", flush=True)

            # After a reload it is offered at once, switched on as it was installed.
            page.wait_for_function("() => window.onbeforeunload === null")       # (leaving is held up while it writes)
            page.reload()
            ask("one", "Install with live screen")
            box = page.locator("dialog.install input[type=checkbox]")
            assert box.count() == 1 and box.is_checked() and not button("Try it").count()
            button("Not now").click()
            print("Reload: offered again without trying", flush=True)

        if args.no:
            ask("two")
            start = time.monotonic()
            button("Try it").click()
            page.get_by_text("No live screen for this one:", exact=False).wait_for(timeout=args.limit * 1000)
            said = page.get_by_text("No live screen for this one:", exact=False).inner_text()
            assert args.no[2] in said, said
            assert not button("Try it").count() and not page.locator("dialog.install input[type=checkbox]").count() and button("Install on my FM-1").count() == 1
            print(f"Refused in {time.monotonic() - start:.0f} s: {said}", flush=True)
        if args.listed:
            page.goto(origin + "/index.html#/unit")
            page.reload()
            ask(row[0])
            page.evaluate("""([file, product]) => { window.files = [file]; window.becomes = [product.slice(0, 8)]; window.longCode = product; }""",
                          [base64.b64encode(known).decode(), row[2]])
            box = page.locator("dialog.install input[type=checkbox]")
            assert box.count() == 1 and not box.is_checked() and not button("Try it").count()
            box.check()
            button("Install with live screen").wait_for()
            box.uncheck()
            button("Install on my FM-1").wait_for()
            box.check()
            button("Install with live screen").click()
            try:
                page.wait_for_function("p => JSON.parse(localStorage['crate.library'] || '{}').history?.at(-1)?.sha256 === p", arg=row[4], timeout=120000)
            except Exception:
                print(page.locator("dialog.install").inner_text()[:600], page.evaluate("JSON.stringify(stats).slice(0, 400)"), flush=True)
                raise
            got = page.evaluate("({errors: stats.errors, upgrades: stats.upgrades, writes: stats.writes})")
            assert got == {"errors": [], "upgrades": 2, "writes": [row[2][:8]]}, got
            print("Listed: the switch is there, off; switched on, the simulated FM-1 got the tested bytes", flush=True)
        assert not errors, errors
        browser.close()
    print("ok")


if __name__ == "__main__":
    a = argparse.ArgumentParser()
    a.add_argument("--chrome", required=True)
    a.add_argument("--yes", nargs=2, type=Path, metavar=("ORIGINAL", "TESTED"))
    a.add_argument("--no", nargs=3, metavar=("FILE", "PRODUCT", "WORDS"))
    a.add_argument("--listed", nargs=2, type=Path, metavar=("ORIGINAL", "TESTED"))
    a.add_argument("--limit", type=int, default=900, help="seconds one may take")
    a.add_argument("--cores", type=int, help="what the page is told this computer has: under 4, the pieces of the test go one after the other")
    a.add_argument("--wait", type=int, default=15, help="seconds a page or a button may take (more on a busy machine)")
    main(a.parse_args())
