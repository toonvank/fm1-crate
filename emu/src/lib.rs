//! One emulated FM-1. The audio thread owns the machine and paces it: `render` runs it until its
//! sound hardware has produced the frames asked for. Input and the screen go through their own
//! small locks, so the UI never waits for the emulation and the emulation never waits for the UI.

use fm1_soc::{clock::Clock, machine, Action, FlashPart};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
mod android;
pub mod screen;
pub mod touch;

pub const RATE: u64 = 44_100;
pub const LCD: usize = 240 * 240;
const CHUNK: u32 = 20_000;

struct Core {
    m: machine::Machine,
    audio: VecDeque<i16>,
    seen: u32,
    clock: Clock,
    keys: Keys,
}

/// A key goes up no sooner than a firmware can have seen it down: a quick tap lies between two of its looks.
#[derive(Default)]
struct Keys {
    /// the cycle each went down
    down: std::collections::HashMap<u8, u64>,
    /// still to go up, and when
    up: Vec<(u8, u64)>,
}

impl Keys {
    /// Another CPU clock: `t` takes a cycle of the old one to the new.
    fn retime(&mut self, t: impl Fn(u64) -> u64) {
        self.down.values_mut().chain(self.up.iter_mut().map(|u| &mut u.1)).for_each(|v| *v = t(*v));
    }
    /// What to apply now, of what came in at `now` and what waited.
    fn pass(&mut self, new: impl Iterator<Item = Action>, now: u64, least: u64) -> Vec<Action> {
        let mut out = Vec::new();
        self.up.retain(|&(id, at)| { if at <= now { out.push(Action::Key { id, down: false }); } at > now });
        for a in new {
            match a {
                Action::Key { id, down: true } => { self.down.insert(id, now); self.up.retain(|u| u.0 != id); out.push(a); }
                Action::Key { id, down: false } => match self.down.get(&id).map(|d| d + least) {
                    Some(at) if at > now => self.up.push((id, at)),
                    _ => out.push(a),
                },
                _ => out.push(a),
            }
        }
        out
    }
}

struct Screen {
    fb: Vec<u16>,
    leds: [f32; 41],
}

pub struct Emu {
    core: Mutex<Core>,
    input: Mutex<Vec<Action>>,
    screen: Mutex<Screen>,
    /// goes up with every new picture
    revision: AtomicU32,
    error: Mutex<Option<String>>,
    /// how often the device ran out of sound, and the clock it runs at (MHz)
    pub drops: AtomicU32,
    pub mhz: AtomicU32,
    /// the share of real time the last blocks took, in thousandths
    load: AtomicU32,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

pub fn boot(package: &[u8], new_chip: bool, mhz: u64) -> Result<machine::Machine, String> {
    let o = machine::Options {
        mhz,
        jit: true,
        flash_part: if new_chip { FlashPart::Uc25hq80 } else { FlashPart::P25q80 },
        // a fault in one core should not end a preview when the other can go on
        cpu1_survives: true,
        ..Default::default()
    };
    let m = machine::Machine::from_package(package, None, &o)?;
    if m.soc.board != fm1_soc::Board::Fm1 { return Err("This package is not for the FM-1".into()); }
    Ok(m)
}

/// Finds out what a finger on the screen means (`touch`). The calls that take long are for a thread of their own.
pub struct Finger {
    hands: Vec<Mutex<touch::Touch>>,
    found: touch::Found,
    /// ends a look or a search early
    pub stop: AtomicBool,
}

impl Finger {
    /// `hands`: how many machines try things at the same time.
    pub fn new(package: &[u8], new_chip: bool, mhz: u64, hands: usize) -> Result<Finger, String> {
        let hands = (0..hands.max(1)).map(|_| boot(package, new_chip, mhz).map(|m| Mutex::new(touch::Touch::new(m)))).collect::<Result<Vec<_>, _>>()?;
        Ok(Finger { hands, found: Default::default(), stop: AtomicBool::new(false) })
    }
    /// Try every control from where this one is now. `soon`: a finger waits for the knobs.
    pub fn look(&self, e: &Emu, soon: bool) {
        self.stop.store(false, Ordering::Relaxed);
        // The sound goes first: when it hardly keeps up, wait a moment before each try. Not for ever, or a slow phone has no touch.
        let ease = || for _ in 0..4 {
            if e.load.load(Ordering::Relaxed) < 800 || self.stop.load(Ordering::Relaxed) { break; }
            std::thread::sleep(std::time::Duration::from_millis(15));
        };
        if let Some(state) = e.state() { self.look_from(state, soon, ease) }
    }
    pub fn look_from(&self, state: Vec<u8>, soon: bool, ease: impl Fn() + Sync) {
        let state = Arc::new(state);
        for h in &self.hands { lock(h).from(state.clone()); }
        let Some(base) = lock(&self.hands[0]).base() else { return };
        let base = Arc::new(base);
        self.found.begin(base.clone(), soon);
        let next = AtomicUsize::new(0);
        std::thread::scope(|s| for h in &self.hands {
            s.spawn(|| {
                let mut h = lock(h);
                loop {
                    let i = next.fetch_add(1, Ordering::Relaxed);
                    if i >= touch::CONTROLS || self.stop.load(Ordering::Relaxed) { break; }
                    ease();
                    let e = h.attempt(i, &base);
                    self.found.put(i, e);
                }
            });
        });
    }
    pub fn seek(&self, x: f32, y: f32) -> Option<(u8, i32)> {
        self.stop.store(false, Ordering::Relaxed);
        lock(&self.hands[0]).seek(&self.found, x, y, || self.stop.load(Ordering::Relaxed))
    }
    /// What is under the finger, how much of the picture there is not what was looked at, and whether the knobs and all
    /// controls were tried.
    pub fn spot(&self, e: &Emu, x: f32, y: f32) -> (touch::Spot, f32, (bool, bool)) {
        let map = touch::read(&self.found.map);
        (map.spot(x, y), map.stale_at(&lock(&e.screen).fb, x, y), map.ready())
    }
    pub fn stale(&self, e: &Emu) -> f32 { touch::read(&self.found.map).stale(&lock(&e.screen).fb) }
    pub fn map(&self) -> std::sync::RwLockReadGuard<'_, touch::Map> { touch::read(&self.found.map) }
}

impl Emu {
    pub fn new(package: &[u8], new_chip: bool, mhz: u64) -> Result<Emu, String> {
        let m = boot(package, new_chip, mhz)?;
        Ok(Emu {
            core: Mutex::new(Core { m, audio: VecDeque::with_capacity(8192), seen: u32::MAX, clock: Clock::new(mhz), keys: Keys::default() }),
            input: Mutex::new(Vec::new()),
            screen: Mutex::new(Screen { fb: vec![0; LCD], leds: [0.0; 41] }),
            revision: AtomicU32::new(0),
            error: Mutex::new(None),
            drops: AtomicU32::new(0),
            mhz: AtomicU32::new(mhz as u32),
            load: AtomicU32::new(0),
        })
    }

    /// Everything it is doing, to go on from in another. None when it has stopped.
    fn state(&self) -> Option<Vec<u8>> {
        let mut o = Vec::with_capacity(4 << 20);
        let c = lock(&self.core);
        if c.m.halted().is_some() { return None; }
        c.m.save(&mut o);
        Some(o)
    }

    pub fn send(&self, a: Action) {
        let mut q = lock(&self.input);
        if q.len() < 4096 { q.push(a); }
    }

    /// Fill `out` (interleaved stereo) and return the frames that are the firmware's; the rest is
    /// silence. A firmware that plays nothing yet still gets its share of time, and no more.
    pub fn render(&self, out: &mut [i16]) -> usize {
        let (frames, began) = (out.len() / 2, Instant::now());
        let mut c = lock(&self.core);
        let c = &mut *c;
        let new = std::mem::take(&mut *lock(&self.input));
        for a in c.keys.pass(new.into_iter(), c.m.soc.periph.cycles, c.m.soc.periph.hz / 25) { c.m.soc.periph.apply(&a); }
        // A firmware hands its sound over in half buffers of up to 512 frames: enough to reach the next.
        let budget = (frames as u64 * 3 / 2 + 512) * c.m.soc.periph.hz / RATE;
        let share = frames as u64 * c.m.soc.periph.hz / RATE;
        let (mut spent, from) = (0u64, c.m.soc.periph.cycles);
        while c.audio.len() / 2 < frames && c.m.halted().is_none() {
            // before the first sound: real time only
            let limit = if c.m.soc.periph.audio_halves == 0 { share } else { budget };
            if spent >= limit || c.m.soc.periph.cycles - from >= limit { break; }
            if let Err(e) = c.m.run(CHUNK) { *lock(&self.error) = Some(e); }
            spent += CHUNK as u64;
            c.audio.extend(c.m.soc.periph.audio.drain(..));
        }
        let have = (c.audio.len() / 2).min(frames);
        for s in out[..have * 2].iter_mut() { *s = c.audio.pop_front().unwrap_or(0); }
        out[have * 2..].fill(0);
        let rev = c.m.soc.lcd.revision;
        let leds = c.m.soc.periph.led_shown();
        if let Ok(mut s) = self.screen.try_lock() {
            s.leds = leds;
            if rev != c.seen {
                c.seen = rev;
                s.fb.copy_from_slice(&c.m.soc.lcd.fb[..LCD]);
                self.revision.fetch_add(1, Ordering::Release);
            }
        }
        if c.m.soc.periph.audio_halves > 0 {
            let (took, played) = (began.elapsed().as_secs_f32() * 1000.0, frames as f32 * 1000.0 / RATE as f32);
            let load = self.load.load(Ordering::Relaxed) as f32;
            self.load.store((load + (took / played * 1000.0 - load) * 0.1) as u32, Ordering::Relaxed);
            if let Some(mhz) = c.clock.step(took, played, c.m.soc.refill.starved, self.drops.load(Ordering::Relaxed)) {
                let now = c.m.soc.periph.cycles;
                c.m.set_mhz(mhz);
                c.keys.retime(|t| (t as u128 * c.m.soc.periph.cycles as u128 / now.max(1) as u128) as u64);
                self.mhz.store(mhz as u32, Ordering::Relaxed);
            }
        }
        have
    }

    pub fn revision(&self) -> u32 { self.revision.load(Ordering::Acquire) }
    pub fn error(&self) -> Option<String> { lock(&self.error).clone() }
    /// The picture as ARGB.
    pub fn argb(&self, out: &mut [i32]) {
        for (o, &p) in out.iter_mut().zip(lock(&self.screen).fb.iter()) {
            let (r, g, b) = ((p >> 11) as u32, (p >> 5 & 63) as u32, (p & 31) as u32);
            *o = (0xff00_0000 | (r << 3 | r >> 2) << 16 | (g << 2 | g >> 4) << 8 | (b << 3 | b >> 2)) as i32;
        }
    }
    pub fn leds(&self) -> [f32; 41] { lock(&self.screen).leds }
    pub fn millis(&self) -> u64 { lock(&self.core).m.soc.periph.ms() }
}

/// The cores worth running on, from each core's capacity, or from its top speed when the phone does not tell the capacity.
/// None when they are all alike. A slow core of a phone with two kinds does a third of the work of a fast one, at nearly the same speed.
#[cfg_attr(not(target_os = "android"), allow(dead_code))]
fn fast_cores(capacity: &[u32], speed: &[u32]) -> Option<Vec<usize>> {
    let pick = |v: &[u32], least: u32| -> Vec<usize> { (0..v.len()).filter(|&i| v[i] >= least).collect() };
    let (all, fast) = match capacity.iter().max() {
        Some(&m) if m > 0 => (capacity.len(), pick(capacity, m / 2)),
        _ => (speed.len(), pick(speed, speed.iter().min()? + 1)),
    };
    (!fast.is_empty() && fast.len() < all).then_some(fast)
}

#[cfg(test)]
mod tests {
    use super::{fast_cores, Keys};
    use fm1_soc::Action::Key;

    #[test]
    fn a_quick_tap_is_long_enough_to_be_seen() {
        let mut k = Keys::default();
        let mut at = |new: Vec<_>, now| k.pass(new.into_iter(), now, 100);
        assert_eq!(at(vec![Key { id: 3, down: true }, Key { id: 3, down: false }], 1000), [Key { id: 3, down: true }]);
        assert_eq!(at(vec![], 1099), []);
        assert_eq!(at(vec![], 1100), [Key { id: 3, down: false }]);
        // held long enough: at once; pressed again meanwhile: it stays down
        assert_eq!(at(vec![Key { id: 3, down: true }], 2000).len(), 1);
        assert_eq!(at(vec![Key { id: 3, down: false }], 2200), [Key { id: 3, down: false }]);
        at(vec![Key { id: 3, down: true }, Key { id: 3, down: false }], 3000);
        assert_eq!(at(vec![Key { id: 3, down: true }], 3050), [Key { id: 3, down: true }]);
        assert_eq!(at(vec![], 3200), []);
    }

    #[test]
    fn slow_cores_are_left_out() {
        // Moto G54 (2 × A78, 6 × A55), first with and then without its capacities
        assert_eq!(fast_cores(&[290, 290, 290, 290, 290, 290, 1024, 1024], &[]), Some(vec![6, 7]));
        assert_eq!(fast_cores(&[], &[2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_000_000, 2_200_000, 2_200_000]), Some(vec![6, 7]));
        // one fastest, three fast, four slow
        assert_eq!(fast_cores(&[250, 250, 250, 250, 800, 800, 800, 1024], &[]), Some(vec![4, 5, 6, 7]));
        assert_eq!(fast_cores(&[1024; 4], &[]), None);
        assert_eq!(fast_cores(&[], &[1_800_000; 8]), None);
        assert_eq!(fast_cores(&[], &[]), None);
    }
}
