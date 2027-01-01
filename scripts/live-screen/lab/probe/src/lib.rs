//! An emulated FM-1 on an emulated USB cable, and the host's side of fm1-base's mirror protocol.
use fm1_soc::{machine::{Machine, Options}, Action};

pub struct Unit { pub m: Machine }
impl Unit {
    pub fn new(pkg: &[u8]) -> Result<Unit, String> { Unit::at(pkg, 120) }
    pub fn at(pkg: &[u8], mhz: u64) -> Result<Unit, String> {
        let o = Options { mhz, jit: true, cpu1_survives: true, ..Default::default() };
        let mut m = Machine::from_package(pkg, None, &o)?;
        beyond(&mut m);
        m.soc.usb_plug();
        m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
        Ok(Unit { m })
    }
    /// A clock between two whole MHz: a change of timing smaller than any hand makes.
    pub fn at_khz(pkg: &[u8], khz: u64) -> Result<Unit, String> {
        let o = Options { mhz: 240, jit: true, cpu1_survives: true, ..Default::default() };
        let mut m = Machine::from_package(pkg, None, &o)?;
        beyond(&mut m);
        m.soc.periph.hz = khz * 1000 * m.soc.periph.cycle_ticks;
        m.soc.usb_plug();
        m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
        Ok(Unit { m })
    }
    pub fn ms(&self) -> u64 { self.m.soc.periph.ms() }
    pub fn run(&mut self, ms: u64) -> Result<(), String> {
        let end = self.ms() + ms;
        while self.ms() < end { self.m.run(4000)?; self.m.soc.periph.audio.clear(); }
        Ok(())
    }
    pub fn act(&mut self, a: Action) { self.m.soc.periph.apply(&a); }
    pub fn send(&mut self, b: &[u8]) { self.m.soc.usb.midi_send(b); }
    pub fn take(&mut self) -> Vec<Vec<u8>> { self.m.soc.usb.midi_take() }
    pub fn fb(&self) -> &[u16] { &self.m.soc.lcd.fb[..240 * 240] }
}

/// FLASH_FROM: a flash file as an update loader left it. What it has beyond the image (code files of the firmware's own, its storage) goes into this one,
/// which begins with the image alone.
pub fn beyond(m: &mut Machine) {
    if let Ok(p) = std::env::var("FLASH_FROM") {
        let nor = std::fs::read(p).expect("FLASH_FROM"); let n = nor.len().min(m.soc.flash.mem.len());
        m.soc.flash.mem[0x93000..n].copy_from_slice(&nor[0x93000..n]);
    }
}

pub fn frame(cmd: u8, body: &[u8]) -> Vec<u8> {
    let n = body.len();
    let mut p = vec![0, 0x59, cmd, n as u8, (n >> 8) as u8, (n >> 16) as u8];
    p.extend(body);
    p.push(!body.iter().fold(0u8, |a, b| a.wrapping_add(*b)));
    let (mut acc, mut nb, mut o) = (0u32, 0, vec![0xF0]);
    for b in p { acc |= (b as u32) << nb; nb += 8; while nb >= 7 { o.push((acc & 127) as u8); acc >>= 7; nb -= 7; } }
    if nb > 0 { o.push((acc & 127) as u8); }
    o.push(0xF7); o
}
pub fn unframe(m: &[u8]) -> Option<(u8, Vec<u8>)> {
    if m.len() < 9 || m[0] != 0xF0 || *m.last()? != 0xF7 { return None; }
    let (mut acc, mut nb, mut p) = (0u32, 0, Vec::new());
    for &b in &m[1..m.len() - 1] { acc |= (b as u32) << nb; nb += 7; if nb >= 8 { p.push(acc as u8); acc >>= 8; nb -= 8; } }
    if p.len() < 7 || p[0] != 0 || p[1] != 0x59 { return None; }
    let n = p[3] as usize | (p[4] as usize) << 8 | (p[5] as usize) << 16;
    if p.len() < 7 + n { return None; }
    let body = p[6..6 + n].to_vec();
    (p[6 + n] == !body.iter().fold(0u8, |a, b| a.wrapping_add(*b))).then_some((p[2], body))
}

/// What the computer shows, built from the USB messages alone.
pub struct View { pub fb: Vec<u16>, pub rects: u32, pub inputs: Vec<Vec<u8>>, pub hello: Option<Vec<u8>>, pub bytes: usize }
impl View {
    pub fn new() -> View { View { fb: vec![0; 57600], rects: 0, inputs: vec![], hello: None, bytes: 0 } }
    pub fn feed(&mut self, msg: &[u8]) {
        let Some((cmd, b)) = unframe(msg) else { return };
        self.bytes += msg.len();
        match cmd {
            0x50 => self.hello = Some(b),
            0x53 => self.inputs.push(b),
            0x52 if b.len() == 7 => { self.rects += 1; let c = (b[5] as u16) << 8 | b[6] as u16;
                for y in b[1] as usize..(b[1] as usize + b[3] as usize).min(240) { for x in b[0] as usize..(b[0] as usize + b[2] as usize).min(240) { self.fb[y * 240 + x] = c; } } }
            0x51 if b.len() > 5 => { self.rects += 1;
                let (x, y, w, h) = (b[0] as usize, b[1] as usize, b[2] as usize, b[3] as usize);
                let (mut cache, mut cur, mut i, mut at) = ([0u16; 64], 0u16, 5, 0usize);
                while i < b.len() { let op = b[i]; i += 1;
                    let n = if op < 128 { op as usize + 1 } else if op < 192 { cur = cache[(op & 63) as usize]; 1 }
                        else { if i + 2 > b.len() { return } cur = (b[i] as u16) << 8 | b[i + 1] as u16; i += 2; cache[((cur as u32).wrapping_mul(40503) >> 10 & 63) as usize] = cur; (op & 63) as usize + 1 };
                    for _ in 0..n { if w > 0 && at < w * h { let (px, py) = (x + at % w, y + at / w); if px < 240 && py < 240 { self.fb[py * 240 + px] = cur; } } at += 1; } } }
            _ => {}
        }
    }
}
