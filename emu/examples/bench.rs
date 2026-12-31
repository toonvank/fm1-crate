//! `bench PACKAGE.fwsc [MHZ]`: boot it, hold keys, and report how much faster than real time it runs.
use crate_emu::*;
fn main() {
    let a: Vec<String> = std::env::args().collect();
    let mhz = a.get(2).map_or(240, |s| s.parse().unwrap());
    let e = match Emu::new(&std::fs::read(&a[1]).unwrap(), false, mhz) { Ok(e) => e, Err(x) => { println!("{} REFUSED {x}", a[1]); return } };
    let (mut buf, mut real, mut peak, mut slow) = ([0i16; 512], 0usize, 0i32, 0u32);
    e.send(fm1_soc::Action::Adc { ch: 4, value: 900 });
    let secs = 12; let n = secs * 44_100 / 256;
    let mut t = std::time::Instant::now(); let mut warm = 0.0;
    for i in 0..n {
        if i == n / 3 { warm = t.elapsed().as_secs_f64(); t = std::time::Instant::now(); }
        if i % 86 == 0 && i > 500 { e.send(fm1_soc::Action::Key { id: 21 + (i / 86 % 8) as u8, down: true }); }
        if i % 86 == 43 && i > 500 { for k in 14..41 { e.send(fm1_soc::Action::Key { id: k, down: false }); } }
        let q = std::time::Instant::now();
        real += e.render(&mut buf);
        if i > n / 3 && q.elapsed().as_micros() > 11_600 { slow += 1; }
        peak = peak.max(buf.iter().map(|v| (*v as i32).abs()).max().unwrap());
    }
    let el = t.elapsed().as_secs_f64();
    println!("{:<34} {mhz} MHz  first4s {:.1}x  then {:.1}x realtime  sound {:.0}%  peak {peak}  late blocks {slow}  now at {} MHz  screens {}  err {:?}",
        a[1].rsplit('/').next().unwrap(), secs as f64 / 3.0 / warm, secs as f64 * 2.0 / 3.0 / el, real as f64 * 100.0 / (n * 256) as f64, e.mhz.load(std::sync::atomic::Ordering::Relaxed), e.revision(), e.error());
}
