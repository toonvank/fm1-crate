//! vary OUT.ppm|- N ORIGINAL PATCHED: livetest's unwatched playing, N times each on clocks of 240 MHz and STEP kHz (1000) less each time, the hands LATE ms (0) later each time. How much does the original differ from itself,
//! and is the patched one within that? A row of displays each (original above), and the numbers.
use fm1_soc::Action; use probe::Unit;
const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
fn play(u: &mut Unit, i: u64) { let k = KEYS[(i / 8 % 16) as usize]; match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} } }
/// `late`: the hands begin so many ms later than in livetest. No hand is on time to the millisecond.
fn silent(pkg: &[u8], khz: u64, late: u64) -> Result<(u64, f64, Vec<u16>), String> { let mut u = Unit::at_khz(pkg, khz)?; let (mut e, mut n) = (0f64, 0u64);
    for i in 0..110 { if i > 40 { play(&mut u, i); } let end = u.ms() + 50 + if i == 40 { late } else { 0 }; while u.ms() < end { u.m.run(4000)?; for s in u.m.soc.periph.audio.drain(..) { e += (s as f64) * (s as f64); n += 1; } } }
    Ok((u.m.soc.refill.starved, (e / n.max(1) as f64).sqrt(), u.fb().to_vec())) }
fn same(a: &[u16], b: &[u16]) -> f64 { a.iter().zip(b).filter(|(x, y)| x == y).count() as f64 / a.len() as f64 }
fn main() {
    let a: Vec<String> = std::env::args().collect(); let n: u64 = a[2].parse().unwrap(); let files: Vec<Vec<u8>> = a[3..5].iter().map(|f| std::fs::read(f).unwrap()).collect();
    let num = |k: &str, d: u64| std::env::var(k).ok().and_then(|v| v.parse().ok()).unwrap_or(d);
    // PLAN: "runs:kHz less each time:ms later each time", several with commas. All of it is one set: what the original does by itself.
    let plan: Vec<(u64, u64, u64)> = match std::env::var("PLAN") { Ok(p) => p.split(',').map(|x| { let v: Vec<u64> = x.split(':').map(|y| y.parse().unwrap()).collect(); (v[0], v[1], v[2]) }).collect(), _ => vec![(n, num("STEP", 1000), num("LATE", 0))] };
    let runs = |plan: &[(u64, u64, u64)]| { let mut how: Vec<(u64, u64)> = vec![]; for (n, step, late) in plan { for i in 0..*n { let h = (240_000 - i * step, i * late); if !how.contains(&h) { how.push(h); } } } how };
    let read = |p: String| -> Vec<(u64, u64, u64)> { p.split(',').map(|x| { let v: Vec<u64> = x.split(':').map(|y| y.parse().unwrap()).collect(); (v[0], v[1], v[2]) }).collect() };
    // PLAN_O: more runs of the original than of the patched one, to know better what it does by itself. Those come after the others.
    let how = runs(&plan); let mut how_o = how.clone(); if let Ok(p) = std::env::var("PLAN_O") { for h in runs(&read(p)) { if !how_o.contains(&h) { how_o.push(h); } } }
    let jobs: Vec<(usize, u64, u64)> = how_o.iter().map(|h| (0, h.0, h.1)).chain(how.iter().map(|h| (1, h.0, h.1))).collect(); let par = num("PAR", 6) as usize;
    let mut out: Vec<Option<(u64, f64, Vec<u16>)>> = vec![None; jobs.len()];
    for (chunk, res) in jobs.chunks(par).zip(out.chunks_mut(par)) { std::thread::scope(|s| { let hs: Vec<_> = chunk.iter().map(|(f, mhz, late)| { let p = &files[*f]; s.spawn(move || silent(p, *mhz, *late).ok()) }).collect(); for (h, r) in hs.into_iter().zip(res.iter_mut()) { *r = h.join().ok().flatten(); } }); }
    let (o, p) = out.split_at(how_o.len()); let ok = |v: &[Option<(u64, f64, Vec<u16>)>]| v.iter().flatten().cloned().collect::<Vec<_>>(); let (o, p) = (ok(o), ok(p));
    let r4 = |v: f64| (v * 1e4).round() / 1e4;
    // each original beside the nearest other original; each patched one beside the nearest original
    let own: Vec<f64> = (0..o.len()).map(|i| (0..o.len()).filter(|j| *j != i).map(|j| same(&o[i].2, &o[j].2)).fold(0., f64::max)).map(r4).collect();
    let with: Vec<f64> = p.iter().map(|x| o.iter().map(|y| same(&x.2, &y.2)).fold(0., f64::max)).map(r4).collect();
    println!("{{\"sha\":\"{}\",\"runs\":{},\"runs_o\":{},\"n\":[{},{}],\"how\":{:?},\"rms\":{:?},\"rms_p\":{:?},\"starved\":{:?},\"starved_p\":{:?},\"own\":{own:?},\"with\":{with:?}}}", a[3].rsplit('/').next().unwrap().chars().take(12).collect::<String>(), how.len(), how_o.len(), o.len(), p.len(),
        how.iter().map(|h| [h.0, h.1]).collect::<Vec<_>>(), o.iter().map(|x| x.1.round() as i64).collect::<Vec<_>>(), p.iter().map(|x| x.1.round() as i64).collect::<Vec<_>>(), o.iter().map(|x| x.0).collect::<Vec<_>>(), p.iter().map(|x| x.0).collect::<Vec<_>>());
    if a[1] != "-" { let w = how_o.len() * 240; let mut img = vec![0u8; w * 480 * 3];
        for (row, v) in [&o, &p].iter().enumerate() { for (col, x) in v.iter().enumerate() { for y in 0..240 { for xx in 0..240 { let c = x.2[y * 240 + xx]; let at = ((row * 240 + y) * w + col * 240 + xx) * 3; img[at] = (c >> 11 << 3) as u8; img[at + 1] = (c >> 5 << 2) as u8; img[at + 2] = (c << 3) as u8; } } } }
        let mut d = format!("P6 {w} 480 255\n").into_bytes(); d.extend(img); std::fs::write(&a[1], d).unwrap(); }
}
