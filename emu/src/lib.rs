//! One emulated FM-1. The audio thread owns the machine and paces it: `render` runs it until its
//! sound hardware has produced the frames asked for. Input and the screen go through their own
//! small locks, so the UI never waits for the emulation and the emulation never waits for the UI.

use fm1_soc::{machine, Action, FlashPart};
use std::collections::VecDeque;
use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::Mutex;

#[cfg_attr(not(target_os = "android"), allow(dead_code))]
mod android;

pub const RATE: u64 = 44_100;
pub const LCD: usize = 240 * 240;
const CHUNK: u32 = 20_000;

struct Core {
    m: machine::Machine,
    audio: VecDeque<i16>,
    seen: u32,
    mhz: u64,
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
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

impl Emu {
    pub fn new(package: &[u8], new_chip: bool, mhz: u64) -> Result<Emu, String> {
        let o = machine::Options {
            mhz,
            jit: true,
            flash_part: if new_chip { FlashPart::Uc25hq80 } else { FlashPart::P25q80 },
            // a fault in one core should not end a preview when the other can go on
            cpu1_survives: true,
            ..Default::default()
        };
        let m = machine::Machine::from_package(package, None, &o)?;
        if m.soc.board != fm1_soc::Board::Fm1 {
            return Err("This package is not for the FM-1".into());
        }
        Ok(Emu {
            core: Mutex::new(Core { m, audio: VecDeque::with_capacity(8192), seen: u32::MAX, mhz }),
            input: Mutex::new(Vec::new()),
            screen: Mutex::new(Screen { fb: vec![0; LCD], leds: [0.0; 41] }),
            revision: AtomicU32::new(0),
            error: Mutex::new(None),
        })
    }

    pub fn send(&self, a: Action) {
        let mut q = lock(&self.input);
        if q.len() < 4096 { q.push(a); }
    }

    /// Fill `out` (interleaved stereo) and return the frames that are the firmware's; the rest is
    /// silence. A firmware that plays nothing yet still gets its share of time, and no more.
    pub fn render(&self, out: &mut [i16]) -> usize {
        let frames = out.len() / 2;
        let mut c = lock(&self.core);
        let c = &mut *c;
        for a in lock(&self.input).drain(..) { c.m.soc.periph.apply(&a); }
        // A firmware hands its sound over in half buffers of up to 512 frames: enough to reach the next.
        let budget = (frames as u64 * 3 / 2 + 512) * c.mhz * 1_000_000 / RATE;
        let share = frames as u64 * c.mhz * 1_000_000 / RATE;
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
    use super::fast_cores;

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
