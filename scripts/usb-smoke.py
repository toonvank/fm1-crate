#!/usr/bin/env python3
"""Offline browser test after :web:jsBrowserDistribution. Requires Python Playwright.

Optional: --mirror DIR from fm1-base's mirror_test --out DIR, --stock FILE for the two-write path.
Uses a fake microphone and a simulated MIDI port. No physical devices or network required.
"""
import argparse
import base64
from functools import partial
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
import io
from pathlib import Path
import struct
from threading import Thread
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
window.stats = {other:0, off:0, writes:[], errors:[], checks:0, upgrades:0};
const stats = window.stats;
const port = (id,name) => ({id,name,state:"connected",async open(){return this},async close(){return this}});
const other = port("b","Keyboard Update");
other.send = () => stats.other++;
midi.inputs.set("bi",port("bi",other.name)); midi.outputs.set("bo",other);
let input, output, identity, addr, loader=false, image;
const receive = data => input.onmidimessage?.({data});
function ask() {
    const n = Math.min(4096, image.length-addr);
    const a = n > 0 ? addr : loader ? 0xf0000000 : 0xe0000000;
    receive(frame(48, [0,a&255,(a>>>8)&255,(a>>>16)&255,a>>>24,n&255,n>>>8,0]));
}
function answer(data) {
    if (data[1] === 34 && data[2] === 36 && data.length === 6) {
        stats.upgrades++;
        const file = window.files[stats.writes.length];
        image = bytes(file).filter((_,i) => i >= 960 || i%48 !== 47); addr=0;
        ask(); return;
    }
    const m = bits(data.slice(1,-1),7,8), b = m.slice(6,-1);
    if (m[2] === 17) {
        stats.checks++;
        receive(frame(17,[...new TextEncoder().encode(identity),0]));
    } else if (m[2] === 80 && b[0] === 2) {
        let part = [];
        for (const x of bytes(window.display)) {
            part.push(x);
            if (x === 247) {receive(Uint8Array.from(part)); part=[]}
        }
    } else if (m[2] === 80 && b[0] === 0) stats.off++;
    else if (m[2] === 48) {
        if (addr < image.length) {
            if (!b.slice(8).every((x,i) => x === image[addr+i])) stats.errors.push("different bytes");
            addr += b.length-8; ask();
        } else {
            if (String.fromCharCode(...b.slice(8)) !== "success\0") stats.errors.push("missing success");
            const next = loader ? (stats.writes.length === 0 ? "FM-1_015" : "FM-1_910") : "ota-FM-1_015";
            if (loader) stats.writes.push(next);
            loader = !loader;
            setTimeout(() => attach(loader ? "Felucca Update" : next === "FM-1_015" ? "FM1" : "Renamed Synth",next),20);
        }
    }
}
function attach(name, id, twoPorts=false) {
    identity=id;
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
window.attach=attach;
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

    def serve(route):
        url = route.request.url
        if url.startswith(origin + "/"):
            return route.continue_()
        if url.endswith("/catalog.json"):
            return route.fulfill(path=ROOT / "core/src/jvmTest/resources/catalog-sample.json",
                                 headers={"Access-Control-Allow-Origin": "*"})
        if args.stock and url.endswith("/FM-1_015.fwsc"):
            return route.fulfill(path=args.stock, headers={"Access-Control-Allow-Origin": "*"})
        route.abort()

    with sync_playwright() as pw:
        browser = pw.chromium.launch(executable_path=args.chrome, args=[
            "--mute-audio", "--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream"])
        page = browser.new_page()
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

            if args.mirror:
                page.evaluate("s => window.display = s", base64.b64encode((args.mirror / "stream.syx").read_bytes()).decode())
            button("Show live screen").click()
            wait("Live from the FM-1")
            expected = (args.mirror / "screen.bin").read_bytes() if args.mirror else b"\xf8\x00" * 57600
            rgb = bytearray()
            for v, in struct.iter_unpack(">H", expected):
                rgb.extend([(v >> 11) * 255 // 31, ((v >> 5) & 63) * 255 // 63, (v & 31) * 255 // 31, 255])
            page.wait_for_function("""s => {
                const actual = document.querySelector('.mirror canvas')?.getContext('2d').getImageData(0,0,240,240).data;
                const wanted = atob(s);
                return actual && actual.every((x,i) => x === wanted.charCodeAt(i));
            }""", arg=base64.b64encode(rgb).decode(), timeout=12000)
            button("Stop mirroring").click()
            page.wait_for_function("() => window.stats.off === 1")
            print("USB screen: 57,600 pixels match, stopped cleanly", flush=True)
            painted = page.evaluate("window.display")
            page.evaluate("window.display = ''")
            button("Show live screen").click()
            page.get_by_text("No screen data.", exact=False).wait_for()
            page.wait_for_function("() => window.stats.off === 2")
            assert page.evaluate("stats.upgrades") == 0
            print("No mirror support: timed out and released the port", flush=True)

            button("Choose audio input").click()
            page.locator(".panel .chip").first.click()
            page.locator(".panel button.rec").click()
            page.get_by_text("Stop 0:02", exact=True).click()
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
                button("Install both steps").click()
                button("Done").wait_for(timeout=45000)
                button("Done").click()
                wait("USB · FM-1_910")
                assert page.evaluate("stats.writes") == ["FM-1_015", "FM-1_910"]
                assert page.evaluate("stats.upgrades") == 4
                print("V15 and target: both transfers verified, renamed return recognized", flush=True)
            if args.preview:
                with page.expect_file_chooser() as pick:
                    page.get_by_text("Try a .fwsc file", exact=True).click()
                pick.value.set_files(args.preview)
                page.get_by_text("of one core", exact=False).wait_for(timeout=30000)
                page.wait_for_function("""() => {
                    const c = document.querySelector('.screen canvas');
                    return c && c.getContext('2d').getImageData(0,0,240,240).data.some((x,i) => i % 4 !== 3 && x > 40);
                }""", timeout=30000)
                assert button("Record").count() == 0
                print("Preview runs, without a recorder", flush=True)
            assert page.evaluate("stats.other") == 0 and not page.evaluate("stats.errors")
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
    parser.add_argument("--mirror", type=Path)
    parser.add_argument("--stock", type=Path)
    parser.add_argument("--preview", type=Path, help="Local playable .fwsc to run muted")
    main(parser.parse_args())
