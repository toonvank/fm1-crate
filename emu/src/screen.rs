//! A live screen for a firmware that nobody tried before. `recipe` finds, in the emulator, where it starts the transfers to its display and where it has
//! its USB-MIDI packets: what core's ScreenRecipe says. `check` plays the patched one next to the original, and only what is as good as the original passes.
//! scripts/live-screen/live.c is what gets sent, core's ScreenBuild.kt puts it in.

use fm1_core::{Bus, Cpu, Shape};
use fm1_soc::{fwsc, machine::{Machine, Options}, picture_hash, Action, FlashPart, Place, See};
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};

/// Where a long piece of work is, in thousandths, and whether it must end.
#[derive(Default)]
pub struct Work { pub done: AtomicU32, pub stop: AtomicBool }
impl Work {
    /// `ms` of `of` in a step that goes `from`..`to`.
    fn at(&self, from: u32, to: u32, ms: u64, of: u64) -> Result<(), String> {
        self.done.fetch_max(from + ((to - from) as u64 * ms.min(of) / of.max(1)) as u32, Ordering::Relaxed);
        #[cfg(target_arch = "wasm32")]
        web::tell(self.done.load(Ordering::Relaxed));
        if self.stop.load(Ordering::Relaxed) { Err("stopped".into()) } else { Ok(()) }
    }
}

/// In a browser (emu/web) there is one thread and nobody can look at `Work` while it runs: what works at the same time elsewhere goes one after the
/// other, and the page is told how far it is.
#[cfg(target_arch = "wasm32")]
pub mod web {
    use std::sync::atomic::{AtomicU32, Ordering};
    #[link(wasm_import_module = "env")]
    extern "C" { fn lab_at(thousandths: u32); }
    static FROM: AtomicU32 = AtomicU32::new(0);
    static SPAN: AtomicU32 = AtomicU32::new(1000);
    static TOLD: AtomicU32 = AtomicU32::new(u32::MAX);
    /// What a `Work` says from now on is this part of the whole.
    pub fn part(from: u32, to: u32) { FROM.store(from, Ordering::Relaxed); SPAN.store(to - from, Ordering::Relaxed); }
    pub fn tell(done: u32) {
        let v = FROM.load(Ordering::Relaxed) + done.min(1000) * SPAN.load(Ordering::Relaxed) / 1000;
        if TOLD.swap(v, Ordering::Relaxed) != v { unsafe { lab_at(v) } }
    }

    // ---- `check` in three workers, as its three threads elsewhere: a piece each, then `judged` with what they found.
    use super::{alone, asked_plain, judge, stops, watched, Alone, Part, Watched, Work};
    /// This one does a single piece: it says how far that is.
    pub(super) static PIECE: AtomicU32 = AtomicU32::new(0);
    fn n(o: &mut Vec<u8>, v: u64) { o.extend(v.to_le_bytes()); }
    fn bytes(o: &mut Vec<u8>, b: &[u8]) { n(o, b.len() as u64); o.extend(b); }
    fn notes(o: &mut Vec<u8>, l: &[Vec<u8>]) { n(o, l.len() as u64); for m in l { bytes(o, m); } }
    fn put(o: &mut Vec<u8>, a: &Alone) { n(o, a.starved); n(o, a.loud.to_bits()); n(o, a.fb.len() as u64); for c in &a.fb { o.extend(c.to_le_bytes()); } }
    struct Read<'a>(&'a [u8]);
    impl Read<'_> {
        fn take(&mut self, len: usize) -> Result<&[u8], String> {
            if self.0.len() < len { return Err("the emulator failed".into()); }
            let (a, b) = self.0.split_at(len); self.0 = b; Ok(a)
        }
        fn n(&mut self) -> Result<u64, String> { Ok(u64::from_le_bytes(self.take(8)?.try_into().unwrap())) }
        fn f(&mut self) -> Result<f64, String> { Ok(f64::from_bits(self.n()?)) }
        fn bytes(&mut self) -> Result<Vec<u8>, String> { let l = self.n()? as usize; Ok(self.take(l)?.to_vec()) }
        fn notes(&mut self) -> Result<Vec<Vec<u8>>, String> { (0..self.n()?).map(|_| self.bytes()).collect() }
        fn alone(&mut self) -> Result<Alone, String> {
            let (starved, loud, l) = (self.n()?, self.f()?, self.n()? as usize);
            Ok(Alone { starved, loud, fb: self.take(2 * l)?.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect() })
        }
    }
    /// Piece 0 and 2 play the original, 1 the patched one with and without a viewer. What it found, for `judged`.
    pub fn piece(original: &[u8], patched: &[u8], new_chip: bool, which: usize) -> Result<Vec<u8>, String> {
        PIECE.store(1, Ordering::Relaxed);
        let (work, all) = (Work::default(), [const { AtomicU32::new(0) }; 3]);
        let w = Part { w: &work, all: &all, me: which.min(2) };
        let mut o = Vec::new();
        match which {
            0 => {
                let (a, b) = (alone(original, new_chip, 240, &w, 0, 270)?, alone(original, new_chip, 238, &w, 270, 540)?);
                let plain = asked_plain(original, new_chip, 240, &w, 540, 1000)?;
                put(&mut o, &a); put(&mut o, &b); n(&mut o, plain.0); notes(&mut o, &plain.1);
            }
            1 => {
                let (p, l) = alone(patched, new_chip, 240, &w, 0, 250).and_then(|p| Ok((p, watched(patched, new_chip, &w, 250, 1000)?))).map_err(stops)?;
                put(&mut o, &p);
                n(&mut o, l.starved); notes(&mut o, &l.notes);
                for v in [l.usb as u64, l.transfers as u64, l.msgs as u64, l.bad as u64, l.exact.to_bits(), l.last.to_bits(), l.matches.to_bits(), l.more.to_bits(), l.after] { n(&mut o, v); }
            }
            _ => { put(&mut o, &alone(original, new_chip, 236, &w, 0, 500)?); put(&mut o, &alone(original, new_chip, 239, &w, 500, 1000)?); }
        }
        w.at(0, 1000, 1, 1)?;
        Ok(o)
    }
    /// What `check` says, from its three pieces.
    pub fn judged(original: &[u8], new_chip: bool, first: &[u8], second: &[u8], third: &[u8]) -> Result<String, String> {
        PIECE.store(1, Ordering::Relaxed);
        let (mut a, mut b, mut c) = (Read(first), Read(second), Read(third));
        let (q0, q1) = (a.alone()?, a.alone()?);
        let plain = (a.n()?, a.notes()?);
        let p = b.alone()?;
        let live = Watched { starved: b.n()?, notes: b.notes()?, usb: b.n()? != 0, transfers: b.n()? as u32, msgs: b.n()? as u32, bad: b.n()? as u32, exact: b.f()?, last: b.f()?, matches: b.f()?, more: b.f()?, after: b.n()? };
        let q = [q0, q1, c.alone()?, c.alone()?];
        let (work, all) = (Work::default(), [const { AtomicU32::new(0) }; 3]);
        judge(original, new_chip, &q, &plain, &p, &live, &Part { w: &work, all: &all, me: 0 })
    }
}

const FLASH: u32 = 0x0200_0000;
const RAM: std::ops::Range<u32> = 0x01C0_0000..0x01C8_0000;
const PX: usize = 240 * 240;

struct Unit { m: Machine }
impl Unit {
    fn at(pkg: &[u8], new_chip: bool, mhz: u64, jit: bool) -> Result<Unit, String> {
        let o = Options { mhz, jit, cpu1_survives: true, flash_part: if new_chip { FlashPart::Uc25hq80 } else { FlashPart::P25q80 }, ..Default::default() };
        let mut m = Machine::from_package(pkg, None, &o)?;
        m.soc.usb.per_ms = 12;
        m.soc.usb_plug();
        m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
        Ok(Unit { m })
    }
    fn ms(&self) -> u64 { self.m.soc.periph.ms() }
    fn run(&mut self, ms: u64) -> Result<(), String> {
        let end = self.ms() + ms;
        while self.ms() < end { self.m.run(4000)?; self.m.soc.periph.audio.clear(); }
        Ok(())
    }
    fn act(&mut self, a: Action) { self.m.soc.periph.apply(&a) }
    fn send(&mut self, b: &[u8]) { self.m.soc.usb.midi_send(b) }
    fn take(&mut self) -> Vec<Vec<u8>> { self.m.soc.usb.midi_take() }
    fn fb(&self) -> &[u16] { &self.m.soc.lcd.fb[..PX] }
}

/// M-VAVE's "who are you?": 0, 0x59, the question, no length and the checksum of nothing, seven bits to a byte.
const WHO: [u8; 10] = [0xF0, 0x00, 0x32, 0x45, 0x00, 0x00, 0x00, 0x40, 0x7F, 0xF7];

// ---------------------------------------------------------------- where

/// The transfers it makes to its display and its limits, from the first seconds and some playing. Every instruction is looked at, so on a slow clock.
fn watch(pkg: &[u8], new_chip: bool, w: &Work) -> Result<(Unit, See), String> {
    let mut u = Unit::at(pkg, new_chip, 24, false)?;
    u.m.soc.see = Some(Default::default());
    u.m.cpu.watch = true;
    let mut step = 0;
    while u.ms() < 5000 {
        w.at(0, 400, u.ms(), 5000)?;
        while u.ms() > 2500 + step * 50 {
            match step % 6 { 0 => u.act(Action::Key { id: 21, down: true }), 2 => u.act(Action::Key { id: 21, down: false }), 4 => u.act(Action::Enc { enc: (step / 6 % 7) as u8, clicks: 1 }), _ => {} }
            step += 1;
        }
        if u.m.run(20_000).is_err() { break; }          // what it did before it stopped still counts
        u.m.soc.periph.audio.clear();
    }
    let see = *u.m.soc.see.take().unwrap_or_default();
    Ok((u, see))
}

/// Where its USB-MIDI packets are, out (to the FM-1) and in: seen on the bus while it answers and plays. And, as this is at its own speed, which limits
/// it sets to where code may run: a firmware that has much to do does not get that far on the slow clock of `watch`.
fn usb(pkg: &[u8], new_chip: bool, w: &Work) -> Result<(u32, u32, bool, Vec<u32>), String> {
    let mut u = Unit::at(pkg, new_chip, 240, true)?;
    u.m.soc.see = Some(Default::default());
    let (mut up, mut asked) = (0, 0);
    while u.ms() < 13_000 {
        if u.run(10).is_err() { break; }
        u.take();
        w.at(0, 400, u.ms(), 9000)?;
        if up == 0 { if u.m.soc.usb.midi_eps().1 == 0 { continue; } up = u.ms(); }
        if u.ms() - asked >= 97 { asked = u.ms(); u.send(&WHO); u.send(&[0x90, 60, if asked % 2 == 0 { 90 } else { 0 }]); }
        // (a firmware with two buffers takes turns, so both were there long before)
        if u.ms() > up + if u.m.soc.usb.rx_at.is_empty() || u.m.soc.usb.tx_at.is_empty() { 9000 } else { 3000 } { break; }
    }
    let limits: Vec<u32> = u.m.soc.see.take().map_or(Vec::new(), |s| s.limits.iter().map(|l| l.1).collect());
    let s = &u.m.soc.usb;
    let (o, i) = s.midi_eps();
    let ep = o & 15;
    if !(ep == 1 || ep == 4) || i & 15 != ep { return Err(format!("its USB-MIDI is on endpoint {ep}")); }
    let mut rx: Vec<u32> = s.rx_at.iter().filter(|x| x.0 == ep).map(|x| x.1).collect();
    let tx: Vec<u32> = s.tx_at.iter().filter(|x| x.0 == ep).map(|x| x.1).collect();
    rx.sort_unstable();
    let (Some(&first), Some(&last), Some(&to)) = (rx.first(), rx.last(), tx.last()) else { return Err("it does not answer over USB".into()) };
    let two = (last - first) / 4;
    if rx.len() > 2 || two > 127 || rx.iter().chain(&tx).any(|a| a & 3 != 0 || !RAM.contains(a)) { return Err("its USB packets are somewhere else".into()); }
    Ok((first | two << 25, to, ep == 4, limits))
}

/// An instruction, or two that run together.
struct Item { at: usize, len: usize, moves: bool, pair: bool }

/// Whether an instruction does the same in another place.
fn moves(s: &Shape) -> bool {
    let word = |w: &str| s.text.match_indices(w).any(|(i, _)| {
        let edge = |c: Option<char>| !c.is_some_and(|c| c.is_ascii_alphanumeric() || c == '_');
        edge(s.text[..i].chars().next_back()) && edge(s.text[i + w.len()..].chars().next())
    });
    let has = |w: &str| s.text.contains(w);
    s.target.is_none() && s.blocks == 0 && !(has("goto") || has("call") || has("rts") || has("if") || has("rti") || has("trap") || has("idle") || has("sp") || has("testset")
        || has("lockset") || has("rets") || has("reti") || word("pc") || word("rep") || word("R") && s.text.starts_with("rep") || s.text.ends_with('{'))
}

/// Which whole instructions around the one at `at` can make way for a jump of `need` bytes: from, the one's start, to.
fn window(x: &[u8], runs: u32, at: usize, need: usize) -> Result<(usize, usize, usize), String> {
    let cpu = Cpu::default();
    let shape = |i: usize| { let mut b = [0u8; 8]; let n = x.len().saturating_sub(i).min(8); b[..n].copy_from_slice(&x[i..i + n]); cpu.shape(u64::from_le_bytes(b), runs.wrapping_add(i as u32)) };
    // Code can only be read from its start on: from a little before, whichever start gets to this instruction.
    let read = |from: usize| {
        let (mut i, mut items, mut to, mut under, mut hit) = (from, Vec::<Item>::new(), HashSet::new(), 0u32, false);
        while i < (at + 0x180).min(x.len()) {
            hit |= i == at;
            let Some(s) = shape(i) else { items.push(Item { at: i, len: 2, moves: false, pair: false }); i += 2; continue };
            if let Some(t) = s.target { to.insert(t.wrapping_sub(runs) as usize); }
            let free = under == 0 && moves(&s);
            let joined = items.last().is_some_and(|p| p.pair);
            if joined { let p = items.last_mut().unwrap(); p.len += s.len as usize; p.moves &= free; p.pair = s.pair; }
            else { items.push(Item { at: i, len: s.len as usize, moves: free, pair: s.pair }); }
            if !s.pair { under = under.saturating_sub(1) + s.blocks; }
            i += s.len as usize;
        }
        hit.then_some((items, to))
    };
    let (items, to) = [0x300, 0x302, 0x200, 0x202, 0x80, 0x82, 0x40, 0x42].iter().find_map(|b| read(at.saturating_sub(*b))).ok_or("its code was not understood")?;
    let i = items.iter().position(|u| u.at <= at && at < u.at + u.len).unwrap();
    for j in 0..6.min(i + 1) { for k in 0..6 {
        let Some(w) = items.get(i - j..=i + k) else { break };
        let (a, z) = (w[0].at, w[w.len() - 1].at + w[w.len() - 1].len);
        if z - a >= need && w.iter().all(|u| u.moves) && !to.iter().any(|&t| a < t && t < z) { return Ok((a, items[i].at, z)); }
    } }
    Err("there is no room for the jump".into())
}

fn u32_at(x: &[u8], i: usize) -> usize { u32::from_le_bytes(x[i..i + 4].try_into().unwrap()) as usize }

/// "at limits places receives.sends", as core's ScreenRecipe reads it. `size`: of what gets sent. Err: why it can't have a live screen.
pub fn recipe(pkg: &[u8], new_chip: bool, size: usize, w: &Work) -> Result<String, String> {
    let u = fwsc::unpack(pkg)?;
    let x = &u.xip[..];
    let app = u.entry("app.bin").ok_or("it has no application")?;
    let (from, len) = (app.offset, app.size);
    #[cfg(not(target_arch = "wasm32"))]
    let (seen, usb) = std::thread::scope(|s| {
        let usb = s.spawn(|| usb(pkg, new_chip, w));
        (watch(pkg, new_chip, w), usb.join().unwrap_or_else(|_| Err("the emulator failed".into())))
    });
    // (each of the two counts to 400 by itself)
    #[cfg(target_arch = "wasm32")]
    let (seen, usb) = {
        let (a, b) = (Work::default(), Work::default());
        web::part(0, 500);
        let usb = usb(pkg, new_chip, &a);
        web::part(200, 700);
        let seen = watch(pkg, new_chip, &b);
        web::part(0, 1000);
        w.at(0, 400, 1, 1)?;
        (seen, usb)
    };
    let ((mut unit, see), (rx, tx, four, fast)) = (seen?, usb?);
    if see.places.is_empty() { return Err("it paints in another way".into()); }
    let mut places = Vec::new();          // where the code runs less its place in the area, registers, how, from, start, to
    for (&pc, p) in &see.places {
        let at = if pc >= FLASH { (pc - FLASH) as usize } else {
            let code: Vec<u8> = (0..24).map(|i| unit.m.soc.read8(pc.wrapping_sub(8) + i)).collect();
            let mut all = x.windows(24).enumerate().filter(|(_, w)| *w == &code[..]);
            match (all.next(), all.next()) { (Some((i, _)), None) => i + 8, _ => return Err("the code that paints is not in the flash as it is".into()) }
        };
        let Place { address, count, least, most } = *p;
        if address == 0 { return Err("where its picture is, is in no register".into()); }
        if count == 0 && least != most { return Err("how large its picture is, is in no register".into()); }
        if !(from..from + len).contains(&at) { return Err("the code that paints is outside the application".into()); }
        let regs = address.trailing_zeros() | if count != 0 { count.trailing_zeros() << 4 } else { 256 | most << 12 } | if four { 1024 } else { 0 };
        let runs = pc.wrapping_sub(at as u32);
        let far = pc < FLASH && pc.abs_diff(FLASH + (from + len) as u32) > 0x3F_0000;
        let (a, i, z) = window(x, runs, at, if far { 12 } else { 4 })?;
        places.push((runs, regs, far as u32, a, i, z));
    }
    places.sort_by_key(|p| p.3);
    if places.windows(2).any(|p| p[0].5 > p[1].3) { return Err("its places overlap".into()); }
    let up = |v: usize, to: usize| v.div_ceil(to) * to;
    let room = up(size, 4) + places.iter().map(|p| 76 + p.5 - p.3).sum::<usize>();
    // At the end of the application, in what is free there; else after it, and what follows moves up.
    let used = x[from..from + len].iter().rposition(|&b| b != 0xff).map_or(0, |i| i + 1);
    let mut put = (from + len).saturating_sub(room) & !15;
    if put < from + used + 16 { put = up(from + len, 16); }
    let end = FLASH as usize + up(put + room, 4);
    // It tells the chip where code may run: that must reach as far as what is added.
    let (mut limits, mut found, mut missing) = (Vec::new(), HashSet::new(), HashSet::new());
    for &(pc, v) in &see.limits {
        if !(FLASH as usize..end).contains(&(v as usize)) || pc < FLASH { continue; }
        let c = (pc - FLASH) as usize;
        let hit = (from.max(c.saturating_sub(200))..c).rev().find(|&i| x[i] >> 4 == 0xc && x[i + 1] == 0xff && u32_at(x, i + 2) == v as usize);
        match hit { Some(i) => { found.insert(v); limits.push(i + 2); } None => { missing.insert(v); } }
    }
    // One it only set at its own speed: nobody saw which instruction did, so the number must be in its code once.
    for v in fast {
        if !(FLASH as usize..end).contains(&(v as usize)) || found.contains(&v) { continue; }
        let mut hits = (from..from + len - 6).filter(|&i| x[i] >> 4 == 0xc && x[i + 1] == 0xff && u32_at(x, i + 2) == v as usize);
        match (hits.next(), hits.next()) { (Some(i), None) => { found.insert(v); limits.push(i + 2); } _ => { missing.insert(v); } }
    }
    if missing.difference(&found).next().is_some() { return Err("it limits where code may run".into()); }
    limits.sort_unstable(); limits.dedup();
    let list: Vec<String> = limits.iter().map(|l| format!("{l:x}")).collect();
    let places: Vec<String> = places.iter().map(|&(runs, regs, how, a, i, z)| format!("{a:x}.{i:x}.{z:x}.{regs:x}.{how:x}{}", if runs == FLASH { String::new() } else { format!(".{runs:x}") })).collect();
    Ok(format!("{put:x} {} {} {rx:x}.{tx:x}", if list.is_empty() { "-".into() } else { list.join(",") }, places.join(";")))
}

// ---------------------------------------------------------------- as good as the original?

/// What a viewer makes of the messages (core's AddOn), and what is wrong with them.
struct View { fb: Vec<u16>, cover: Vec<bool>, last: [u16; 8], newest: usize, cmd: u8, win: [usize; 4], second: bool, cur: usize, left: usize, half: Option<u8>, next: usize, total: usize, at: usize, msgs: u32, bad: u32, pictures: Vec<u64> }
impl View {
    fn new(fb: &[u16]) -> View {
        View { fb: fb.to_vec(), cover: vec![false; PX], last: [0; 8], newest: 0, cmd: 0, win: [0, 0, 239, 239], second: false, cur: 0, left: 0, half: None, next: 0, total: 0, at: 1, msgs: 0, bad: 0, pictures: Vec::new() }
    }
    fn open(&mut self) {
        let [a, b, c, d] = self.win;
        self.cur = 0; self.half = None; self.left = (c + 1).saturating_sub(a) * (d + 1).saturating_sub(b);
    }
    fn byte(&mut self, b: u8) {
        let Some(h) = self.half.take() else { self.half = Some(b); return };
        if self.left == 0 { return; }
        let w = (self.win[2] + 1).saturating_sub(self.win[0]).max(1);
        let (x, y) = (self.win[0] + self.cur % w, self.win[1] + self.cur / w);
        if x < 240 && y < 240 { self.fb[y * 240 + x] = (h as u16) << 8 | b as u16; self.cover[y * 240 + x] = true; }
        self.cur += 1; self.left -= 1;
    }
    /// False: not one of these.
    fn feed(&mut self, m: &[u8]) -> bool {
        let m = &m[m.iter().rposition(|b| *b == 0xF0).unwrap_or(0)..];
        if m.len() < 5 || m[..3] != [0xF0, 0x7D, b'L'] || !matches!(m[3], b'W' | b'X') { return false; }
        if m.len() < 9 { self.bad += 1; return true; }
        let v = |b: &[u8]| b[0] as usize | (b[1] as usize) << 7 | (b[2] as usize) << 14;
        let (head, mut d) = (v(&m[4..]), &m[7..m.len() - 1]);
        let (raw, command, at) = (head >> 20 & 1 == 1, head >> 19 & 1 == 1, head & 0x7FFFF);
        // "X": once more, as the firmware sent something of its own meanwhile
        if m[3] == b'X' && at == self.at { return true; }
        self.at = at; self.msgs += 1;
        if at == 0 { if d.len() < 3 { self.bad += 1; return true; } self.total = v(d); d = &d[3..]; self.next = 0; self.last = [0; 8]; self.newest = 0; }
        if at != self.next {
            self.bad += 1;
            if at < self.next { return true; }
            let gone = (at - self.next) / 2;
            self.cur += gone; self.left = self.left.saturating_sub(gone); self.next = at;
        }
        if raw { self.plain(command, d) } else { self.runs(d) }
        if self.next == self.total { self.pictures.push(picture_hash(&self.fb)); }
        true
    }
    fn plain(&mut self, command: bool, d: &[u8]) {
        let by: Vec<u8> = d.chunks_exact(2).map(|p| p[0] | p[1] << 7).collect();
        self.next += by.len();
        let pair = |i: usize| (by[i] as usize) << 8 | by[i + 1] as usize;
        let four = self.total == 4 && by.len() == 4;
        if command { self.cmd = by.last().copied().unwrap_or(0); if self.cmd == 0x2C { self.open(); } }
        else if self.cmd == 0x2A || self.cmd == 0x2B { if four { let i = (self.cmd - 0x2A) as usize; self.win[i] = pair(0); self.win[i + 2] = pair(2); } }
        else if four && self.left == 0 {
            let i = self.second as usize; self.win[i] = pair(0); self.win[i + 2] = pair(2); self.second = !self.second;
            if !self.second { self.open(); }
        } else { for b in by { self.byte(b) } }
    }
    fn runs(&mut self, d: &[u8]) {
        let mut i = 0;
        let more = |i: &mut usize| { let r = d.get(*i..*i + 2).map(|b| b[0] as usize | (b[1] as usize) << 7); *i += 2; r };
        while i < d.len() {
            let k = d[i]; i += 1;
            let (c, n, long) = if k & 64 != 0 { (self.last[(k >> 3 & 7) as usize], (k & 7) as usize, k & 7 == 7) } else {
                let Some(b) = d.get(i..i + 2) else { self.bad += 1; return };
                let c = (k as u16 & 3) << 14 | (b[0] as u16) << 7 | b[1] as u16; i += 2;
                self.last[self.newest & 7] = c; self.newest += 1;
                (c, (k >> 2) as usize, k >> 2 == 15)
            };
            let n = n + 1 + if long { match more(&mut i) { Some(n) => n, None => { self.bad += 1; return } } } else { 0 };
            self.next += n * 2;
            for _ in 0..n { self.byte(c as u8); self.byte((c >> 8) as u8); }
        }
    }
}

const ASK: [u8; 6] = [0xF0, 0x7D, b'L', b'V', 1, 0xF7];
const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
/// Somebody plays: a step each 50 ms.
fn play(u: &mut Unit, i: u64) {
    let k = KEYS[(i / 8 % 16) as usize];
    match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} }
}
fn same(a: &[u16], b: &[u16]) -> f64 { a.iter().zip(b).filter(|(x, y)| x == y).count() as f64 / a.len() as f64 }
fn ours(m: &[u8]) -> bool { m.len() > 4 && m[..3] == ASK[..3] && matches!(m[3], b'W' | b'X') }
/// As the numbers were written down where these rules were made.
fn r4(v: f64) -> f64 { (v * 1e4).round() / 1e4 }

/// One of the three that work at the same time: the slowest says how far it is.
struct Part<'a> { w: &'a Work, all: &'a [AtomicU32; 3], me: usize }
impl Part<'_> {
    /// `n` of `of` in a step that goes `from`..`to`, in thousandths of this part.
    fn at(&self, from: u32, to: u32, n: u64, of: u64) -> Result<(), String> {
        self.all[self.me].fetch_max(from + ((to - from) as u64 * n.min(of) / of.max(1)) as u32, Ordering::Relaxed);
        #[cfg(not(target_arch = "wasm32"))]
        let least = self.all.iter().map(|a| a.load(Ordering::Relaxed)).min().unwrap_or(0);
        // (one after the other: the least stays 0 until the last one begins)
        #[cfg(target_arch = "wasm32")]
        let least = self.all.iter().map(|a| a.load(Ordering::Relaxed)).sum::<u32>() / 3;
        self.w.done.fetch_max(400 + least * 6 / 10, Ordering::Relaxed);
        #[cfg(target_arch = "wasm32")]
        web::tell(if web::PIECE.load(Ordering::Relaxed) != 0 { self.all[self.me].load(Ordering::Relaxed) } else { self.w.done.load(Ordering::Relaxed) });
        if self.w.stop.load(Ordering::Relaxed) { Err("stopped".into()) } else { Ok(()) }
    }
}

/// Nobody watches: how it sounds, and its display in the end. On a clock of `mhz`: a few MHz less is what a harmless change of timing does by itself.
struct Alone { starved: u64, loud: f64, fb: Vec<u16> }
fn alone(pkg: &[u8], new_chip: bool, mhz: u64, w: &Part, from: u32, to: u32) -> Result<Alone, String> {
    let mut u = Unit::at(pkg, new_chip, mhz, true)?;
    let (mut e, mut n) = (0f64, 0u64);
    for i in 0..110 {
        w.at(from, to, i, 110)?;
        if i > 40 { play(&mut u, i); }
        let end = u.ms() + 50;
        while u.ms() < end { u.m.run(4000)?; for s in u.m.soc.periph.audio.drain(..) { e += (s as f64) * (s as f64); n += 1; } }
    }
    Ok(Alone { starved: u.m.soc.refill.starved, loud: (e / n.max(1) as f64).sqrt().round(), fb: u.fb().to_vec() })
}

/// The original while a viewer asks: its dropouts then, and the notes it sends, are its own.
fn asked_plain(pkg: &[u8], new_chip: bool, mhz: u64, w: &Part, from: u32, to: u32) -> Result<(u64, Vec<Vec<u8>>), String> {
    let mut u = Unit::at(pkg, new_chip, mhz, true)?;
    u.run(2000)?; u.take();
    let mut own = Vec::new();
    for i in 0..150 {
        w.at(from, to, i, 150)?;
        if i % 2 == 0 { u.send(&ASK); }
        if i > 4 && i < 126 { play(&mut u, i); }
        u.run(50)?;
        own.extend(u.take().into_iter().filter(|m| m.first().is_some_and(|b| *b < 0xF0)));
    }
    Ok((u.m.soc.refill.starved, own))
}

/// The patched one with a viewer: the picture made from what it sends, beside its display.
struct Watched { starved: u64, notes: Vec<Vec<u8>>, usb: bool, transfers: u32, msgs: u32, bad: u32, exact: f64, last: f64, matches: f64, more: f64, after: u64 }
fn watched(pkg: &[u8], new_chip: bool, w: &Part, from: u32, to: u32) -> Result<Watched, String> {
    let mut u = Unit::at(pkg, new_chip, 240, true)?;
    u.run(2000)?; u.take();
    let mut v = View::new(u.fb());
    let mut see = Box::<See>::default();
    see.pictures = Some(HashSet::new());
    u.m.soc.see = Some(see);
    let (mut notes, mut asked) = (Vec::new(), 0);
    let mid = from + (to - from) * 2 / 5;
    for i in 0..150 {
        w.at(from, mid, i, 150)?;
        if i > 4 && i < 126 { play(&mut u, i); }
        for _ in 0..10 {
            if u.ms() - asked >= 300 { asked = u.ms(); u.send(&ASK); }
            u.run(5)?;
            for m in u.take() { v.feed(&m); if !ours(&m) && m.first().is_some_and(|b| *b < 0xF0) { notes.push(m); } }
        }
    }
    let usb = u.m.soc.usb.reg_at(0) & 0x18 == 0x18;
    let starved = u.m.soc.refill.starved;
    let see = u.m.soc.see.take().unwrap_or_default();
    let shown = see.pictures.unwrap_or_default();
    let right = |l: &[u64]| l.iter().filter(|h| shown.contains(h)).count() as f64 / l.len().max(1) as f64;
    let (exact, last) = (right(&v.pictures), right(&v.pictures[v.pictures.len().saturating_sub(200)..]));
    let matches = same(u.fb(), &v.fb);
    let cover = |v: &View| v.cover.iter().filter(|c| **c).count() as f64 / PX as f64;
    let mut more = cover(&v);
    // The viewer closes: Crate asks who it is. How long does it go on sending?
    let leave = |u: &mut Unit, word: bool, ms: u64| -> Result<u64, String> {
        let (t0, mut last, mut i) = (u.ms(), 0, 126);
        if word { u.send(&WHO); }
        while u.ms() < t0 + ms && u.ms() < t0 + last + 3000 {
            play(u, i); i += 1;
            u.run(50)?;
            for m in u.take() { if ours(&m) { last = u.ms() - t0; } }
        }
        Ok(last)
    };
    let after = leave(&mut u, true, 6000)?;
    // One that repaints little: how much comes when every button is tried.
    if more < 0.9 {
        for i in 0..30 { if i % 6 == 0 { u.send(&ASK); } u.run(50)?; u.take(); }
        leave(&mut u, false, 15_000)?;
        v.next = 0;
        for i in 0..720u64 {
            w.at(mid, to, i, 720)?;
            let k = (i / 8 % 41) as u8;
            match i % 8 {
                0 => u.act(Action::Key { id: k, down: true }), 2 => u.act(Action::Key { id: k, down: false }),
                4 | 6 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: if i % 32 < 16 { 1 } else { -1 } }), _ => {}
            }
            for _ in 0..5 {
                if u.ms() - asked >= 300 { asked = u.ms(); u.send(&ASK); }
                u.run(10)?;
                for m in u.take() { v.feed(&m); }
            }
        }
        more = cover(&v);
    }
    w.at(from, to, 1, 1)?;
    Ok(Watched { starved, notes, usb, transfers: see.transfers, msgs: v.msgs, bad: v.bad, exact: r4(exact), last: r4(last), matches: r4(matches), more: r4(more), after })
}

/// Plays both, as every patch on Crate's list was tried (scripts/live-screen). "" or the letters of core's ScreenPatch: m, notes it sends get lost while
/// somebody watches; p, the picture comes in parts. Err: why not.
pub fn check(original: &[u8], patched: &[u8], new_chip: bool, w: &Work) -> Result<String, String> {
    let bad = stops;
    let all = [const { AtomicU32::new(0) }; 3];
    let part = |me| Part { w, all: &all, me };
    #[cfg(not(target_arch = "wasm32"))]
    let (q, plain, p, live) = std::thread::scope(|s| {
        // three at a time: the patched one takes longest, and has a thread to itself
        let first = s.spawn(|| -> Result<_, String> {
            let w = part(0);
            let a = alone(original, new_chip, 240, &w, 0, 270)?;
            let b = alone(original, new_chip, 238, &w, 270, 540)?;
            let r = (a, b, asked_plain(original, new_chip, 240, &w, 540, 1000)?);
            w.at(0, 1000, 1, 1)?;
            Ok(r)
        });
        let third = s.spawn(|| -> Result<_, String> {
            let w = part(2);
            let r = (alone(original, new_chip, 236, &w, 0, 500)?, alone(original, new_chip, 239, &w, 500, 1000)?);
            w.at(0, 1000, 1, 1)?;
            Ok(r)
        });
        let second = { let w = part(1); alone(patched, new_chip, 240, &w, 0, 250).and_then(|p| Ok((p, watched(patched, new_chip, &w, 250, 1000)?))).map_err(bad) };
        let (first, third) = (first.join().map_err(|_| "the emulator failed")?, third.join().map_err(|_| "the emulator failed")?);
        let (p, live) = second?;
        let ((a, b, plain), (c, d)) = (first?, third?);
        Ok::<_, String>(([a, b, c, d], plain, p, live))
    })?;
    // The same, one after the other. The patched one first: what is wrong with it is what gets said above, whatever the others say.
    #[cfg(target_arch = "wasm32")]
    let (q, plain, p, live) = {
        let w = part(1);
        let (p, live) = alone(patched, new_chip, 240, &w, 0, 250).and_then(|p| Ok((p, watched(patched, new_chip, &w, 250, 1000)?))).map_err(bad)?;
        let w = part(0);
        let (a, b) = (alone(original, new_chip, 240, &w, 0, 270)?, alone(original, new_chip, 238, &w, 270, 540)?);
        let plain = asked_plain(original, new_chip, 240, &w, 540, 1000)?;
        w.at(0, 1000, 1, 1)?;
        let w = part(2);
        let (c, d) = (alone(original, new_chip, 236, &w, 0, 500)?, alone(original, new_chip, 239, &w, 500, 1000)?);
        w.at(0, 1000, 1, 1)?;
        ([a, b, c, d], plain, p, live)
    };
    judge(original, new_chip, &q, &plain, &p, &live, &part(0))
}

/// The patched one did not get through what the original gets through.
fn stops(e: String) -> String { if e == "stopped" { e } else { format!("with a live screen it stops ({e})") } }

/// `check`'s answer, from what the original did on four clocks (`q`) and with a viewer's requests (`plain`), and the patched one alone (`p`) and watched.
fn judge(original: &[u8], new_chip: bool, q: &[Alone; 4], plain: &(u64, Vec<Vec<u8>>), p: &Alone, live: &Watched, again: &Part) -> Result<String, String> {
    if std::env::var_os("SCREEN_TALK").is_some() {
        eprintln!("starved {:?} {} live {} {} loud {:?} {} usb {} transfers {} msgs {} bad {} exact {} last {} match {} more {} after {}", q.iter().map(|c| c.starved).collect::<Vec<_>>(), p.starved, plain.0, live.starved,
            q.iter().map(|c| c.loud).collect::<Vec<_>>(), p.loud, live.usb, live.transfers, live.msgs, live.bad, live.exact, live.last, live.matches, live.more, live.after);
    }
    // ---- nothing the firmware does by itself may be different
    if !live.usb { return Err("it would switch its USB port off".into()); }
    if p.starved > q.iter().map(|c| c.starved).max().unwrap_or(0) { return Err("its sound would drop out".into()); }
    if live.starved > plain.0 + 17 { return Err("its sound would drop out while you watch".into()); }
    let steady = q[1..].iter().map(|c| same(&q[0].fb, &c.fb)).fold(1.0, f64::min);
    let with = q.iter().map(|c| same(&c.fb, &p.fb)).fold(0.0, f64::max);
    if r4(with) < (r4(steady) - 0.05).min(0.95) { return Err("its own screen would differ".into()); }
    let (lo, hi) = (q.iter().map(|c| c.loud).fold(f64::MAX, f64::min), q.iter().map(|c| c.loud).fold(0.0, f64::max));
    let slack = |v: f64| (0.15 * v).max(1.5 * (hi - lo)).max(3.0);
    if p.loud < lo - slack(lo) || p.loud > hi + slack(hi) { return Err("its sound would differ".into()); }
    // ---- and the picture must be right
    if live.transfers == 0 { return Err("it painted nothing while it was tested".into()); }
    if live.msgs == 0 { return Err("no picture came".into()); }
    if live.more < 0.5 { return Err("less than half of its screen would be seen".into()); }
    if live.bad > 0 || live.exact < 0.99 && !(live.last >= 0.99 && live.matches >= 0.98) { return Err("the picture would not be right".into()); }
    if live.after >= 1500 { return Err("it goes on sending after you stop watching".into()); }
    // Notes that the original sends the same on another clock, and with a viewer not: those get lost.
    let lost = live.notes != plain.1 && asked_plain(original, new_chip, 238, again, 0, 1000)?.1 == plain.1;
    Ok(format!("{}{}", if lost { "m" } else { "" }, if live.more < 0.8 { "p" } else { "" }))
}
