#!/usr/bin/env python3
"""Offline browser test after :web:jsBrowserDistribution. Requires Python Playwright.

Optional: --mirror DIR with stream.syx and screen.bin, from fm1-base's mirror_test --out DIR or recorded from a firmware with
Big Screen 1 or 2 (may be given more than once), --stock FILE for the two-write path,
--kmen ORIGINAL TESTED for the live screen prompt and both transfers of the tested package.
Also plays a simulated keyboard through the MIDI routes. Uses a fake microphone and simulated MIDI ports. No physical devices or network required.
"""
import argparse
import base64
from functools import partial
import hashlib
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import io
import json
from pathlib import Path
import struct
from threading import Thread
import time
import wave

from playwright.sync_api import sync_playwright


ROOT = Path(__file__).resolve().parents[1]
WEB = ROOT / "web/build/dist/js/productionExecutable"

PORTS = r"""
const midi = {inputs: new Map(), outputs: new Map()};
Object.defineProperty(navigator, "requestMIDIAccess", {value: async () => midi});
Object.defineProperty(navigator.permissions, 'query', {value: async () => ({state:'granted'})});
const bytes = s => Uint8Array.from(atob(s), c => c.charCodeAt(0));
function bits(src, from, to) {
    let acc=0, n=0, out=[];
    for (const x of src) {
        acc |= x << n; n += from;
        while (n >= to) {out.push(acc & ((1 << to)-1)); acc >>>= to; n -= to}
    }
    if (to === 7 && n) out.push(acc);
    return out;
}
function frame(cmd,b) {
    const raw = [0,89,cmd,b.length & 255,b.length>>8,0,...b,~b.reduce((x,y)=>x+y,0)&255];
    return Uint8Array.from([240,...bits(raw,8,7),247]);
}
// What Crate puts on the canvas. Reading it back is no use: Chrome changes some 60 pixels then, against fingerprinting.
const put = CanvasRenderingContext2D.prototype.putImageData;
CanvasRenderingContext2D.prototype.putImageData = function(d, ...at) {
    if (this.canvas.closest('.mirror')) window.drawn = d.data.slice();
    return put.call(this, d, ...at);
};
window.stats = {other:0, off:0, writes:[], errors:[], checks:0, upgrades:0, open:[], permits:[], sounds:[0, 0], asked:{66:0, 70:0, 76:0}, notes:[], late:[]};
const stats = window.stats;
function port(id, name) {
    const ears = new Set(); let open = false;
    return {id, name, state: "connected", async open() { open = true; return this }, async close() { open = false; return this },
        addEventListener(_, f) { ears.add(f) }, removeEventListener(_, f) { ears.delete(f) },
        hear(data) { if (open) { this.onmidimessage?.({data}); ears.forEach(f => f({data})) } }};
}
window.keys = port("k", "Arturia MiniLab mkII MIDI 1");
window.plugKeys = () => { midi.inputs.set("k", keys); midi.outputs.set("ko", Object.assign(port("ko", keys.name), {send: () => stats.other++})); midi.onstatechange?.() };
window.press = s => keys.hear(Uint8Array.from(s.split(" "), x => parseInt(x, 16)));
const other = port("b","Keyboard Update");
other.send = () => stats.other++;
midi.inputs.set("bi",port("bi",other.name)); midi.outputs.set("bo",other);
let input, output, identity, addr, loader=false, image;
const receive = data => input.hear(data);
function ask() {
    const n = Math.min(4096, image.length-addr);
    const a = n > 0 ? addr : loader ? 0xf0000000 : 0xe0000000;
    receive(frame(48, [0,a&255,(a>>>8)&255,(a>>>16)&255,a>>>24,n&255,n>>>8,0]));
}
function play() {
    let part = [];
    for (const x of bytes(window.display)) {
        part.push(x);
        if (x === 247) {receive(Uint8Array.from(part)); part=[]}
    }
}
// The add-on is asked ten times a second and sends what the firmware paints meanwhile: 400 messages each time, once through, then the display stands still.
let parts = [], partsOf = null;
function paint() {
    if (partsOf !== window.display) {
        partsOf = window.display; parts = []; let part = [];
        for (const x of bytes(partsOf)) { part.push(x); if (x === 247) { parts.push(Uint8Array.from(part)); part = []; } }
    }
    for (const m of parts.splice(0, 400)) receive(m);
}
const speaks = () => {const b = bytes(window.display); return b[1] === 125 ? b[2] : 0};
let writing = false;
function answer(data) {
    if (data[0] !== 240) { (writing || loader ? stats.late : stats.notes).push([...data].map(x => x.toString(16).padStart(2, "0")).join(" ")); return; }
    if (data[1] === 125) {
        stats.asked[data[2]]++;
        if (data[2] === 76) { if (atob(window.display.slice(0, 8)).charCodeAt(2) === 76) paint(); return; }
        const all = data.at(-2) === 1;
        if (data[2] === speaks() && (all || data[2] === 66)) all ? play() : receive(Uint8Array.from([240,125,66,83,1,2,112,1,112,1,0,247]));
        return;
    }
    if (data[1] === 34 && data[2] === 36 && data.length === 6) {
        stats.upgrades++; writing = true;
        if (window.refuses) { window.refuses = false; return; }
        const file = window.files[stats.writes.length];
        image = bytes(file).filter((_,i) => i >= 960 || i%48 !== 47); addr=0;
        ask(); return;
    }
    const m = bits(data.slice(1,-1),7,8), b = m.slice(6,-1);
    if (m[2] === 17) {
        stats.checks++;
        const reply = b[0] === 1 && window.longCode?.startsWith(identity) ? window.longCode : identity;
        receive(frame(17,[...new TextEncoder().encode(reply),0]));
    } else if (m[2] === 49) {
        stats.open.push(identity);
        if (window.fm1Open) receive(frame(49,[70,77,67,49,1,7,0,1,0,2,0,0,16,0,...Array(33).fill(0)]));
    } else if (m[2] === 50) {
        // FM1 Open takes an update only after this, and only the one it was asked about: body[6..] is the package's SHA-256
        stats.permits.push(identity);
        if (window.fm1Open) receive(frame(50,[window.noPermit ? 1 : 0]));
    } else if (m[2] === 33 || m[2] === 34) {
        // the official V15: room for its sounds, and the sounds
        stats.sounds[m[2] - 33]++;
        if (identity === "FM-1_015") receive(frame(0,[0]));
    } else if (m[2] === 80 && b[0] === 2) {
        if (!speaks()) play();
    } else if (m[2] === 80 && b[0] === 0) stats.off++;
    else if (m[2] === 48) {
        if (addr < image.length) {
            if (!b.slice(8).every((x,i) => x === image[addr+i])) stats.errors.push("different bytes");
            addr += b.length-8; ask();
        } else {
            if (String.fromCharCode(...b.slice(8)) !== "success\0") stats.errors.push("missing success");
            const next = loader ? (window.becomes ?? ["FM-1_015", "FM-1_910"])[stats.writes.length] : "ota-FM-1_015";
            if (loader) {
                stats.writes.push(next);
                if (window.afterPatch) { partsOf = null; window.drawn = null; window.display = window.afterPatch; }
            }
            loader = !loader;
            setTimeout(() => attach(loader ? "Felucca Update" : next === "FM-1_015" ? "FM1" : "Renamed Synth",next),20);
        }
    }
}
function attach(name, id, twoPorts=false) {
    identity=id; writing=false;
    input=port("i",twoPorts ? name : `MIDIIN2 (${name} 2)`); output=port("o",twoPorts ? name : `MIDIOUT2 (${name} 3)`);
    midi.inputs.delete("i2"); midi.outputs.delete("o2");
    if (twoPorts) {
        const second=port("o2",`MIDIOUT2 (${name})`);
        second.send=() => stats.other++;
        midi.inputs.set("i2",port("i2",`MIDIIN2 (${name})`)); midi.outputs.set("o2",second);
    }
    output.send=answer;
    midi.inputs.set("i",input); midi.outputs.set("o",output);
    midi.onstatechange?.();
}
window.attach=attach; window.repaint=play;
window.display=btoa(String.fromCharCode(...frame(82,[0,0,240,240,0,248,0])));
attach("OM-1","FM-1_910");
"""


def main(args):
    class Files(SimpleHTTPRequestHandler):
        def log_message(self, *args):
            pass

    # AudioWorklet modules are fetched outside Playwright's page route in Chrome.
    server = ThreadingHTTPServer(("127.0.0.1", 0), partial(Files, directory=str(WEB)))
    Thread(target=server.serve_forever, daemon=True).start()
    origin = f"http://127.0.0.1:{server.server_port}"
    catalog = json.loads((ROOT / "core/src/jvmTest/resources/catalog-sample.json").read_text())
    downloads = []
    if args.kmen:
        original, tested = [p.read_bytes() for p in args.kmen]
        sha = "69cb5eb5ea1325f9f7e84b7d43abd13d8fac598d19248c701d3459921882e93a"
        result = hashlib.sha256(tested).hexdigest()
        listed = [l.split() for l in (ROOT / "live-screen/patches.txt").read_text().splitlines()]
        assert hashlib.sha256(original).hexdigest() == sha and any(l[:1] == ["kmen"] and l[3:5] == [sha, result] and len(l) > 6 for l in listed), "not KMEN and its tested patch"
        catalog["firmwares"].append(dict(id="kmen", name="KMEN", product="FM-1_236900", devices=["m-vave-fm-1"],
            author="spiralshawty", kind="groove", color="#ACFF00", fmhub={"data": {"image": "docs/card.png"}},
            version="1.0-1.13", chip="new", pkg="fw/kmen.fwsc", size=len(original), sha256=sha, repo="oliverstej-ux/kmen-fm1", asset="942276279"))

    def serve(route):
        url = route.request.url
        if url.startswith(origin + "/"):
            return route.continue_()
        if url.endswith("/catalog.json"):
            return route.fulfill(json=catalog, headers={"Access-Control-Allow-Origin": "*"})
        if args.kmen and url.endswith("/fw/kmen.fwsc"):
            downloads.append(url)
            # First attempt: damaged download. Later attempts must reuse the checked original.
            body = original if len(downloads) > 1 else original[:-1] + bytes([original[-1] ^ 1])
            return route.fulfill(body=body, headers={"Access-Control-Allow-Origin": "*"})
        if args.kmen_card and url.endswith("/kmen-fm1/HEAD/docs/card.png"):
            return route.fulfill(path=args.kmen_card)
        if args.stock and url.endswith("/FM-1_015.fwsc"):
            return route.fulfill(path=args.stock, headers={"Access-Control-Allow-Origin": "*"})
        route.abort()

    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=args.chrome, args=[
            "--mute-audio", "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"])
        page = browser.new_context(color_scheme="dark").new_page()
        errors = []
        page.on("pageerror", lambda e: errors.append(str(e)))
        page.route("**/*", serve)
        page.add_init_script(PORTS)
        page.goto(origin + "/index.html#/unit")
        page.set_default_timeout(10000)
        button = lambda name: page.get_by_role("button", name=name, exact=True)
        wait = lambda text: page.get_by_text(text, exact=True).first.wait_for()
        try:
            wait("USB · FM-1_910")
            page.evaluate("attach('OM-1', 'FM-1_911')")
            wait("USB · FM-1_911")
            page.evaluate("attach('FM-1', 'FM-1_912', true)")
            wait("USB · FM-1_912")
            page.evaluate("attach('Unknown Box', 'FM-1_920')")
            page.get_by_role("button", name="MIDIOUT2 (Unknown Box 3) is my FM-1").click()
            wait("USB · FM-1_920")
            page.reload()
            page.evaluate("attach('Unknown Box', 'FM-1_920')")
            wait("USB · FM-1_920")
            print("Renamed ports, manual identification, reload: OK", flush=True)

            painted = page.evaluate("window.display")
            page.evaluate("plugKeys()")
            route = page.locator(".route", has=page.get_by_text("Arturia MiniLab mkII", exact=True))
            route.wait_for()
            def played(message, expected, to=page):
                to.evaluate("m => { stats.notes = []; press(m); }", message)
                to.wait_for_timeout(30)
                assert to.evaluate("stats.notes") == expected, (message, to.evaluate("stats.notes"))
            played("90 3c 64", [])
            plays = route.get_by_role("button", name="Plays FM-1", exact=True)
            plays.click()
            wait("Play something to test it")
            played("90 3c 64 40 50", ["90 3c 64", "90 40 50"])
            wait("E4 · channel 1")
            played("f0 22 24 00 00 f7 f0 00 20 6b 7f f7 fe", [])
            route.get_by_label("From").select_option("1")
            route.get_by_label("To").select_option("3")
            page.wait_for_timeout(100)
            played("99 24 64 90 3c 64", ["92 3c 64"])
            if args.shots:
                page.locator(".routes").screenshot(path=args.shots / "routes.png")
            page.evaluate("stats.notes = []")
            plays.click()
            page.wait_for_function("() => stats.notes.join() === '82 3c 00'")
            played("90 3c 64", [])
            plays.click()
            route.get_by_label("From").select_option("")
            route.get_by_label("To").select_option("")
            page.wait_for_timeout(100)
            # The live screen and a route share the FM-1's ports, whichever ends first.
            button("Show live screen").click()
            wait("Live from the FM-1")
            played("90 3c 64", ["90 3c 64"])
            button("Stop mirroring").click()
            page.wait_for_timeout(300)
            played("80 3c 00", ["80 3c 00"])
            button("Show live screen").click()
            wait("Live from the FM-1")
            plays.click()
            page.wait_for_timeout(200)
            page.evaluate("() => { window.drawn = null; repaint(); }")
            page.wait_for_function("() => window.drawn")
            button("Stop mirroring").click()
            plays.click()
            page.reload()
            page.evaluate("() => { attach('Unknown Box', 'FM-1_920'); plugKeys(); }")
            wait("USB · FM-1_920")
            page.wait_for_timeout(300)
            played("90 3c 64 80 3c 00", ["90 3c 64", "80 3c 00"])
            # A second tab waits for its turn, stays silent while firmware is written, and never doubles a note.
            tab = page.context.new_page()
            tab.route("**/*", serve)
            tab.add_init_script(PORTS)
            tab.goto(origin + "/index.html#/unit")
            tab.evaluate("() => { attach('Unknown Box', 'FM-1_920'); plugKeys(); }")
            tab.get_by_text("Crate already does this in another tab.", exact=True).wait_for()
            played("90 3c 64", [], tab)
            played("90 3c 64", ["90 3c 64"])
            tab.evaluate("""() => { navigator.locks.request('crate-install', () => new Promise(done => window.written = done)); new BroadcastChannel('crate').postMessage('install'); }""")
            page.wait_for_timeout(200)
            played("90 3e 64", [])
            tab.evaluate("written()")
            page.wait_for_timeout(200)
            played("90 3e 64", ["90 3e 64"])
            page.bring_to_front()                    # Chrome does not lay out a page behind another
            button("On").click()
            tab.get_by_text("Play something to test it", exact=True).wait_for()
            played("90 3c 64", ["90 3c 64"], tab)
            tab.close()
            page.bring_to_front()
            assert plays.get_attribute("aria-pressed") == "false"
            plays.click()                            # one press starts it again
            button("On").wait_for()
            page.wait_for_timeout(300)
            played("90 3c 64 80 3c 00", ["90 3c 64", "80 3c 00"])
            page.evaluate("stats.off = 0")
            print("MIDI routing: notes, channels, no SysEx, note-offs, shared ports, reload, two tabs: OK", flush=True)
            red = b"\xf8\x00" * 57600
            row = lambda y: bytes([240, 125, 70, 83, 1, y & 127, y >> 7, 0, 0, 127, 0, 112, 3, 113, 0, 112, 3, 247])
            tile = bytes([240, 125, 66, 83, 2, 0, 0, 0, 0, 112, 1, 112, 1, 0x73, 112, 0] + [0x6f, 127] * 28 + [247, 240, 125, 66, 83, 3, 247])
            shows = [("fm1-base", base64.b64decode(painted), red), ("Big Screen 1", b"".join(map(row, range(240))), red), ("Big Screen 2", tile, red)]
            shows += [(d.name, (d / "stream.syx").read_bytes(), (d / "screen.bin").read_bytes()) for d in args.mirror]
            def check_pixels(expected):
                assert len(expected) == 240 * 240 * 2
                rgb = bytearray()
                for v, in struct.iter_unpack(">H", expected):
                    rgb.extend([(v >> 11) * 255 // 31, ((v >> 5) & 63) * 255 // 63, (v & 31) * 255 // 31, 255])
                page.wait_for_function("""s => {
                    const actual = window.drawn;
                    const wanted = atob(s);
                    return actual && actual.length === wanted.length && actual.every((x,i) => x === wanted.charCodeAt(i));
                }""", arg=base64.b64encode(rgb).decode(), timeout=12000)
            for name, stream, expected in shows:
                page.evaluate("s => { window.display = s; window.drawn = null; stats.off = 0; stats.asked = {66:0, 70:0, 76:0} }", base64.b64encode(stream).decode())
                button("Show live screen").click()
                wait("Live from the FM-1")
                check_pixels(expected)
                speaks = {70: 1, 66: 2, 76: 3}.get(stream[2]) if stream[1] == 125 else None
                if speaks:
                    n = page.evaluate("k => stats.asked[k]", stream[2])
                    page.wait_for_function("([k, n]) => stats.asked[k] >= n + 2", arg=[stream[2], n])
                if args.shots:
                    page.locator(".usb-screen").screenshot(path=args.shots / f"{name}.png")
                    button("Fill the monitor").click()
                    page.wait_for_function("() => document.fullscreenElement?.className === 'mirror'")
                    page.wait_for_timeout(300)
                    page.screenshot(path=args.shots / f"{name}-full.png")
                    page.evaluate("document.exitFullscreen()")
                    page.wait_for_function("() => !document.fullscreenElement")
                button("Stop mirroring").click()
                if speaks:
                    page.wait_for_timeout(1300)
                    n = page.evaluate("k => stats.asked[k]", stream[2])
                    page.wait_for_timeout(1300)
                    assert page.evaluate("k => stats.asked[k]", stream[2]) == n
                else:
                    page.wait_for_function("() => window.stats.off === 1")
                print(f"USB screen, {name}: 57,600 pixels match, stopped cleanly", flush=True)
            page.evaluate("stats.off = 1")
            page.evaluate("window.display = ''")
            button("Show live screen").click()
            page.get_by_text("No screen data.", exact=False).wait_for()
            page.wait_for_function("() => window.stats.off === 2")
            assert page.evaluate("stats.upgrades") == 0
            print("No mirror support: timed out and released the port", flush=True)

            page.evaluate("""() => {
                const media = navigator.mediaDevices, real = media.enumerateDevices.bind(media);
                media.enumerateDevices = async () => {
                    const all = (await real()).filter(d => d.kind === 'audioinput'), fm1 = all.find(d => d.deviceId && d.deviceId !== 'default');
                    return all.map(d => ({kind: d.kind, deviceId: d.deviceId, label: window.sound && d === fm1 ? window.sound : d.label}));
                };
            }""")
            button("Record").click()
            page.get_by_text("None of these goes by the name of your FM-1", exact=False).wait_for()
            assert page.locator(".panel:not(.routes) .chip").count() > 0 and page.get_by_text("Stop 0:", exact=False).count() == 0
            page.evaluate("window.sound = 'pid.codes Test PID Analog Stereo'")
            button("Record").click()
            page.get_by_text("Stop 0:02", exact=True).click()
            assert page.locator(".panel:not(.routes) .chip").count() == 0
            with page.expect_download() as save:
                button("Save sound (WAV)").click()
            with wave.open(io.BytesIO(save.value.path().read_bytes())) as wav:
                assert (wav.getnchannels(), wav.getframerate(), wav.getsampwidth()) == (2, 44100, 2)
                assert wav.getnframes() > 44100 and any(wav.readframes(wav.getnframes()))
                print("USB recording: stereo WAV,", wav.getnframes(), "frames", flush=True)
            page.evaluate("s => window.display = s", painted)
            button("Show live screen").click()
            wait("Live from the FM-1")
            if args.stock:
                target = bytearray([125] * 4000)
                for i, c in enumerate(b"FM-1_910"):
                    target[i * 48 + 47] = c + i + 1
                page.evaluate("a => window.files = a", [base64.b64encode(f).decode() for f in (args.stock.read_bytes(), target)])
                with page.expect_file_chooser() as pick:
                    page.get_by_text("Install a .fwsc file", exact=True).click()
                pick.value.set_files({"name": "synth.fwsc", "mimeType": "application/octet-stream", "buffer": bytes(target)})
                button("Install both steps").wait_for()
                page.wait_for_function("() => window.stats.off === 3")
                assert page.evaluate("stats.upgrades") == 0
                # A key is held down, and played on during the whole install.
                page.evaluate("() => { stats.notes = []; press('90 30 64'); window.playing = setInterval(() => press('90 3c 64 80 3c 00'), 7); }")
                button("Install both steps").click()
                page.wait_for_function("() => stats.upgrades === 1")
                page.evaluate("window.before = stats.notes.slice()")
                button("Done").wait_for(timeout=45000)
                assert "80 30 00" in page.evaluate("before") and not page.evaluate("stats.late"), page.evaluate("stats.late.slice(0, 9)")
                page.wait_for_timeout(300)
                page.evaluate("() => { clearInterval(playing); stats.notes = []; }")
                button("Done").click()
                wait("USB · FM-1_910")
                played("90 3c 64 80 3c 00", ["90 3c 64", "80 3c 00"])
                assert page.evaluate("stats.writes") == ["FM-1_015", "FM-1_910"]
                assert page.evaluate("stats.upgrades") == 4
                print("V15 and target: both transfers verified, renamed return recognized", flush=True)
                def choose():
                    with page.expect_file_chooser() as pick:
                        page.get_by_text("Install a .fwsc file", exact=True).click()
                    pick.value.set_files({"name": "synth.fwsc", "mimeType": "application/octet-stream", "buffer": bytes(target)})
                assert page.evaluate("stats.open") == []
                page.evaluate("() => { window.fm1Open = true; stats.writes = []; attach('FM-1', 'FM-1_8000014'); }")
                wait("USB · FM-1_8000014")
                # FM1 Open makes way for the official V15 only, when asked as M-VAVE's own page asks. If it says no, nothing is written.
                page.evaluate("window.noPermit = true")
                choose()
                page.get_by_text("M-VAVE's FM1 Open", exact=False).first.wait_for()
                if args.shots:
                    page.screenshot(path=args.shots / "fm1-open.png")
                button("Install both steps").click()
                page.get_by_text("did not let V15 on", exact=False).wait_for(timeout=30000)
                page.get_by_text("open.m-vave.com/fm1-workbench", exact=False).first.wait_for()
                assert page.evaluate("stats.writes") == [] and page.evaluate("stats.upgrades") == 4 and page.evaluate("stats.permits") == ["FM-1_8000014"]
                button("Close").click()
                # It says yes: V15, V15's own sounds back (FM1 Open keeps other things in their place), then the firmware.
                page.evaluate("window.noPermit = false")
                choose()
                button("Install both steps").click()
                button("Done").wait_for(timeout=60000)
                button("Done").click()
                assert page.evaluate("stats.writes") == ["FM-1_015", "FM-1_910"] and page.evaluate("stats.upgrades") == 8
                assert page.evaluate("stats.permits") == ["FM-1_8000014"] * 2 and page.evaluate("stats.sounds") == [4, 32], page.evaluate("[stats.permits, stats.sounds]")
                page.evaluate("() => { window.fm1Open = false; stats.writes = []; attach('FM-1', 'FM-1_8000500'); }")
                wait("USB · FM-1_8000500")
                choose()
                button("Install both steps").click()
                button("Done").wait_for(timeout=45000)
                button("Done").click()
                assert page.evaluate("stats.writes") == ["FM-1_015", "FM-1_910"] and page.evaluate("stats.upgrades") == 12
                assert set(page.evaluate("stats.open")) == {"FM-1_8000014", "FM-1_8000500"} and page.evaluate("stats.sounds") == [4, 32]
                target[2000:2016] = b"FELUCCA-LOADER-1"
                encoded = [base64.b64encode(f).decode() for f in (args.stock.read_bytes(), target)]
                for refuses, files, becomes in ((False, encoded[1:], ["FM-1_910"]), (True, encoded, ["FM-1_015", "FM-1_910"])):
                    page.evaluate("([r, f, b]) => { window.refuses = r; window.files = f; window.becomes = b; stats.writes = []; attach('FM-1', 'FM-1_180'); }", [refuses, files, becomes])
                    wait("USB · FM-1_180")
                    choose()
                    button("Install on my FM-1").click()
                    button("Done").wait_for(timeout=60000)
                    button("Done").click()
                    assert page.evaluate("stats.writes") == becomes
                print("Felucca's loader: one write straight over another firmware; when that is refused, by way of V15", flush=True)
                print("FM1 Open: refused, nothing written; allowed, V15 with its sounds, then the firmware. Another firmware with such a code: by way of V15, sounds left alone", flush=True)
            if args.kmen:
                # Exercise the viewer even if the package was installed outside Crate.
                stream, screen = next(((data, pixels) for _, data, pixels in shows if data.startswith(b"\xf0\x7dLW")),
                                      (bytes.fromhex("f07d4c570000600100002c00f7 f07d4c57000000020000000178f7"), None))
                page.evaluate("""([file, pixels]) => {
                    window.files = [file]; window.becomes = ["FM-1_236"]; stats.writes = []; stats.upgrades = 0;
                    window.display = ""; window.afterPatch = pixels; window.longCode = "FM-1_236900";
                    attach("KMEN FM-1", "FM-1_236");
                }""", [base64.b64encode(x).decode() for x in (tested, stream)])
                wait("USB · FM-1_236")
                patch = button("Patch & show live screen")
                # The same product code can also be running a build that already streams.
                page.evaluate("s => window.display = s", painted)
                button("Show live screen").click()
                wait("Live from the FM-1")
                button("Stop mirroring").click()
                page.evaluate("window.display = ''")
                button("Record").click()
                page.locator(".rec.live").wait_for()
                button("Show live screen").click()
                page.get_by_text("Finish your recording", exact=False).wait_for()
                assert not patch.count() and not downloads
                page.locator(".rec.live").click()
                button("Record").wait_for()
                button("Show live screen").click()
                wait("Patch KMEN for live screen?")
                patch.wait_for()
                page.wait_for_function("() => document.activeElement?.textContent === 'Not now'")
                if args.shots:
                    if args.kmen_card:
                        page.wait_for_function("() => document.querySelector('dialog.install img')?.naturalWidth > 0")
                    page.locator("dialog.install").screenshot(path=args.shots / "patch.png")
                button("Not now").click()
                assert page.evaluate("stats.upgrades") == 0 and not downloads
                button("Show live screen").click()
                patch.click()
                page.get_by_text("Checksum mismatch", exact=False).wait_for()
                assert page.evaluate("stats.upgrades") == 0
                button("Close").click()
                # The on-install choice is optional and reversible, also when the package is cached.
                page.evaluate("location.hash = '#/fw/kmen'")
                button("Install").click()
                button("Install on my FM-1").wait_for()
                switch = page.locator("dialog.install input[type=checkbox]")
                assert switch.count() == 1 and not switch.is_checked()
                switch.check()
                button("Install with live screen").wait_for()
                if args.shots:
                    page.set_viewport_size({"width": 1280, "height": 1200})          # the whole dialog, down to its button
                    page.locator("dialog.install").screenshot(path=args.shots / "add-live.png")
                    page.set_viewport_size({"width": 1280, "height": 720})
                switch.uncheck()
                button("Install on my FM-1").wait_for()
                button("Not now").click()
                page.evaluate("location.hash = '#/unit'")
                for change in ("window.longCode = 'FM-1_236901'", "attach('KMEN FM-1','FM-1_236')"):
                    button("Show live screen").click()
                    patch.wait_for()
                    page.evaluate(change)
                    patch.click()
                    page.get_by_text("no longer reports", exact=False).wait_for()
                    assert page.evaluate("stats.upgrades") == 0
                    page.evaluate("window.longCode = 'FM-1_236900'")
                    button("Close").click()
                print("KMEN: corrupt package, cancel, toggle, same prefix and replacement port: no upgrade", flush=True)
                button("Show live screen").wait_for()
                start = time.monotonic()
                button("Show live screen").click()
                page.wait_for_function("() => document.querySelector('dialog.install .btn.main')?.textContent.includes('Patch')", timeout=4000)
                print(f"Patch warning shown in {time.monotonic() - start:.2f} s", flush=True)
                assert len(downloads) == 2 and page.evaluate("stats.upgrades") == 0
                patch.click()
                page.get_by_text("Live from the FM-1", exact=True).wait_for(timeout=45000)
                assert page.evaluate("stats.writes") == ["FM-1_236"] and page.evaluate("stats.upgrades") == 2
                assert page.evaluate("JSON.parse(localStorage['crate.library']).history.at(-1).sha256") == result
                assert button("Update").count() == 0 and not page.evaluate("stats.errors")
                if screen is not None:
                    check_pixels(screen)
                    if args.shots:
                        page.locator(".usb-screen").screenshot(path=args.shots / "after-patch.png")
                button("Stop mirroring").click()
                page.evaluate("window.display = ''")
                button("Show live screen").click()
                # A patched firmware says nothing until it paints: Crate waits for that (two minutes), and never offers the patch again.
                page.locator(".usb-screen").get_by_text("Waiting for a redraw.", exact=False).wait_for()
                page.wait_for_timeout(6000)
                assert not patch.count() and page.evaluate("stats.upgrades") == 2
                assert page.locator(".usb-screen").get_by_text("Waiting for a redraw.", exact=False).count() == 1
                print("KMEN: tested bytes transferred, one write, automatically mirroring, no repeat prompt", flush=True)
            if args.preview:
                with page.expect_file_chooser() as pick:
                    page.get_by_text("Try a .fwsc file", exact=True).click()
                pick.value.set_files(args.preview)
                try:
                    page.get_by_text("of one core", exact=False).wait_for(timeout=30000)
                except Exception:
                    print("The preview does not run. The page says:", page.locator("main, body").first.inner_text()[:600], flush=True)
                    raise
                page.wait_for_function("""() => {
                    const c = document.querySelector('.screen canvas');
                    return c && c.getContext('2d').getImageData(0,0,240,240).data.some((x,i) => i % 4 !== 3 && x > 40);
                }""", timeout=30000)
                assert button("Record").count() == 0
                print("Preview runs, without a recorder", flush=True)
            assert page.evaluate("stats.other") == 0 and not page.evaluate("stats.errors") and not page.evaluate("stats.late")
            assert not errors, errors
        except Exception:
            print(page.locator("body").inner_text()[:1800], page.evaluate("stats"), errors, flush=True)
            raise
        finally:
            browser.close()
            server.shutdown()
            server.server_close()


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--chrome")
    parser.add_argument("--mirror", type=Path, action="append", default=[])
    parser.add_argument("--shots", type=Path, help="Folder for pictures of the live screen, also of the whole monitor")
    parser.add_argument("--stock", type=Path)
    parser.add_argument("--kmen", type=Path, nargs=2, metavar=("ORIGINAL", "TESTED"))
    parser.add_argument("--kmen-card", type=Path, help="Local copy of KMEN's docs/card.png for screenshots")
    parser.add_argument("--preview", type=Path, help="Local playable .fwsc to run muted")
    main(parser.parse_args())
