//! loud FILE.fwsc..: how loud the same playing comes out on clocks that differ a little
use fm1_soc::Action; use probe::Unit;
const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
fn main() { for f in std::env::args().skip(1) { let p = std::fs::read(&f).unwrap(); let mut o = vec![]; for mhz in [240, 239, 238, 237, 236, 235, 234, 233] { let mut u = Unit::at(&p, mhz).unwrap(); let (mut e, mut n) = (0f64, 0);
    for i in 0..110u64 { if i > 40 { let k = KEYS[(i / 8 % 16) as usize]; match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} } } let end = u.ms() + 50; while u.ms() < end { u.m.run(4000).unwrap(); for s in u.m.soc.periph.audio.drain(..) { e += (s as f64) * (s as f64); n += 1; } } }
    o.push((e / n.max(1) as f64).sqrt().round() as i64); } println!("{} {o:?}", f.rsplit('/').next().unwrap().chars().take(12).collect::<String>()); } }
