//! addr FILE.fwsc..: where a firmware has its USB-MIDI packets, both ways, seen on the bus while it answers "who are you?" and plays
use probe::Unit; use fm1_soc::Action;
fn main() { for f in std::env::args().skip(1) { let id: String = f.rsplit('/').next().unwrap().chars().take(12).collect();
    let mut u = match Unit::at(&std::fs::read(&f).unwrap(), 240) { Ok(u) => u, Err(e) => { println!("{{\"sha\":\"{id}\",\"error\":{:?}}}", e.chars().take(60).collect::<String>()); continue } };
    let (mut up, mut asked, mut err) = (0u64, 0u64, String::new()); while u.ms() < 13000 { if let Err(e) = u.run(10) { err = e.chars().take(60).collect(); break } let _ = u.take();
        if up == 0 && u.m.soc.usb.product().is_some() && u.m.soc.usb.midi_eps().1 != 0 { up = u.ms(); } if up == 0 { continue }
        if u.ms() - asked >= 97 { asked = u.ms(); u.send(&probe::frame(0x11, &[])); u.send(&[0x90, 60, if asked % 2 == 0 { 90 } else { 0 }]); }
        if u.ms() > up + 9000 { break } let _ = Action::Adc { ch: 4, value: 850 }; }
    let s = &u.m.soc.usb; let l = |v: &Vec<(u8, u32)>| v.iter().map(|(e, a)| format!("[{e},{a}]")).collect::<Vec<_>>().join(",");
    println!("{{\"sha\":\"{id}\",\"eps\":[{},{}],\"rx\":[{}],\"tx\":[{}],\"in\":{},\"out\":{},\"tadr\":{},\"error\":{err:?}}}", s.midi_eps().0, s.midi_eps().1, l(&s.rx_at), l(&s.tx_at), s.in_packets, s.out_packets, s.tadr_writes); } }
