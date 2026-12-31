//! Touch for any firmware. A firmware knows knobs, buttons and keys, not fingers, and tells nobody what its
//! picture means. So a second machine goes on from the same moment as the one that plays, turns one knob or
//! presses one key, and looks what became different on the screen. A spot belongs to the control whose
//! changes gather there. Nothing here knows a firmware by name.

use fm1_soc::{machine::Machine, Action};
use std::sync::{Arc, Mutex, RwLock};

pub const W: usize = 240;
const CELL: usize = 6;
const N: usize = W / CELL;
/// Knobs first, then buttons and keys (id + KNOBS).
pub const KNOBS: usize = 7;
pub const CONTROLS: usize = KNOBS + 41;
/// When to look, in ms from the first turn or press: a firmware needs a frame or two to draw.
const HELD: u64 = 45;
const LOOK: u64 = 95;
const LATER: u64 = 190;

type Picture = Vec<u16>;

fn light(p: u16) -> i32 { ((p >> 11) as i32 * 2 + (p >> 5 & 63) as i32 * 2 + (p & 31) as i32) * 4 / 3 }

/// What one control changes on the screen.
pub struct Effect {
    /// changed pixels in each cell
    cells: Vec<u8>,
    total: f32,
    /// the knob was turned back to see it: it was at its end
    back: bool,
    after: Picture,
    /// three clicks on (a key: while it is held)
    then: Picture,
    /// an earlier control of its kind does the very same
    twin: bool,
}

/// A finger's motion for a knob: clicks for each pixel to the right and down.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Drag { pub knob: u8, pub x: f32, pub y: f32 }

/// What a spot on the screen does.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Spot {
    /// for a finger moving across, and for one moving up or down: often the same knob
    pub across: Option<Drag>,
    pub along: Option<Drag>,
    /// button or key id, pressed as long as the finger stays
    pub key: Option<u8>,
    /// the key is so much more at home here than any knob that it need not wait to see if the finger moves
    pub sure: bool,
}

/// What was found out about one picture.
pub struct Map {
    base: Arc<Base>,
    fx: Vec<Option<Effect>>,
    /// how many knobs change each cell
    many: Vec<u16>,
    /// how many knobs were tried, and how many controls in all
    knobs: usize,
    all: usize,
}

/// The best map so far, for a finger to ask, and the one being made. Several machines can fill it.
pub struct Found {
    pub map: RwLock<Map>,
    new: Mutex<(Option<Map>, bool)>,
}

impl Default for Found {
    fn default() -> Found { Found { map: RwLock::new(Map::new(Default::default())), new: Mutex::new((None, false)) } }
}

impl Found {
    /// A new map on these pictures. `soon`: a finger waits, the knobs are enough to go by.
    pub fn begin(&self, base: Arc<Base>, soon: bool) { *lock(&self.new) = (Some(Map::new(base)), soon); }

    pub fn put(&self, i: usize, e: Option<Effect>) {
        let mut new = lock(&self.new);
        let soon = new.1;
        let Some(n) = &mut new.0 else { write(&self.map).put(i, e); return };
        n.put(i, e);
        // On a page that was not there before, the knobs are enough to take over. On the same page the keys found last time
        // are better than none.
        if n.all == CONTROLS || n.knobs == KNOBS && (soon || read(&self.map).stale(&n.base[1]) > 0.12) {
            if let Some(n) = new.0.take() { *write(&self.map) = n; }
        }
    }
}

/// The screen with nothing touched, at the times a control is looked at.
pub type Base = [Picture; 3];

/// A machine that tries things out.
pub struct Touch {
    m: Machine,
    from: Arc<Vec<u8>>,
}

impl Touch {
    /// `m` is a machine booted as the one that plays, not run yet.
    pub fn new(m: Machine) -> Touch { Touch { m, from: Arc::default() } }

    /// Try from this state from now on.
    pub fn from(&mut self, state: Arc<Vec<u8>>) { self.from = state; }

    /// None: that was no state.
    pub fn base(&mut self) -> Option<Base> {
        self.m.load(&self.from)?;
        let (t0, ms) = (self.m.soc.periph.cycles, self.m.soc.periph.hz / 1000);
        Some([HELD, LOOK, LATER].map(|t| { until(&mut self.m, t0 + t * ms); self.picture() }))
    }

    fn picture(&self) -> Picture { self.m.soc.lcd.fb[..W * W].to_vec() }

    /// What a control changes. None: nothing.
    pub fn attempt(&mut self, i: usize, base: &Base) -> Option<Effect> {
        if i >= KNOBS { return Some(self.pressed((i - KNOBS) as u8, base)).filter(|e| e.total >= 8.0); }
        // at its end it may only go back
        [1, -1].into_iter().map(|c| self.turned(i as u8, c, base)).find(|e| e.total >= 2.0)
    }

    fn go(&mut self) -> (u64, u64) {
        self.m.load(&self.from);
        (self.m.soc.periph.cycles, self.m.soc.periph.hz / 1000)
    }

    fn turned(&mut self, enc: u8, clicks: i32, base: &Base) -> Effect {
        let (t0, ms) = self.go();
        self.m.soc.periph.apply(&Action::Enc { enc, clicks });
        until(&mut self.m, t0 + LOOK * ms);
        let after = self.picture();
        self.m.soc.periph.apply(&Action::Enc { enc, clicks: clicks * 2 });
        until(&mut self.m, t0 + LATER * ms);
        let then = self.picture();
        let (mut cells, mut total) = changes(&[(&base[1], &after)]);
        // one click can be less than a pixel
        if total < 30.0 { (cells, total) = changes(&[(&base[1], &after), (&base[2], &then)]); }
        Effect { cells, total, back: clicks < 0, after, then, twin: false }
    }

    fn pressed(&mut self, id: u8, base: &Base) -> Effect {
        let (t0, ms) = self.go();
        self.m.soc.periph.apply(&Action::Key { id, down: true });
        until(&mut self.m, t0 + HELD * ms);
        let held = self.picture();
        self.m.soc.periph.apply(&Action::Key { id, down: false });
        until(&mut self.m, t0 + LOOK * ms);
        let after = self.picture();
        let (cells, total) = changes(&[(&base[0], &held), (&base[1], &after)]);
        Effect { cells, total, back: false, after, then: held, twin: false }
    }

    /// For a tap where no key is at home: does a knob bring a cursor here? The knob and its clicks. Turns each of them
    /// further and further and looks for the one moment the spot stands out. `stop` ends the search early.
    pub fn seek(&mut self, found: &Found, x: f32, y: f32, stop: impl Fn() -> bool) -> Option<(u8, i32)> {
        if self.from.is_empty() { return None; }
        let (base, may) = {
            let map = read(&found.map);
            if !map.drawn(x, y) { return None; }
            let may = [0u8, 6, 1].into_iter().filter(|&e| map.fx[e as usize].as_ref().is_some_and(|e| e.total <= 12_000.0)).collect::<Vec<_>>();
            (map.base.clone(), may)
        };
        let spot: Vec<usize> = (0..W * W).filter(|i| ((i % W) as f32 - x).abs() <= 8.0 && ((i / W) as f32 - y).abs() <= 5.0).collect();
        let mut best: Option<(f32, u8, i32)> = None;
        for enc in may {
            for way in [1, -1] {
                let (_, ms) = self.go();
                let mut seen = vec![0.0f32];
                for n in 1..=FAR {
                    if stop() { return None; }
                    self.m.soc.periph.apply(&Action::Enc { enc, clicks: way });
                    let t = self.m.soc.periph.cycles + 45 * ms;
                    until(&mut self.m, t);
                    let d: i32 = spot.iter().map(|&i| (light(self.m.soc.lcd.fb[i]) - light(base[1][i])).abs()).sum();
                    seen.push(d as f32 / spot.len().max(1) as f32);
                    let k = seen.len();
                    if k > 2 && seen[k - 2] > 14.0 && seen[k - 1] < seen[k - 2] * 0.45 && seen[k - 3] < seen[k - 2] * 0.45 {
                        let score = seen[k - 2] / (1.0 + 0.05 * n as f32);
                        if best.is_none_or(|b| score > b.0) { best = Some((score, enc, way * (n - 1))); }
                        break;
                    }
                }
            }
            if best.is_some() { break; }
        }
        best.map(|b| (b.1, b.2))
    }

}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> { m.lock().unwrap_or_else(|e| e.into_inner()) }
pub fn read(m: &RwLock<Map>) -> std::sync::RwLockReadGuard<'_, Map> { m.read().unwrap_or_else(|e| e.into_inner()) }
fn write(m: &RwLock<Map>) -> std::sync::RwLockWriteGuard<'_, Map> { m.write().unwrap_or_else(|e| e.into_inner()) }

impl Map {
    fn new(base: Arc<Base>) -> Map { Map { base, fx: (0..CONTROLS).map(|_| None).collect(), many: vec![0; N * N], knobs: 0, all: 0 } }

    /// The knobs were tried, all controls were.
    pub fn ready(&self) -> (bool, bool) { (self.knobs >= KNOBS, self.all >= CONTROLS) }

    fn put(&mut self, i: usize, mut e: Option<Effect>) {
        let kind = if i < KNOBS { 0..KNOBS } else { KNOBS..CONTROLS };
        if let Some(e) = &mut e { e.twin = self.fx[kind].iter().flatten().any(|f| !f.twin && alike(f, e)); }
        self.fx[i] = e;
        self.all += 1;
        if i < KNOBS { self.knobs += 1; for (c, m) in self.many.iter_mut().enumerate() { *m = self.fx[..KNOBS].iter().flatten().filter(|e| e.cells[c] > 0).count() as u16; } }
    }

    /// The controls of the spot at x, y.
    pub fn spot(&self, x: f32, y: f32) -> Spot {
        if self.base[1].is_empty() { return Spot::default(); }
        // Knobs are for dragging, a finger is wide and the nearest will do; keys want to be hit.
        let knobs = self.weigh(0..KNOBS, |d2| (-d2 / 160.0).exp() + 0.12 * (-d2 / 1200.0).exp(), x, y);
        let keys = self.weigh(KNOBS..CONTROLS, |d2| (-d2 / 130.0).exp(), x, y);
        // (one with less than this neither wins nor makes it a close call)
        let ways: Vec<_> = knobs.iter().filter(|k| k.1 >= 0.012 / 1.25).map(|&(i, p, _)| (i, p, self.way(i, x, y))).collect();
        let pick = |not: fn(&Way) -> bool| -> Option<(Drag, f32)> {
            let all: Vec<_> = ways.iter().filter(|(_, _, w)| !not(w)).collect();
            let (i, p, w) = all.iter().max_by(|a, b| a.1.total_cmp(&b.1))?;
            let next = all.iter().filter(|a| a.0 != *i).map(|a| a.1).fold(0.0, f32::max);
            (*p >= 0.012 && *p >= next * 1.25).then_some((Drag { knob: *i as u8, x: w.x, y: w.y }, *p))
        };
        let (across, along) = (pick(|w| w.x == 0.0), pick(|w| w.y == 0.0));
        // Too close to call one way only: the knob for the other way will do, if it is not one that only goes that way.
        let (across, along) = (across.or(along.filter(|a| a.0.x != 0.0)), along.or(across.filter(|a| a.0.y != 0.0)));
        let next = |i: usize| keys.iter().filter(|k| k.0 != i).map(|k| k.1).fold(0.0, f32::max);
        let key = keys.iter().max_by(|a, b| a.1.total_cmp(&b.1)).filter(|&&(i, p, near)| {
            let page = self.fx[i].as_ref().is_some_and(|e| e.total > 9000.0);
            // A page button changes everything: it is meant only where something is drawn that no other page touches.
            p >= next(i) * if page { 3.0 } else { 1.4 } && near >= 5.0 && if page { self.drawn(x, y) && p >= 0.003 } else { p >= 0.02 }
        });
        let best = across.map_or(0.0, |a| a.1).max(along.map_or(0.0, |a| a.1));
        // a fader or a dial: the finger may be about to move it
        let value = across.iter().chain(&along).any(|a| (2..6).contains(&a.0.knob));
        Spot {
            across: across.map(|a| a.0), along: along.map(|a| a.0),
            key: key.map(|k| (k.0 - KNOBS) as u8), sure: !value && key.is_some_and(|k| k.1 > best * 1.5),
        }
    }

    /// Each control's share of its changes near the spot, and how many pixels that is. Controls that do the same count once.
    fn weigh(&self, of: std::ops::Range<usize>, reach: impl Fn(f32) -> f32, x: f32, y: f32) -> Vec<(usize, f32, f32)> {
        // What many of them change says little about each: a big number over the picture, a page that comes in its place.
        // Not so for keys: every page button changes the squares of a pattern, and yet each is its own key's.
        let many = (of.start < KNOBS).then_some(&self.many);
        let mut out: Vec<(usize, f32, f32)> = Vec::new();
        let at = |c: usize, v: f32| (c * CELL + CELL / 2) as f32 - v;
        let reach: Vec<f32> = (0..N * N).map(|c| reach(at(c % N, x).powi(2) + at(c / N, y).powi(2))).collect();
        for i in of {
            let Some(e) = self.fx[i].as_ref().filter(|e| !e.twin) else { continue };
            let (mut near, mut share, mut all) = (0.0, 0.0, 0.0);
            for (c, &n) in e.cells.iter().enumerate().filter(|c| *c.1 > 0) {
                let (n, own, r) = (n as f32, n as f32 / many.map_or(1, |m| m[c].max(1)) as f32, reach[c]);
                near += n * r;
                share += own * r;
                all += own;
            }
            if near < 0.05 { continue; }
            // K1 to K4 are for values, the others mostly to get about: where both change something, it is a value.
            let value = if (2..6).contains(&i) { 2.0 } else { 1.0 };
            out.push((i, value * share / (all + 10.0), near));
        }
        out
    }

    /// Something is drawn here, not an empty background.
    fn drawn(&self, x: f32, y: f32) -> bool {
        let v: Vec<i32> = window(x, y, 9.0).map(|i| light(self.base[1][i])).collect();
        let mean = v.iter().sum::<i32>() / v.len().max(1) as i32;
        v.iter().filter(|l| (*l - mean).abs() > 20).count() * 12 > v.len()
    }

    /// Which way this knob moves things near the spot. Something that goes along with it (a cursor, a fader, a dot)
    /// follows the finger; for anything else, right and up are more.
    fn way(&self, i: usize, x: f32, y: f32) -> Way {
        let plain = Way { x: 1.0 / STEP, y: -1.0 / STEP };
        let Some(e) = &self.fx[i] else { return plain };
        let (Some(a), Some(b)) = (moved(&self.base[1], &e.after, x, y), moved(&self.base[2], &e.then, x, y)) else { return plain };
        let sign = if e.back { -1.0 } else { 1.0 };
        let (one, two) = (len(a), len(b));
        // A cursor goes a row each click, clear of where it was. What overlaps itself says less at one click than from one to two.
        let each = if two > one * 2.2 { two / 3.0 } else { (two - one) / 2.0 };
        // (a picture that only becomes another one goes nowhere in particular)
        let same = (a.0 * b.0 + a.1 * b.1) > 0.9 * one * two;
        if one < 3.0 || !same || each < 0.7 || two > one * 4.5 { return plain; }
        let k = sign / each.clamp(LEAST, 40.0);
        let (ux, uy) = (a.0 / one, a.1 / one);
        match (ux.abs() > 0.88, uy.abs() > 0.88) {
            (true, _) => Way { x: k * ux.signum(), y: 0.0 },
            (_, true) => Way { x: 0.0, y: k * uy.signum() },
            _ => plain,
        }
    }

    /// How much of a picture is no longer what the controls were tried on, 0 to 1.
    pub fn stale(&self, now: &[u16]) -> f32 {
        if self.base[1].is_empty() { return 1.0; }
        self.base[1].iter().zip(now).filter(|(a, b)| a != b).count() as f32 / (W * W) as f32
    }

    /// The same around a spot.
    pub fn stale_at(&self, now: &[u16], x: f32, y: f32) -> f32 {
        if self.base[1].is_empty() { return 1.0; }
        let (mut n, mut all) = (0, 0);
        for i in window(x, y, 20.0) { all += 1; n += (self.base[1][i] != now[i]) as u32; }
        n as f32 / all.max(1) as f32
    }
}

/// Clicks for each pixel; see `Touch::way`.
struct Way { x: f32, y: f32 }
/// Screen pixels a finger moves for one click, and the fewest.
const STEP: f32 = 6.0;
const LEAST: f32 = 2.5;
/// The most clicks to look for a tapped row.
const FAR: i32 = 16;

fn len(v: (f32, f32)) -> f32 { (v.0 * v.0 + v.1 * v.1).sqrt() }

fn until(m: &mut Machine, cycle: u64) {
    // a firmware that stands still does not keep us here
    let most = (cycle.saturating_sub(m.soc.periph.cycles)) * 2;
    let mut spent = 0;
    while m.soc.periph.cycles < cycle && spent < most {
        if m.run(20_000).is_err() { break; }
        spent += 20_000;
        m.soc.periph.audio.clear();
    }
}

fn changes(pairs: &[(&Picture, &Picture)]) -> (Vec<u8>, f32) {
    let mut cells = vec![0u8; N * N];
    let mut total = 0.0;
    for i in 0..W * W {
        if pairs.iter().any(|(a, b)| a[i] != b[i]) {
            cells[i / W / CELL * N + i % W / CELL] += 1;
            total += 1.0;
        }
    }
    (cells, total)
}

fn alike(a: &Effect, b: &Effect) -> bool {
    (a.total - b.total).abs() < 0.05 * a.total.max(b.total)
        && a.after.iter().zip(&b.after).filter(|(p, q)| p != q).count() as f32 <= 0.05 * a.total.max(b.total)
}

fn window(x: f32, y: f32, r: f32) -> impl Iterator<Item = usize> {
    let span = move |v: f32| ((v - r).max(0.0) as usize)..((v + r + 1.0).clamp(0.0, W as f32) as usize);
    span(y).flat_map(move |j| span(x).map(move |i| j * W + i))
}

/// How far, and where to, light went between two pictures near a spot. None when it did not go but came or went.
fn moved(a: &Picture, b: &Picture, x: f32, y: f32) -> Option<(f32, f32)> {
    let (mut sum, mut all, mut mx, mut my) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
    for i in window(x, y, 64.0) {
        let d = (light(b[i]) - light(a[i])) as f32;
        if d == 0.0 { continue; }
        sum += d;
        all += d.abs();
        mx += d * (i % W) as f32;
        my += d * (i / W) as f32;
    }
    if all < 200.0 || sum.abs() > 0.3 * all { return None; }
    // (from the middle of the window, so what little came or went does not count as far)
    let (mx, my) = (mx - sum * x, my - sum * y);
    Some((mx / (all / 2.0), my / (all / 2.0)))
}

#[cfg(test)]
mod tests {
    use super::*;

    /// A screen with four dials below, a row of eight squares and a page button's worth of everything.
    fn screen(paint: &[(usize, usize, usize, usize, u16)]) -> Picture {
        let mut p = vec![0u16; W * W];
        for &(x, y, w, h, c) in paint { for j in y..y + h { p[j * W + x..j * W + x + w].fill(c); } }
        p
    }
    fn effect(base: &Picture, after: Picture, then: Picture) -> Option<Effect> {
        let (cells, total) = changes(&[(base, &after)]);
        Some(Effect { cells, total, back: false, after, then, twin: false })
    }

    #[test]
    fn a_spot_belongs_to_what_changes_there() {
        let cursor = |y| (20, y, 40, 10, 0xffff);
        let b = screen(&[cursor(40)]);
        let mut m = Map::new(Arc::new([b.clone(), b.clone(), b.clone()]));
        // SELECT moves a cursor down a row; K1 and K2 each have a dial, and both show a big number; a page changes everything
        m.put(0, effect(&b, screen(&[cursor(52)]), screen(&[cursor(76)])));
        for (i, x) in [(2, 10), (3, 70)] {
            let after = screen(&[cursor(40), (x, 200, 30, 30, 0x07e0), (80, 80, 80, 60, 0xffff - i as u16)]);
            m.put(i, effect(&b, after.clone(), after));
        }
        let step = |x| screen(&[cursor(40), (x, 150, 20, 20, 0xf800)]);
        m.put(KNOBS + 14, effect(&b, step(10), step(10)));
        m.put(KNOBS + 16, effect(&b, step(40), step(40)));
        for (k, c) in [(4, 0x1111), (5, 0x2222), (10, 0x3333)] { let p = screen(&[(0, 0, W, W, c)]); m.put(KNOBS + k, effect(&b, p.clone(), p)); }

        let knob = |s: Spot| (s.across.map(|a| a.knob), s.along.map(|a| a.knob));
        assert_eq!(knob(m.spot(25.0, 215.0)), (Some(2), Some(2)));
        assert_eq!(knob(m.spot(85.0, 215.0)), (Some(3), Some(3)));
        assert_eq!(knob(m.spot(120.0, 110.0)), (None, None), "a number both of them show");
        let s = m.spot(50.0, 160.0);
        assert_eq!((s.key, s.sure), (Some(16), true));
        assert_eq!(m.spot(20.0, 160.0).key, Some(14));
        assert_eq!(m.spot(200.0, 20.0), Spot::default(), "nothing but pages");
        // the cursor follows the finger down, a row for a row
        let d = m.spot(40.0, 50.0).along.unwrap();
        assert_eq!(d.knob, 0);
        assert!((1.0 / d.y - 12.0).abs() < 1.0 && d.x == 0.0, "{d:?}");
    }

    #[test]
    fn what_is_known_stays_until_more_is() {
        let f = Found::default();
        let (a, b) = (screen(&[]), screen(&[(0, 0, 200, 200, 0xffff)]));
        let base = |p: &Picture| Arc::new([p.clone(), p.clone(), p.clone()]);
        let known = |f: &Found| read(&f.map).ready();
        f.begin(base(&a), false);
        for i in 0..CONTROLS { assert_eq!(known(&f), (i >= KNOBS, false), "{i}"); f.put(i, None); }
        assert_eq!(known(&f), (true, true));
        // the same page again: the keys of before serve until these are found
        f.begin(base(&a), false);
        for i in 0..CONTROLS { f.put(i, None); assert_eq!(known(&f), (true, true), "{i}"); }
        // another page, or a finger that waits: the knobs first
        for (p, soon) in [(&b, false), (&b, true)] {
            f.begin(base(p), soon);
            for i in 0..KNOBS { f.put(i, None); }
            assert_eq!(known(&f), (true, false));
            for i in KNOBS..CONTROLS { f.put(i, None); }
        }
    }
}
