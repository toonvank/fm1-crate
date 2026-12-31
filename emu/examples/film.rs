//! `film PACKAGE.fwsc OUT SECONDS [WARMUP] EVENT...`: run a firmware and write OUT.rgb (240 x 240, 30 pictures a second), OUT.wav and OUT.txt
//! (what was done, when), in step with each other. EVENT is TIME:what, in seconds: k26 (press), k26,0.5 (hold), e3,2 (turn),
//! t16,60 (tap the screen), d30,210,30,170,0.8 (drag on the screen for 0.8 s). A finger does what it does in the app.
use crate_emu::{boot, Finger};
use fm1_soc::{machine::Machine, Action};
use std::io::Write;

const FPS: usize = 30;
const RATE: usize = 44100;

/// One picture's time, at the chip's full speed; `left` keeps the sound that was early.
fn step(m: &mut Machine, left: &mut std::collections::VecDeque<i16>, out: &mut Vec<i16>) {
    let to = m.soc.periph.cycles + m.soc.periph.hz / FPS as u64;
    while m.soc.periph.cycles < to && m.halted().is_none() { let _ = m.run(20_000); left.extend(m.soc.periph.audio.drain(..)); }
    for _ in 0..RATE / FPS * 2 { out.push(left.pop_front().unwrap_or(0)); }
}

fn main() {
    let a: Vec<String> = std::env::args().collect();
    let pkg = std::fs::read(&a[1]).unwrap();
    let (secs, warm): (f32, f32) = (a[3].parse().unwrap(), a[4].parse().unwrap());
    let mut m = boot(&pkg, false, 240).unwrap();
    m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
    let (mut left, mut sound) = (Default::default(), vec![]);
    for _ in 0..(warm * FPS as f32) as usize { step(&mut m, &mut left, &mut sound); }
    // a little in hand, so that a late half buffer is no gap
    let keep = left.len().min(4096);
    left.drain(..left.len() - keep);
    sound.clear();
    let ev: Vec<(f32, char, Vec<f32>)> = a[5..].iter().map(|s| { let (t, w) = s.split_once(':').unwrap(); (t.parse().unwrap(), w.chars().next().unwrap(), w[1..].split(',').map(|v| v.parse().unwrap()).collect()) }).collect();
    let touch = ev.iter().any(|v| v.1 == 't' || v.1 == 'd').then(|| { let f = Finger::new(&pkg, false, 240, 6).unwrap(); let mut s = vec![]; m.save(&mut s); f.look_from(s, false, || ()); f });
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
    let mut pic = std::io::BufWriter::new(std::fs::File::create(format!("{}.rgb", a[2])).unwrap());
    for i in 0..f(secs) {
        for (_, a) in todo.iter().filter(|t| t.0 == i) { m.soc.periph.apply(a); }
        step(&mut m, &mut left, &mut sound);
        let mut o = Vec::with_capacity(57600 * 3);
        for p in &m.soc.lcd.fb[..57600] { let (r, g, b) = ((p >> 11) as u8, (p >> 5 & 63) as u8, (p & 31) as u8); o.extend([r << 3 | r >> 2, g << 2 | g >> 4, b << 3 | b >> 2]); }
        pic.write_all(&o).unwrap();
    }
    let wav: Vec<u8> = sound.iter().flat_map(|s| s.to_le_bytes()).collect();
    let mut w = std::fs::File::create(format!("{}.wav", a[2])).unwrap();
    let l = wav.len() as u32;
    w.write_all(b"RIFF").unwrap(); w.write_all(&(l + 36).to_le_bytes()).unwrap(); w.write_all(b"WAVEfmt ").unwrap();
    for v in [16u32, 0x2_0001, RATE as u32, RATE as u32 * 4, 0x10_0004] { w.write_all(&v.to_le_bytes()).unwrap(); }
    w.write_all(b"data").unwrap(); w.write_all(&l.to_le_bytes()).unwrap(); w.write_all(&wav).unwrap();
    std::fs::write(format!("{}.txt", a[2]), &said).unwrap();
    println!("{said}{} blocks left unfilled, {} samples in hand", m.soc.refill.starved, left.len());
}
