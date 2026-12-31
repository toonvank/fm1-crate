//! `stutter PACKAGE.fwsc MHZ [SLOWER]`: boot it, press PLAY, play keys, turn pages and knobs for 20 s, and tell what would
//! be heard: the sound's blocks the firmware left unfilled (its clock was too low), and how long the sound would have stopped
//! on a device SLOWER times slower than this computer (1). MHZ is where it starts; `auto` after it lets `Clock` change it.
use crate_emu::*;
use fm1_soc::{clock::Clock, machine::Machine, Action::*};

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let mhz: u64 = a[2].parse().unwrap();
    let slower: f32 = a.get(3).map_or(1.0, |s| s.parse().unwrap());
    let auto = a.get(4).is_some_and(|s| s == "auto");
    let mut m = boot(&std::fs::read(&a[1]).unwrap(), false, mhz).unwrap();
    m.soc.periph.apply(&Adc { ch: 4, value: 850 });
    let mut clock = Clock::new(mhz);
    let key = |m: &mut Machine, i: usize| {
        // 5.8 ms a block: PLAY, chords, page buttons, knobs
        let mut k = |id: usize, down| m.soc.periph.apply(&Key { id: id as u8, down });
        if i == 1400 { k(12, true) }
        if i == 1410 { k(12, false) }
        if i > 1500 && i % 60 == 0 { for n in [21, 25, 28] { k(n + i / 60 % 3, true) } }
        if i > 1500 && i % 60 == 40 { for n in 14..41 { k(n, false) } }
        if i > 1700 && i % 170 == 10 { k([4, 5, 2, 10, 11, 8][i / 170 % 6], true) }
        if i > 1700 && i % 170 == 20 { for n in 2..12 { k(n, false) } }
        if i > 1600 && i % 20 == 0 { m.soc.periph.apply(&Enc { enc: 2 + (i / 20 % 4) as u8, clicks: 1 }) }
    };
    // the sound waiting in the device, 46 ms at first, and what it lacked
    let (mut most, mut waiting, mut lacked, mut drops) = (46.0f32, 46.0f32, 0.0f32, 0);
    let (mut took, mut starved, mut halves, mut went) = (0.0, 0, 0, vec![]);
    let (from, block) = (1200, 256.0 / RATE as f32 * 1000.0);
    let n = from + 20 * RATE as usize / 256;
    for i in 0..n {
        if i == from { starved = m.soc.refill.starved; halves = m.soc.periph.audio_halves; }
        key(&mut m, i);
        let t = std::time::Instant::now();
        let to = m.soc.periph.cycles + 256 * m.soc.periph.hz / RATE;
        while m.soc.periph.cycles < to { if m.run(20_000).is_err() { break; } }
        m.soc.periph.audio.clear();
        let ms = t.elapsed().as_secs_f32() * 1e3 * slower;
        waiting = (waiting - ms).min(most);
        if waiting < 0.0 { if i >= from { lacked -= waiting; } waiting = 0.0; drops += 1; most = (most + 46.0).min(186.0); }
        waiting = (waiting + block).min(most);
        if i >= from { took += ms; }
        if auto { if let Some(z) = clock.step(ms, block, m.soc.refill.starved, drops) { m.set_mhz(z); went.push(format!("{:.1}s {z}", (i as f32 - from as f32) * block / 1000.0)); } }
    }
    println!("{} {mhz:>3} x{slower}{} unfilled {:>4} of {} load {:>3.0}% silence {:>5.0} ms in {drops} {} {}", a[1].rsplit('/').next().unwrap().get(..8).unwrap(), if auto { " auto " } else { " fixed" },
        m.soc.refill.starved - starved, m.soc.periph.audio_halves - halves, took / 200.0, lacked, went.join(", "), m.halted().unwrap_or(""));
}
