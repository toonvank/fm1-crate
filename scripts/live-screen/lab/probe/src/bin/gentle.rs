//! gentle ORIGINAL.fwsc PATCHED.fwsc: a viewer that steps back for a firmware that paints its whole screen over and over.
//! The part that sends the screen waits for the computer to take each packet, so such a firmware is held up for as long as it is watched (held.rs).
//! This viewer knows only what Crate's knows: the messages and when they came. Once two whole pictures came one after the other without a pause, it
//! takes one whole picture, says stop, leaves the firmware alone for SHARE times as long as that took (2 unless said; 40 ms at least) and asks again.
//! Nothing is lost by that which the next picture does not bring. A firmware that paints only what changes is never left alone: a part painted
//! meanwhile would be wrong on the computer until it is painted again.
//!
//! Both viewers, the one that always asks and this one, watch the patched firmware through the same playing (held.rs's, two ways, 8 s), and the
//! original is played as well: transfers to its own display, loudness, dry spells. Then four times a second of playing and 1.5 s of rest, and after
//! each rest: is the computer's picture the display's (`same`, of the pixels that were ever sent), and did the display stand still by then (`still`).
//! ONLY=1: the gentle viewer alone. FM1_IN_PER_MS as everywhere.
//!
//! NOT IN CRATE, and not good enough as it is (1 January 2027, three firmwares, 12 packets per ms): ZEN-1 made 8802 transfers instead of 3449 (of
//! 9337 unwatched) and h1 8633 instead of 5794 (of 12909), but neither paints its whole screen quickly, so one "whole picture" took most of a
//! second and the rest after it twice that. The computer's picture was then 28% to 100% the display's when looked at, against 99.6% to 100% for the
//! viewer that always asks. The firmware with the sound that changes while watched and that paints only what changes (c38551753a16) is rightly never
//! left alone, so its sound stays as it was. held.rs's PACE (leave it after any screen's worth of bytes or 150 ms) mends the sound of all of them,
//! but drops two thirds of what a firmware paints, also the parts that are never painted again. What is missing is a sender that can say "paint
//! that again", and no patch has room for a picture of its own.
use fm1_soc::Action;
use probe::Unit;

const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
const ASK: [u8; 6] = [0xF0, 0x7D, 0x4C, 0x56, 1, 0xF7];
const STOP: [u8; 6] = [0xF0, 0x7D, 0x4C, 0x56, 2, 0xF7];

fn play(u: &mut Unit, i: u64, poke: bool) {
    if poke {
        if i % 2 == 0 { u.act(Action::Enc { enc: (i / 2 % 7) as u8, clicks: 1 }); }
        match i % 8 { 0 => u.act(Action::Key { id: 21, down: true }), 4 => u.act(Action::Key { id: 21, down: false }), _ => {} }
    } else {
        let k = KEYS[(i / 8 % 16) as usize];
        match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} }
    }
}

/// Crate's AddOn (Mirror.kt), and which pixels came since `fresh()`
struct AddOn { fb: Vec<u16>, from: [usize; 2], to: [usize; 2], last: [u16; 8], newest: usize, command: u8, total: usize, next: usize, cur: usize, left: usize, half: i32, second: bool,
               ever: Vec<bool>, stamp: Vec<u32>, epoch: u32, covered: usize }
impl AddOn {
    fn new() -> Self { AddOn { fb: vec![0; 57600], from: [0, 0], to: [239, 239], last: [0; 8], newest: 0, command: 0, total: 0, next: 0, cur: 0, left: 0, half: -1, second: false,
                               ever: vec![false; 57600], stamp: vec![0; 57600], epoch: 1, covered: 0 } }
    fn fresh(&mut self) { self.epoch += 1; self.covered = 0; }
    fn open(&mut self) { self.cur = 0; self.half = -1; self.left = (self.to[0] + 1).saturating_sub(self.from[0]) * (self.to[1] + 1).saturating_sub(self.from[1]); }
    fn byte(&mut self, b: u8) {
        if self.half < 0 { self.half = b as i32; return }
        let colour = (self.half as u16) << 8 | b as u16; self.half = -1;
        if self.left == 0 { return }
        let w = self.to[0] - self.from[0] + 1; let (x, y) = (self.from[0] + self.cur % w, self.from[1] + self.cur / w);
        if x < 240 && y < 240 { let i = y * 240 + x; self.fb[i] = colour; self.ever[i] = true; if self.stamp[i] != self.epoch { self.stamp[i] = self.epoch; self.covered += 1; } }
        self.cur += 1; self.left -= 1;
    }
    fn apply(&mut self, m: &[u8]) -> bool {
        let m = &m[m.iter().rposition(|b| *b == 0xF0).unwrap_or(0)..];
        if m.len() < 8 || m[..4] != [0xF0, 0x7D, b'L', b'W'] || m[m.len() - 1] != 0xF7 { return false }
        let end = m.len() - 1;
        let n21 = |i: usize| m[i] as usize | (m[i + 1] as usize) << 7 | (m[i + 2] as usize) << 14;
        let head = n21(4); let at = head & 0x7FFFF; let mut i = 7;
        if at == 0 { if end < 10 { return true } self.total = n21(7); self.next = 0; i = 10; }
        if at < self.next { return true }
        if at > self.next { let gone = (at - self.next) / 2; self.cur += gone; self.left = self.left.saturating_sub(gone); self.next = at; }
        if head & 1 << 20 != 0 {
            let bytes: Vec<u8> = (0..(end - i) / 2).map(|k| m[i + 2 * k] | (m[i + 2 * k + 1] & 1) << 7).collect();
            self.next += bytes.len();
            let pair = |k: usize| (bytes[k] as usize) << 8 | bytes[k + 1] as usize;
            if bytes.is_empty() {}
            else if head & 1 << 19 != 0 { self.command = bytes[bytes.len() - 1]; self.second = false; if self.command == 0x2C { self.open() } }
            else if self.command == 0x2A || self.command == 0x2B { if self.total == 4 && bytes.len() == 4 { let k = (self.command - 0x2A) as usize; self.from[k] = pair(0); self.to[k] = pair(2); } }
            else if self.total == 4 && bytes.len() == 4 && self.left == 0 { let k = self.second as usize; self.from[k] = pair(0); self.to[k] = pair(2); self.second = !self.second; if !self.second { self.open() } }
            else { for b in bytes { self.byte(b) } }
            return true
        }
        if at == 0 { self.last = [0; 8]; self.newest = 0; self.second = false; }
        while i < end {
            let op = m[i] as usize; i += 1; let colour: u16; let mut n: usize; let more: bool;
            if op >= 64 { colour = self.last[op >> 3 & 7]; n = op & 7; more = n == 7 }
            else { if i + 2 > end { return true } colour = ((op & 3) << 14 | (m[i] as usize) << 7 | m[i + 1] as usize) as u16; i += 2; self.last[self.newest & 7] = colour; self.newest += 1; n = op >> 2; more = n == 15 }
            if more { if i + 2 > end { return true } n += m[i] as usize | (m[i + 1] as usize) << 7; i += 2 }
            self.next += (n + 1) * 2;
            for _ in 0..=n { self.byte(colour as u8); self.byte((colour >> 8) as u8) }
        }
        true
    }
}

/// The viewer: what it does each millisecond with what came in it.
struct Viewer { gentle: bool, share: u64, lcd: AddOn, asking: bool, asked: u64, resumed: u64, first: Option<u64>, busy: u64, heard: u64, stopped: u64, pause: u64, row: u32,
                gulps: u32, away: u64, msgs: usize }
impl Viewer {
    fn new(gentle: bool, share: u64) -> Self { Viewer { gentle, share, lcd: AddOn::new(), asking: false, asked: 0, resumed: 0, first: None, busy: 0, heard: 0, stopped: 0, pause: 0, row: 0, gulps: 0, away: 0, msgs: 0 } }
    fn tick(&mut self, u: &mut Unit) {
        let now = u.ms();
        let n = u.take().iter().filter(|m| self.lcd.apply(m)).count();
        self.msgs += n;
        if n > 0 { self.heard = now; }
        if !self.asking {
            self.away += 1;
            // (what still comes was on its way, or the firmware has not read the word yet: then its 0.8 s run out)
            if now >= self.stopped + self.pause && now - self.heard >= 3 { u.send(&ASK); self.asking = true; self.asked = now; self.resumed = now; self.first = None; }
            return
        }
        if self.asked == 0 || now - self.asked >= 300 { u.send(&ASK); self.asked = now; }
        if n > 0 {
            if self.first.is_none() { self.first = Some(now); self.busy = 0; self.lcd.fresh(); }
            self.busy += 1;
        }
        // Nothing for a while: it does not paint without pause (any more).
        if now - self.heard.max(self.resumed) >= 100 { self.row = 0; }
        if let Some(first) = self.first {
            let wall = now - first + 1;
            if self.lcd.covered == 57600 {
                self.row = if self.busy * 2 >= wall { self.row + 1 } else { 0 };
                self.first = None;
                if self.gentle && self.row >= 2 {
                    u.send(&STOP); u.send(&STOP);
                    self.asking = false; self.stopped = now; self.pause = (self.share * self.busy).max(40); self.gulps += 1;
                }
            } else if wall >= 100 && self.busy * 2 < wall { self.first = None; self.row = 0; }
        }
    }
}

struct Got { xfers: usize, rms: f64, late: f64, starved: u64, msgs: usize, gulps: u32, away: u64, same: Vec<f64>, still: Vec<bool>, ever: f64 }

fn one(pkg: &[u8], poke: bool, viewer: Option<bool>, share: u64) -> Result<Got, String> {
    let mut u = Unit::at_khz(pkg, 240_000)?;
    u.run(2000)?; u.take(); u.m.soc.lcd_log.clear();
    let mut v = Viewer::new(viewer == Some(true), share);
    let (s0, mut e, mut n, mut e2, mut n2) = (u.m.soc.refill.starved, 0f64, 0u64, 0f64, 0u64);
    let mut ms = |u: &mut Unit, v: &mut Viewer, i: u64, loud: bool| -> Result<(), String> {
        let end = u.ms() + 1;
        while u.ms() < end {
            u.m.run(4000)?;
            for s in u.m.soc.periph.audio.drain(..) { if loud { let q = (s as f64) * (s as f64); e += q; n += 1; if i >= 80 { e2 += q; n2 += 1; } } }
        }
        if viewer.is_some() { v.tick(u) } else { u.take(); }
        Ok(())
    };
    for j in 0..8000u64 {
        if j % 50 == 0 { play(&mut u, j / 50, poke); }
        ms(&mut u, &mut v, j / 50, true)?;
    }
    let (xfers, starved, msgs, gulps, away) = (u.m.soc.lcd_log.len(), u.m.soc.refill.starved - s0, v.msgs, v.gulps, v.away);
    let (mut same, mut still) = (vec![], vec![]);
    for round in 0..4u64 {
        if viewer.is_none() { break }
        for j in 0..2500u64 {
            // (a second of playing that ends with all keys up, then rest)
            if j < 1000 && j % 50 == 0 { play(&mut u, 160 + round * 24 + j / 50, poke); }
            if j == 1000 { for k in KEYS.iter().chain([21u8].iter()) { u.act(Action::Key { id: *k, down: false }); } }
            if j == 2000 { still.push(fm1_soc::picture_hash(u.fb())); }
            ms(&mut u, &mut v, 0, false)?;
        }
        let (all, ok) = v.lcd.ever.iter().zip(v.lcd.fb.iter().zip(u.fb())).fold((0u32, 0u32), |(a, k), (e, (x, y))| if *e { (a + 1, k + (x == y) as u32) } else { (a, k) });
        same.push(if all == 0 { 1.0 } else { ok as f64 / all as f64 });
        let was = still.pop().unwrap(); still.push(if was == fm1_soc::picture_hash(u.fb()) { 1 } else { 0 });
    }
    Ok(Got { xfers, rms: (e / n.max(1) as f64).sqrt(), late: (e2 / n2.max(1) as f64).sqrt(), starved, msgs, gulps, away, same,
             still: still.iter().map(|x| *x == 1).collect(), ever: v.lcd.ever.iter().filter(|x| **x).count() as f64 / 57600.0 })
}

fn go(o: &[u8], p: &[u8]) -> Result<String, String> {
    let share: u64 = std::env::var("SHARE").ok().and_then(|v| v.parse().ok()).unwrap_or(2);
    let only = std::env::var("ONLY").is_ok();
    let mut out = format!(",\"share\":{share}");
    for (name, poke) in [("play", false), ("poke", true)] {
        let g = one(p, poke, Some(true), share).map_err(|e| "patched, gentle: ".to_string() + &e)?;
        let list = |v: &[f64]| v.iter().map(|x| format!("{x:.4}")).collect::<Vec<_>>().join(",");
        let yes = |v: &[bool]| v.iter().map(|x| (*x as u8).to_string()).collect::<Vec<_>>().join(",");
        if only {
            out += &format!(",\"{name}\":{{\"xfers\":[{}],\"rms\":[{:.0}],\"late\":[{:.0}],\"starved\":[{}],\"msgs\":[{}],\"gulps\":{},\"away\":{},\"same\":[[{}]],\"still\":[[{}]],\"ever\":[{:.3}]}}",
                            g.xfers, g.rms, g.late, g.starved, g.msgs, g.gulps, g.away, list(&g.same), yes(&g.still), g.ever);
            continue
        }
        let (a, b) = (one(o, poke, None, share)?, one(p, poke, Some(false), share).map_err(|e| "patched: ".to_string() + &e)?);
        out += &format!(",\"{name}\":{{\"xfers\":[{},{},{}],\"rms\":[{:.0},{:.0},{:.0}],\"late\":[{:.0},{:.0},{:.0}],\"starved\":[{},{},{}],\"msgs\":[{},{}],\"gulps\":{},\"away\":{},\"same\":[[{}],[{}]],\"still\":[[{}],[{}]],\"ever\":[{:.3},{:.3}]}}",
                        a.xfers, b.xfers, g.xfers, a.rms, b.rms, g.rms, a.late, b.late, g.late, a.starved, b.starved, g.starved, b.msgs, g.msgs, g.gulps, g.away,
                        list(&b.same), list(&g.same), yes(&b.still), yes(&g.still), b.ever, g.ever);
    }
    Ok(out)
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let (o, p) = (std::fs::read(&a[1]).unwrap(), std::fs::read(&a[2]).unwrap());
    let id: String = a[1].rsplit('/').next().unwrap().chars().take(12).collect();
    std::panic::set_hook(Box::new(|_| {}));
    let r = std::panic::catch_unwind(|| go(&o, &p));
    println!("{{\"sha\":\"{id}\",\"rate\":{}{}}}", fm1_soc::usb::in_per_ms(), match r {
        Ok(Ok(s)) => s,
        Ok(Err(e)) => format!(",\"error\":{:?}", e.chars().filter(|c| c.is_ascii()).take(100).collect::<String>()),
        Err(_) => ",\"error\":\"panic\"".into() });
}
