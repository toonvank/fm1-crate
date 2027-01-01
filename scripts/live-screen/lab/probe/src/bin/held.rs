//! held ORIGINAL.fwsc PATCHED.fwsc: how much a viewer holds a firmware up. The part that sends the screen waits for the computer to take each packet,
//! so a firmware that paints without pause gets less done while it is watched, the more the slower the computer asks (FM1_IN_PER_MS: 12 is an idle
//! port, 1 a poor one). Both are asked as a viewer asks and played the same, two ways, eight seconds each: how many transfers to the display each
//! made, how many bytes, how loud it was, how often its sound ran dry.
//! CLOCKS=1: the original on two more clocks (238 and 236 MHz) as well: how much its loudness changes by a harmless change of timing alone.
use fm1_soc::Action;
use probe::Unit;

const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
const ASK: [u8; 6] = [0xF0, 0x7D, 0x4C, 0x56, 1, 0xF7];

/// one step each 50 ms. `poke`: PLAY each 400 ms and a knob each 100 ms, as e2e.py does; else a key each 400 ms and a knob between, as livetest does
fn play(u: &mut Unit, i: u64, poke: bool) {
    if poke {
        if i % 2 == 0 { u.act(Action::Enc { enc: (i / 2 % 7) as u8, clicks: 1 }); }
        match i % 8 { 0 => u.act(Action::Key { id: 21, down: true }), 4 => u.act(Action::Key { id: 21, down: false }), _ => {} }
    } else {
        let k = KEYS[(i / 8 % 16) as usize];
        match i % 8 { 0 => u.act(Action::Key { id: k, down: true }), 3 => u.act(Action::Key { id: k, down: false }), 5 => u.act(Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} }
    }
}

struct Got { xfers: usize, bytes: u64, rms: f64, late: f64, starved: u64, msgs: usize }

fn one(pkg: &[u8], poke: bool, mhz: u64) -> Result<Got, String> {
    let mut u = Unit::at(pkg, mhz)?;
    u.run(2000)?; u.take(); u.m.soc.lcd_log.clear();
    let (s0, mut e, mut n, mut e2, mut n2, mut msgs) = (u.m.soc.refill.starved, 0f64, 0u64, 0f64, 0u64, 0);
    for i in 0..160u64 {
        if i % 2 == 0 { u.send(&ASK); }
        play(&mut u, i, poke);
        let end = u.ms() + 50;
        while u.ms() < end {
            u.m.run(4000)?;
            for s in u.m.soc.periph.audio.drain(..) { let q = (s as f64) * (s as f64); e += q; n += 1; if i >= 80 { e2 += q; n2 += 1; } }
        }
        msgs += u.take().iter().filter(|m| m.len() > 4 && m[..4] == [0xF0, 0x7D, 0x4C, 0x57]).count();
    }
    Ok(Got { xfers: u.m.soc.lcd_log.len(), bytes: u.m.soc.lcd_log.iter().map(|x| x.1 as u64).sum(), rms: (e / n.max(1) as f64).sqrt(), late: (e2 / n2.max(1) as f64).sqrt(),
             starved: u.m.soc.refill.starved - s0, msgs })
}

fn go(o: &[u8], p: &[u8]) -> Result<String, String> {
    let mut out = String::new();
    for (name, poke) in [("play", false), ("poke", true)] {
        let (a, b) = (one(o, poke, 240)?, one(p, poke, 240).map_err(|e| "patched: ".to_string() + &e)?);
        out += &format!(",\"{name}\":{{\"xfers\":[{},{}],\"bytes\":[{},{}],\"rms\":[{:.0},{:.0}],\"late\":[{:.0},{:.0}],\"starved\":[{},{}],\"msgs\":{}}}",
                        a.xfers, b.xfers, a.bytes, b.bytes, a.rms, b.rms, a.late, b.late, a.starved, b.starved, b.msgs);
        if std::env::var("CLOCKS").is_ok() {
            let c: Vec<Got> = [238, 236].iter().map(|m| one(o, poke, *m)).collect::<Result<_, _>>()?;
            out.pop();
            out += &format!(",\"clocks\":{{\"rms\":[{:.0},{:.0}],\"late\":[{:.0},{:.0}],\"xfers\":[{},{}]}}}}", c[0].rms, c[1].rms, c[0].late, c[1].late, c[0].xfers, c[1].xfers);
        }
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
