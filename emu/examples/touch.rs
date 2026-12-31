//! `touch PACKAGE.fwsc OUT.ppm [k<id> | e<knob>:<clicks> | t<x>,<y>]... [-v]`: boot it, press and turn what is given, and paint
//! which control each spot of the screen belongs to; `t` asks what a tap there does. HANDS=3 uses three cores. Left the screen, then knobs (across / along), then buttons and keys.
use crate_emu::{boot, touch::W};
use fm1_soc::{machine, Action};
use std::io::Write;

fn run(m: &mut machine::Machine, ms: u64) {
    let to = m.soc.periph.cycles + ms * m.soc.periph.hz / 1000;
    let mut n = 0;
    while m.soc.periph.cycles < to && m.halted().is_none() && n < ms * 300_000 { let _ = m.run(20_000); n += 20_000; m.soc.periph.audio.clear(); }
}

fn colour(i: usize) -> [u8; 3] {
    const C: [[u8; 3]; 12] = [[230, 60, 60], [60, 200, 80], [70, 120, 255], [240, 200, 40], [200, 80, 230], [50, 210, 220], [250, 140, 40], [150, 230, 90], [250, 110, 170], [130, 130, 250], [190, 150, 100], [230, 230, 230]];
    C[i % 12]
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let pkg = std::fs::read(&a[1]).unwrap();
    let mut m = boot(&pkg, false, 120).unwrap();
    m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
    run(&mut m, 7000);
    let mut taps = vec![];
    for s in a[3..].iter() {
        if let Some(k) = s.strip_prefix('k') {
            let id = k.parse().unwrap();
            m.soc.periph.apply(&Action::Key { id, down: true }); run(&mut m, 80);
            m.soc.periph.apply(&Action::Key { id, down: false }); run(&mut m, 700);
        } else if let Some((e, c)) = s.strip_prefix('e').and_then(|k| k.split_once(':')) {
            m.soc.periph.apply(&Action::Enc { enc: e.parse().unwrap(), clicks: c.parse().unwrap() }); run(&mut m, 700);
        } else if let Some((x, y)) = s.strip_prefix('t').and_then(|k| k.split_once(',')) { taps.push((x.parse::<f32>().unwrap(), y.parse::<f32>().unwrap())); }
    }
    let mut state = Vec::new();
    m.save(&mut state);
    let hands = std::env::var("HANDS").map_or(1, |h| h.parse().unwrap());
    let t = crate_emu::Finger::new(&pkg, false, 120, hands).unwrap();
    let mut times = vec![];
    for _ in 0..2 {
        let at = std::time::Instant::now();
        t.look_from(state.clone(), false, || ());
        times.push(at.elapsed().as_millis());
    }
    println!("{} all controls in ms, cold and warm: {times:?}", a[1].rsplit('/').next().unwrap().get(..8).unwrap());
    let fb = &m.soc.lcd.fb;
    let px = |i: usize| { let p = fb[i]; [((p >> 11) << 3) as u8, ((p >> 5 & 63) << 2) as u8, ((p & 31) << 3) as u8] };
    let mut out = vec![0u8; W * 4 * W * 3];
    let mut names = std::collections::BTreeMap::new();
    let map = t.map();
    let spots: Vec<_> = (0..(W / 3) * (W / 3)).map(|i| map.spot((i % (W / 3) * 3 + 1) as f32, (i / (W / 3) * 3 + 1) as f32)).collect();
    for y in 0..W { for x in 0..W {
        let s = &spots[y / 3 * (W / 3) + x / 3];
        let p = px(y * W + x);
        let mut put = |panel: usize, c: Option<[u8; 3]>| {
            let o = (y * W * 4 + panel * W + x) * 3;
            for k in 0..3 { out[o + k] = match c { Some(c) => (p[k] as u16 / 2 + c[k] as u16 / 2) as u8, None => p[k] / 3 }; }
        };
        put(1, s.across.map(|d| colour(d.knob as usize)));
        put(2, s.along.map(|d| colour(d.knob as usize)));
        put(3, s.key.map(|k| colour(k as usize)));
        let o = (y * W * 4 + x) * 3; out[o..o + 3].copy_from_slice(&p);
        for (n, d) in [("across", s.across), ("along", s.along)] { if let Some(d) = d { let e = names.entry(format!("{n} knob {} {:+.2},{:+.2}", d.knob, d.x, d.y)).or_insert((0, 0, 0)); e.0 += 1; e.1 += x; e.2 += y; } }
        if let Some(k) = s.key { let e = names.entry(format!("key {k}{}", if s.sure { " sure" } else { "" })).or_insert((0, 0, 0)); e.0 += 1; e.1 += x; e.2 += y; }
    } }
    drop(map);
    if a.iter().any(|x| x == "-v") { for (n, (c, x, y)) in names { if c > 80 { println!("   {n}: {c} px around {},{}", x / c, y / c); } } }
    for (x, y) in taps { let at = std::time::Instant::now(); println!("   {x},{y}: {:?}\n      tap: {:?} seek {:?} in {} ms", t.map().spot(x, y), t.map().spot(x, y).key, t.seek(x, y), at.elapsed().as_millis()); }
    let mut f = std::fs::File::create(&a[2]).unwrap();
    write!(f, "P6 {} {W} 255\n", W * 4).unwrap();
    f.write_all(&out).unwrap();
}
