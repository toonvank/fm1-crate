//! livetest6 ORIGINAL PATCHED [out.ppm]: the same playing on both. Without a viewer the patched one must sound and look the same;
//! with one, the picture rebuilt from USB alone is compared with the display.
use fm1_soc::Action; use probe::Unit;

struct Screen { last: [u16; 8], li: usize, from: usize, cmd: u8, fb: Vec<u16>, win: [usize; 4], cur: usize, args: usize, left: usize, half: Option<u8>, cover: Vec<bool>, bytes: usize, msgs: u32, bad: u32, total: usize, next: usize, done: Vec<u64>, starts: u32, at: usize, again: u32 }
impl Screen {
    fn new() -> Self { Screen { last: [0; 8], li: 0, from: 0, cmd: 0, fb: vec![0; 57600], win: [0, 0, 239, 239], cur: 0, args: 0, left: 0, half: None, cover: vec![false; 57600], bytes: 0, msgs: 0, bad: 0, total: 0, next: 0, done: vec![], starts: 0, at: 1, again: 0 } }
    fn px(&mut self, c: u16) { if self.left == 0 { return } let w = self.win[2] - self.win[0] + 1; let (x, y) = (self.win[0] + self.cur % w, self.win[1] + self.cur / w); if x < 240 && y < 240 { self.fb[y * 240 + x] = c; self.cover[y * 240 + x] = true; } self.cur += 1; self.left -= 1; }
    fn byte(&mut self, b: u8) { match self.half.take() { None => self.half = Some(b), Some(h) => self.px((h as u16) << 8 | b as u16) } }
    fn feed(&mut self, m: &[u8]) {
        let m = &m[m.iter().rposition(|b| *b == 0xF0).unwrap_or(0)..]; if m.len() < 9 || !ours(m) { return }
        // "X": the same message once more, because the firmware sent something of its own meanwhile. Perhaps the first one arrived all the same.
        let mut n = m.to_vec(); let at = (m[4] as usize | (m[5] as usize) << 7 | (m[6] as usize) << 14) & 0x7FFFF; if m[3] == 0x58 { self.again += 1; if at == self.at { return } n[3] = 0x57; }
        self.at = at; let m = &n[..]; self.part(m); if self.next == self.total { self.done.push(fm1_soc::picture_hash(&self.fb)); }
    }
    fn part(&mut self, m: &[u8]) {
        self.bytes += (m.len() - 1) / 3 * 4 + 4; self.msgs += 1; let mut d = &m[4..m.len() - 1];
        let v = |b: &[u8]| b[0] as usize | (b[1] as usize) << 7 | (b[2] as usize) << 14;
        let t = v(d); d = &d[3..]; let (raw, com, at) = (t >> 20 & 1 == 1, t >> 19 & 1 == 1, t & 0x7FFFF);
        if at == 0 { self.total = v(d); d = &d[3..]; self.next = 0; self.from = self.cur; self.starts += 1; } let total = self.total;
        if at != self.next { self.bad += 1; if at < self.next { return } let gone = (at - self.next) / 2; self.cur += gone; self.left = self.left.saturating_sub(gone); self.next = at; }
        if raw { let by: Vec<u8> = d.chunks_exact(2).map(|p| p[0] | p[1] << 7).collect(); self.next += by.len();
            if com { self.cmd = *by.last().unwrap_or(&0); if self.cmd == 0x2C { self.cur = 0; self.half = None; self.left = (self.win[2] + 1).saturating_sub(self.win[0]) * (self.win[3] + 1).saturating_sub(self.win[1]); } return }
            if self.cmd == 0x2A || self.cmd == 0x2B { if total == 4 { let i = (self.cmd - 0x2A) as usize; self.win[i] = (by[0] as usize) << 8 | by[1] as usize; self.win[i + 2] = (by[2] as usize) << 8 | by[3] as usize; } return }
            if total == 4 && self.left == 0 { let (a, z) = ((by[0] as usize) << 8 | by[1] as usize, (by[2] as usize) << 8 | by[3] as usize);
                if self.args == 0 { self.win[0] = a; self.win[2] = z; self.args = 1; } else { self.win[1] = a; self.win[3] = z; self.args = 0; self.cur = 0; self.half = None;
                    if self.win[2] >= self.win[0] && self.win[3] >= self.win[1] { self.left = (self.win[2] - self.win[0] + 1) * (self.win[3] - self.win[1] + 1); } } }
            else { for x in by { self.byte(x) } } return }
        if at == 0 { self.last = [0; 8]; self.li = 0; } let (mut last, mut li, mut i) = (self.last, self.li, 0);
        while i < d.len() { let k = d[i]; i += 1; let ext = |i: &mut usize| { let r = d[*i] as usize | (d[*i + 1] as usize) << 7; *i += 2; r };
            let (c, n) = if k & 64 != 0 { let c = last[(k >> 3 & 7) as usize]; let n = (k & 7) as usize; (c, if n == 7 { 8 + ext(&mut i) } else { n + 1 }) }
                else { let c = (k as u16 & 3) << 14 | (d[i] as u16) << 7 | d[i + 1] as u16; i += 2; last[li & 7] = c; li += 1; let n = (k >> 2) as usize; (c, if n == 15 { 16 + ext(&mut i) } else { n + 1 }) };
            self.next += n * 2; for _ in 0..n { self.byte(c as u8); self.byte((c >> 8) as u8); } }
        self.last = last; self.li = li;
    }
}
const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
fn play(u: &mut Unit, i: u64) { // one step each 50 ms
    let k = KEYS[(i / 8 % 16) as usize]; match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} } }
struct Quiet { starved: u64, rms: f64, fb: Vec<u16>, n: usize }
/// the playing without a viewer, on a clock of `mhz` (a few MHz less: what a harmless change of timing does by itself)
fn silent(pkg: &[u8], mhz: u64) -> Result<Quiet, String> { let mut u = Unit::at(pkg, mhz)?; let (mut e, mut n) = (0f64, 0);
    for i in 0..110 { if i > 40 { play(&mut u, i); } let end = u.ms() + 50; while u.ms() < end { u.m.run(4000)?; for s in u.m.soc.periph.audio.drain(..) { e += (s as f64) * (s as f64); n += 1; } } }
    Ok(Quiet { starved: u.m.soc.refill.starved, rms: (e / n.max(1) as f64).sqrt(), fb: u.fb().to_vec(), n }) }
fn diff(a: &[u16], b: &[u16]) -> f64 { a.iter().zip(b).filter(|(x, y)| x == y).count() as f64 / a.len() as f64 }
static EVERY: std::sync::LazyLock<u64> = std::sync::LazyLock::new(|| std::env::var("EVERY").ok().and_then(|v| v.parse().ok()).unwrap_or(300));
const ASK: [u8; 6] = [0xF0, 0x7D, 0x4C, 0x56, 1, 0xF7];
fn ours(m: &[u8]) -> bool { m.len() > 4 && m[..3] == [0xF0, 0x7D, 0x4C] && (m[3] == 0x57 || m[3] == 0x58) }
/// When Crate asks: as soon as the firmware has painted since the last time, at most every 100 ms; else after 400 ms.
struct Asks { at: u64, starts: u32, old: bool }
impl Asks { fn go(&mut self, u: &mut Unit, s: &Screen) { let w = u.ms() - self.at; if w >= *EVERY { u.send(&ASK); self.at = u.ms(); self.starts = s.starts; } } }
fn main() {
    let a: Vec<String> = std::env::args().collect(); let (o, p) = (std::fs::read(&a[1]).unwrap(), std::fs::read(&a[2]).unwrap()); let id: String = a[1].rsplit('/').next().unwrap().chars().take(12).collect();
    std::panic::set_hook(Box::new(|_| {})); let r = std::panic::catch_unwind(|| go(&o, &p, a.get(3))); println!("{{\"sha\":\"{id}\"{}}}", match r { Ok(Ok(s)) => s, Ok(Err(e)) => format!(",\"error\":{:?}", e.chars().filter(|c| c.is_ascii()).take(100).collect::<String>()), Err(_) => ",\"error\":\"panic\"".into() });
}
fn go(o: &[u8], p: &[u8], out: Option<&String>) -> Result<String, String> {
    let old = std::env::var("OLD").is_ok();
    // unwatched: the patched one against the original, on clocks that differ a little
    let q: Vec<Quiet> = [240, 238, 236, 239].iter().map(|m| silent(o, *m)).collect::<Result<_, _>>()?; let r = silent(p, 240).map_err(|e| "patched: ".to_string() + &e)?;
    let ctl = q[1..].iter().map(|c| diff(&q[0].fb, &c.fb)).fold(1., f64::min); let scr = q.iter().map(|c| diff(&c.fb, &r.fb)).fold(0., f64::max);
    // the original with the viewer's requests coming in: its dropouts are its own
    let live_o = |mhz: u64| -> Result<(u64, Vec<Vec<u8>>), String> { let mut u = Unit::at(o, mhz)?; u.run(2000)?; u.take(); let mut own = vec![]; for i in 0..150u64 { if i % 2 == 0 { u.send(&ASK); } if i > 4 && i < 126 { play(&mut u, i); } u.run(50)?; own.extend(u.take()); } Ok((u.m.soc.refill.starved, own)) };
    let (base, own) = live_o(240)?;
    let mut u = Unit::at(p, 240)?; u.run(2000)?; u.take(); u.m.soc.lcd_log.clear(); let mut s = Screen::new(); s.fb = u.fb().to_vec(); u.m.soc.lcd_hash = Some(vec![]); let (mut seen, mut mine) = (0u32, vec![]); let mut asks = Asks { at: 0, starts: 0, old };
    let mut rest: Vec<Vec<u8>> = vec![];
    for i in 0..150u64 { if i > 4 && i < 126 { play(&mut u, i); }
        for _ in 0..10 { asks.go(&mut u, &s); u.run(5)?; for m in u.take() { s.feed(&m); if !ours(&m) { mine.push(m); } } } if s.msgs > 0 { seen += 1 } }
    let usb_on = u.m.soc.usb.reg_at(0) & 0x18 == 0x18; let xfers = u.m.soc.lcd_log.len(); let (starved, ub) = (u.m.soc.refill.starved, s.bytes);
    // every finished transfer: is that a picture the display had?
    let shown: std::collections::HashSet<u64> = u.m.soc.lcd_hash.take().unwrap().into_iter().collect(); let right = s.done.iter().filter(|h| shown.contains(h)).count(); let exact = right as f64 / s.done.len().max(1) as f64;
    let last = s.done.iter().rev().take(200).filter(|h| shown.contains(h)).count() as f64 / s.done.len().clamp(1, 200) as f64;
    let same = diff(u.fb(), &s.fb); let cov = s.cover.iter().filter(|x| **x).count() as f64 / 57600.; let back = u.m.soc.usb.midi_pending();
    if let Some(f) = out { let mut d = b"P6 488 240 255\n".to_vec(); for y in 0..240 { for x in 0..488 { let c = if x < 240 { u.fb()[y * 240 + x] } else if x >= 248 { s.fb[y * 240 + x - 248] } else { 0xffff }; d.extend([(c >> 11 << 3) as u8, (c >> 5 << 2) as u8, (c << 3) as u8]); } } std::fs::write(f, d).unwrap(); }
    // the viewer closes with a word (who are you?), then once more without one: how long the firmware goes on sending
    let mut leave = |u: &mut Unit, word: bool, ms: u64| -> Result<u64, String> { let t0 = u.ms(); let mut last = 0; if word { u.send(&probe::frame(0x11, &[])); } let mut i = 126; while u.ms() < t0 + ms && u.ms() < t0 + last + 3000 { play(u, i); i += 1; u.run(50)?; for m in u.take() { if ours(&m) { last = u.ms() - t0; } else { rest.push(m) } } } Ok(last) };
    let bye_ms = leave(&mut u, true, 6000)?; for i in 0..30u64 { if i % 6 == 0 { u.send(&ASK); } u.run(50)?; u.take(); } let gone_ms = leave(&mut u, false, 15000)?; s.next = 0;
    // a firmware that repaints little: how much comes when every button is tried
    let mut more = cov; if cov < 0.9 { for i in 0..720u64 { let k = (i / 8 % 41) as u8; match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 2 => u.act(Action::Key { id: k, down: false }), 4 | 6 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: if i % 32 < 16 { 1 } else { -1 } }), _ => {} } for _ in 0..5 { asks.go(&mut u, &s); u.run(10)?; for m in u.take() { s.feed(&m); } } } more = s.cover.iter().filter(|x| **x).count() as f64 / 57600.; }
    let same_notes = notes(&own) == notes(&mine); let ctl_notes = same_notes || notes(&live_o(238)?.1) == notes(&own);
    Ok(format!(",\"v\":6,\"starved\":[{},{},{}],\"rms\":{:?},\"rms_p\":{:.0},\"screen_ctl\":{ctl:.4},\"screen\":{scr:.4},\"starved_live\":[{base},{starved}],\"own_midi\":[{},{}],\"own_same\":{same_notes},\"own_ctl\":{ctl_notes},\"usb_on\":{usb_on},\"xfers\":{xfers},\"exact\":{exact:.4},\"last\":{last:.4},\"done\":{},\"bye_ms\":{bye_ms},\"gone_ms\":{gone_ms},\"queued\":{back},\"msgs\":{},\"bad\":{},\"again\":{},\"usb_bytes\":{ub},\"covered\":{cov:.4},\"more\":{more:.4},\"match\":{same:.4},\"steps\":{seen}",
        q[0].starved, q[1..].iter().map(|c| c.starved).max().unwrap(), r.starved, q.iter().map(|c| c.rms.round() as i64).collect::<Vec<_>>(), r.rms, own.len(), mine.len(), s.done.len(), s.msgs, s.bad, s.again))
}
/// the notes and controllers in what a firmware sent, in order (clocks and answers depend on the moment)
fn notes(v: &[Vec<u8>]) -> Vec<Vec<u8>> { v.iter().filter(|m| m[0] < 0xF0).cloned().collect() }
