//! cable BASE.fwsc [boot-area donor.fwsc]: an emulated FM-1 at the end of a USB cable, for another program: commands on stdin, answers on stdout.
//! It goes through the whole update as an FM-1 does: the firmware stages the package's update loader and restarts, the boot ROM's part (done here,
//! after m-bootloader's SPEC 6) unpacks that loader from the flash and runs it, the loader writes the flash, and the FM-1 starts from what is there.
//!   s HEX      a MIDI message to the FM-1            r MS       run on for MS milliseconds
//!   k ID 0|1   a key or button up / down              e ENC N    turn an encoder
//!   a          how loud it was since the last time: "a RMS"
//!   p FILE     the display as 57600 u16 little-endian  f FILE     the flash chip as it is
//! After r: "m HEX" for each MIDI message, "u ID NAME" when the USB device appeared, "x" when it went, then ". MS starvations".
use fm1_soc::{fwsc, machine::{Machine, Options}, Action};
use std::io::{BufRead, Write};

const PARM: u32 = 0x01C7FD88;
const CTX: u32 = 0x01C09000;

fn crc16(b: &[u8]) -> u16 { b.iter().fold(0u16, |mut c, x| { c ^= (*x as u16) << 8; for _ in 0..8 { c = if c & 0x8000 != 0 { c << 1 ^ 0x1021 } else { c << 1 }; } c }) }
fn u16le(b: &[u8], i: usize) -> u16 { u16::from_le_bytes([b[i], b[i + 1]]) }
fn u32le(b: &[u8], i: usize) -> usize { u32::from_le_bytes([b[i], b[i + 1], b[i + 2], b[i + 3]]) as usize }

/// The staged loader, unpacked as the boot ROM's code does: (where it goes, its bytes, the stream's end)
fn staged(flash: &[u8], at: usize) -> Result<(u32, Vec<u8>, usize), String> {
    let len = u32le(flash, at + 8);
    if crc16(&flash[at + 2..at + 32]) != u16le(flash, at) || at + len > flash.len() || len < 96 { return Err("the staged loader's record is wrong".into()); }
    let s = &flash[at..at + len]; let h = &s[32..64];
    if crc16(&h[2..32]) != u16le(h, 0) { return Err("the staged loader's header is wrong".into()); }
    let (size, load) = (u32le(h, 4), u32le(h, 8) as u32); let mut out: Vec<u8> = Vec::with_capacity(size); let mut i = 64;
    while i + 8 <= s.len() && out.len() < size {
        let (n, _want) = (u32le(s, i), u32le(s, i + 4)); i += 8; let end = i + n; if end > s.len() { return Err("a block is cut off".into()); }
        while i < end {
            let t = s[i]; i += 1; let more = |i: &mut usize, mut n: usize| { if n == 15 { loop { let b = s[*i]; *i += 1; n += b as usize; if b != 255 { break } } } n };
            let lit = more(&mut i, (t >> 4) as usize); out.extend(&s[i..i + lit]); i += lit; if i >= end { break }
            let d = u16le(s, i) as usize; i += 2; let n = more(&mut i, (t & 15) as usize) + 4; if d == 0 || d > out.len() { return Err("a bad reference".into()); }
            for _ in 0..n { out.push(out[out.len() - d]); }
        }
        i = end;
    }
    if out.len() != size || crc16(&out) != u16le(h, 2) { return Err(format!("the loader unpacks to {} of {size} bytes, or its CRC is wrong", out.len())); }
    Ok((load, out, at + len))
}

struct Fm1 { m: Machine, o: Options, resets: u32, name: Option<String>, loader: bool, id: u32, e: f64, n: u64 }
impl Fm1 {
    fn plug(m: &mut Machine) { m.soc.usb_plug(); m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 }); }
    /// What the boot ROM and the boot area do after a restart: an update that was asked for, else the firmware on the flash.
    fn boot(&mut self) -> Result<(), String> {
        let parm: Vec<u8> = (0..80).map(|i| fm1_core::Bus::read8(&mut self.m.soc, PARM + i)).collect(); let flash = self.m.soc.flash.mem.clone();
        let asked = crc16(&parm[2..80]) == u16le(&parm, 0) && u16le(&parm, 0) != 0 && u16le(&parm, 2) != 0;
        if asked {
            let at = u32le(&parm, 72); let (load, code, end) = staged(&flash, at)?;
            let mut m = Machine::from_image(vec![0xff; 16], load, &self.o); m.soc.flash.load(&flash);
            for (i, b) in code.iter().enumerate() { fm1_core::Bus::write8(&mut m.soc, load + i as u32, *b); }
            for (i, b) in parm.iter().enumerate() { fm1_core::Bus::write8(&mut m.soc, PARM + i as u32, *b); }
            // the updater's context (SPEC 6.4): entry, area base, the clock / pin object, the key, the request's private bytes
            let key = fwsc::flash_key(&flash).unwrap_or(0) as u32;
            for (i, w) in [0x02000120u32, 0x4000, CTX + 32, key, 0, PARM + 40].iter().enumerate() { fm1_core::Bus::write32(&mut m.soc, CTX + 4 * i as u32, *w); }
            for (i, w) in [0u32, 24_000_000, 240_000_000].iter().enumerate() { fm1_core::Bus::write32(&mut m.soc, CTX + 32 + 4 * i as u32, *w); }
            fm1_core::Bus::write8(&mut m.soc, CTX + 32 + 48, 17);
            m.cpu.regs[0] = CTX; m.cpu.regs[1] = end as u32; m.cpu.sp = CTX - 16;
            Self::plug(&mut m); self.m = m; self.loader = true; eprintln!("boot: the update loader, {} bytes at {load:08x}", code.len());
        } else if !self.loader {
            // it restarted by itself, with the same firmware on the flash: the machine has done that already
            eprintln!("restarted by itself");
        } else {
            // the package's own way in, on the flash as the loader left it
            let pkg = container(&flash)?; let mut m = Machine::from_package(&pkg, None, &self.o)?; m.soc.restore_flash(&flash);
            Self::plug(&mut m); self.m = m; self.loader = false; eprintln!("boot: the firmware on the flash");
        }
        self.resets = self.m.soc.resets; self.name = None; Ok(())
    }
    fn run(&mut self, ms: u64, out: &mut impl Write) -> Result<(), String> {
        let mut left = ms as i64;
        while left > 0 {
            let t = self.m.soc.periph.ms(); let step = left.min(5) as u64;
            while self.m.soc.periph.ms() < t + step && self.m.soc.resets == self.resets { self.m.run(4000)?; for s in self.m.soc.periph.audio.drain(..) { self.e += s as f64 * s as f64; self.n += 1; } }
            left -= (self.m.soc.periph.ms() - t).max(1) as i64;
            if self.m.soc.resets != self.resets { if self.name.is_some() { writeln!(out, "x").unwrap(); } self.boot()?; continue }
            let now = self.m.soc.usb.product().map(|s| s.trim_end_matches('\0').to_string());
            if now != self.name { if self.name.is_some() { writeln!(out, "x").unwrap(); } if let Some(n) = &now { self.id += 1; writeln!(out, "u {} {n}", self.id).unwrap(); } self.name = now; }
            for m in self.m.soc.usb.midi_take() { writeln!(out, "m {}", m.iter().map(|b| format!("{b:02x}")).collect::<String>()).unwrap(); }
        }
        Ok(())
    }
}
/// A package around a flash image, so that Machine::from_package takes it: the header, one entry, the flash.
fn container(flash: &[u8]) -> Result<Vec<u8>, String> {
    let mask = |b: &mut [u8]| { let mut k = 0xffffu16; for x in b { *x ^= k as u8; k = if k & 0x8000 != 0 { k << 1 ^ 0x1021 } else { k << 1 }; } };
    let mut h = vec![0u8; 20 * 0x2f]; let mut e = [0u8; 0x50]; e[8..12].copy_from_slice(&(h.len() as u32).to_le_bytes()); e[12..16].copy_from_slice(&(flash.len() as u32).to_le_bytes()); mask(&mut e);
    h[0x40..0x90].copy_from_slice(&e); h[8] = 1; let c = crc16(&h[2..0x40]); h[..2].copy_from_slice(&c.to_le_bytes()); mask(&mut h[..0x40]);
    let mut o = vec![]; for i in 0..20 { o.extend(&h[i * 0x2f..(i + 1) * 0x2f]); o.push(0x7d); } o.extend(flash); if flash[..20].iter().all(|b| *b == 0x7d) { return Err("odd flash".into()); } Ok(o)
}

fn main() {
    let a: Vec<String> = std::env::args().collect(); let pkg = std::fs::read(&a[1]).unwrap();
    let mhz = std::env::var("MHZ").ok().and_then(|v| v.parse().ok()).unwrap_or(240);
    let flash_part = if std::env::var("CHIP").as_deref() == Ok("new") { fm1_soc::FlashPart::Uc25hq80 } else { fm1_soc::FlashPart::P25q80 };
    let o = Options { mhz, jit: true, cpu1_survives: true, flash_part, ..Default::default() };
    let mut m = Machine::from_package(&pkg, None, &o).unwrap(); Fm1::plug(&mut m); let resets = m.soc.resets;
    let mut u = Fm1 { m, o, resets, name: None, loader: false, id: 0, e: 0., n: 0 }; let (stdin, stdout) = (std::io::stdin(), std::io::stdout()); let mut out = std::io::BufWriter::new(stdout.lock());
    for line in stdin.lock().lines() {
        let line = line.unwrap(); let w: Vec<&str> = line.split(' ').collect(); let n = |i: usize| w[i].parse::<i64>().unwrap();
        let r = match w[0] {
            "s" => { let b: Vec<u8> = (0..w[1].len() / 2).map(|i| u8::from_str_radix(&w[1][2 * i..2 * i + 2], 16).unwrap()).collect(); u.m.soc.usb.midi_send(&b); Ok(()) }
            "r" => u.run(n(1) as u64, &mut out),
            "k" => { u.m.soc.periph.apply(&Action::Key { id: n(1) as u8, down: n(2) == 1 }); Ok(()) }
            "e" => { u.m.soc.periph.apply(&Action::Enc { enc: n(1) as u8, clicks: n(2) as i32 }); Ok(()) }
            "a" => { writeln!(out, "a {}", (u.e / u.n.max(1) as f64).sqrt().round()).unwrap(); u.e = 0.; u.n = 0; Ok(()) }
            "p" => { let b: Vec<u8> = u.m.soc.lcd.fb[..57600].iter().flat_map(|c| c.to_le_bytes()).collect(); std::fs::write(w[1], b).map_err(|e| e.to_string()) }
            "f" => std::fs::write(w[1], &u.m.soc.flash.mem).map_err(|e| e.to_string()),
            _ => Err("unknown command".into()),
        };
        match r { Ok(()) => writeln!(out, ". {} {}", u.m.soc.periph.ms(), u.m.soc.refill.starved).unwrap(), Err(e) => writeln!(out, "! {}", e.replace('\n', " ")).unwrap() } out.flush().unwrap();
    }
}
