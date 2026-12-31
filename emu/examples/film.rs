//! `film PACKAGE.fwsc OUT SECONDS [WARMUP] EVENT...`: run a firmware and write OUT.rgb (240 x 240, 30 pictures a second), OUT.wav and OUT.txt
//! (what was done, when), in step with each other. EVENT is TIME:what, in seconds: k26 (press), k26,0.5 (hold), e3,2 (turn),
//! t16,60 (tap the screen), d30,210,30,170,0.8 (drag on the screen for 0.8 s). A finger does what it does in the app.
use crate_emu::{Emu, Finger};
use fm1_soc::Action;
use std::io::Write;

const FPS: usize = 30;

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let pkg = std::fs::read(&a[1]).unwrap();
    let (secs, warm): (f32, f32) = (a[3].parse().unwrap(), a[4].parse().unwrap());
    let e = Emu::new(&pkg, false, 120).unwrap();
    e.send(Action::Adc { ch: 4, value: 850 });
    let rate = 44100;
    let n = rate / FPS;
    let mut buf = vec![0i16; n * 2];
    for _ in 0..(warm * FPS as f32) as usize { e.render(&mut buf); }
    let ev: Vec<(f32, char, Vec<f32>)> = a[5..].iter().map(|s| { let (t, w) = s.split_once(':').unwrap(); (t.parse().unwrap(), w.chars().next().unwrap(), w[1..].split(',').map(|v| v.parse().unwrap()).collect()) }).collect();
    let touch = ev.iter().any(|v| v.1 == 't' || v.1 == 'd').then(|| { let f = Finger::new(&pkg, false, 120, 6).unwrap(); f.look(&e, false); f });
    let mut todo: Vec<(usize, Action)> = vec![];
    let mut said = String::new();
    let f = |t: f32| (t * FPS as f32).round() as usize;
    for (t, what, v) in &ev { match what {
        'k' => { let id = v[0] as u8; let hold = v.get(1).copied().unwrap_or(0.12); todo.push((f(*t), Action::Key { id, down: true })); todo.push((f(t + hold), Action::Key { id, down: false })); }
        'e' => todo.push((f(*t), Action::Enc { enc: v[0] as u8, clicks: v[1] as i32 })),
        't' => {
            let s = touch.as_ref().unwrap().map().spot(v[0], v[1]);
            said += &format!("{t} tap {},{} key {:?}\n", v[0], v[1], s.key);
            if let Some(id) = s.key { let id = id as u8; todo.push((f(*t), Action::Key { id, down: true })); todo.push((f(t + 0.12), Action::Key { id, down: false })); }
        }
        'd' => {
            let s = touch.as_ref().unwrap().map().spot(v[0], v[1]);
            let (dx, dy) = (v[2] - v[0], v[3] - v[1]);
            let d = if dx.abs() > dy.abs() { s.across } else { s.along };
            said += &format!("{t} drag {},{} knob {:?}\n", v[0], v[1], d.map(|d| (d.knob, d.x * dx + d.y * dy)));
            if let Some(d) = d {
                let (all, steps, mut sent) = (d.x * dx + d.y * dy, f(v[4]).max(1), 0);
                for i in 1..=steps { let to = (all * i as f32 / steps as f32) as i32; if to != sent { todo.push((f(*t) + i, Action::Enc { enc: d.knob, clicks: to - sent })); sent = to; } }
            }
        }
        _ => panic!("{what}"),
    } }
    let (mut pic, mut wav) = (std::io::BufWriter::new(std::fs::File::create(format!("{}.rgb", a[2])).unwrap()), vec![]);
    let mut px = vec![0i32; 57600];
    for i in 0..f(secs) {
        for (_, a) in todo.iter().filter(|t| t.0 == i) { e.send(a.clone()); }
        e.render(&mut buf);
        wav.extend(buf.iter().flat_map(|s| s.to_le_bytes()));
        e.argb(&mut px);
        let mut o = Vec::with_capacity(57600 * 3);
        for p in &px { o.extend([(p >> 16) as u8, (p >> 8) as u8, *p as u8]); }
        pic.write_all(&o).unwrap();
    }
    let mut w = std::fs::File::create(format!("{}.wav", a[2])).unwrap();
    let l = wav.len() as u32;
    w.write_all(b"RIFF").unwrap(); w.write_all(&(l + 36).to_le_bytes()).unwrap(); w.write_all(b"WAVEfmt ").unwrap();
    for v in [16u32, 0x2_0001, rate as u32, rate as u32 * 4, 0x10_0004] { w.write_all(&v.to_le_bytes()).unwrap(); }
    w.write_all(b"data").unwrap(); w.write_all(&l.to_le_bytes()).unwrap(); w.write_all(&wav).unwrap();
    std::fs::write(format!("{}.txt", a[2]), &said).unwrap();
    print!("{said}{} MHz, {:?}\n", e.mhz.load(std::sync::atomic::Ordering::Relaxed), e.error());
}
