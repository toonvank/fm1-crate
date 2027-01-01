use fm1_core::Bus;
use fm1_soc::{machine::{Machine, Options}, fwsc, Action};
fn main() {
    let f = std::env::args().nth(1).unwrap(); let pkg = std::fs::read(&f).unwrap(); let id: String = f.rsplit('/').next().unwrap().chars().take(12).collect();
    let r = std::panic::catch_unwind(|| go(&pkg)); 
    println!("{{\"sha\":\"{id}\"{}}}", match r { Ok(Ok(s)) => s, Ok(Err(e)) => format!(",\"error\":{:?}", e.chars().filter(|c| c.is_ascii()).take(100).collect::<String>()), Err(_) => ",\"error\":\"panic\"".into() });
}
fn go(pkg: &[u8]) -> Result<String, String> {
    let u = fwsc::unpack(pkg)?; let app = u.entry("app.bin").ok_or("no app")?; let next = u.dir.iter().filter(|h| h.offset > app.offset && h.offset < u.size).map(|h| h.offset).min().unwrap_or(0);
    let used = u.raw.iter().rposition(|&b| b != 0xff).unwrap_or(0) + 1;
    let o = Options { mhz: 24, jit: false, cpu1_survives: true, ..Default::default() };
    let mut m = Machine::from_package(pkg, None, &o)?; if let Ok(p) = std::env::var("FLASH_FROM") { let nor = std::fs::read(p).expect("FLASH_FROM"); let n = nor.len().min(m.soc.flash.mem.len()); m.soc.flash.mem[0x93000..n].copy_from_slice(&nor[0x93000..n]); } m.soc.usb_plug(); m.soc.periph.apply(&Action::Adc { ch: 4, value: 850 });
    fm1_core::SLOW.store(true, std::sync::atomic::Ordering::Relaxed);
    let t = std::time::Instant::now(); let mut err = None;
    let mut step = 0;
    let long: u64 = std::env::var("LONG").ok().and_then(|v| v.parse().ok()).unwrap_or(0); const KEYS: [u8; 16] = [21, 7, 4, 24, 5, 8, 28, 2, 6, 12, 26, 3, 10, 22, 8, 8];
    while m.soc.periph.ms() < 5000 + long && t.elapsed().as_secs() < 40 + long / 100 { while m.soc.periph.ms() > 2500 + step * 50 { let k = (step / 6 % 7) as u8; if long > 0 { let i = step; let k = KEYS[(i / 8 % 16) as usize]; match i % 8 { 0 => m.soc.periph.apply(&Action::Key { id: k, down: true }), 3 => m.soc.periph.apply(&Action::Key { id: k, down: false }), 5 => m.soc.periph.apply(&Action::Enc { enc: (i / 8 % 7) as u8, clicks: 1 }), _ => {} } } else { match step % 6 { 0 => m.soc.periph.apply(&Action::Key { id: 21, down: true }), 2 => m.soc.periph.apply(&Action::Key { id: 21, down: false }), 4 => m.soc.periph.apply(&Action::Enc { enc: k, clicks: 1 }), _ => {} }  } step += 1; }
        if let Err(e) = m.run(20000) { err = Some(e); break } m.soc.periph.audio.clear(); }
    let s: Vec<String> = m.soc.sites.clone().iter().map(|((pc, k, dc), (n, a, b))| {
        // the bytes at the site, and where the flash image has them (code that runs from RAM)
        let code: Vec<u8> = (0..24).map(|i| m.soc.read8(pc.wrapping_sub(8) + i)).collect();
        let at: Vec<usize> = u.xip.windows(24).enumerate().filter(|(_, w)| *w == &code[..]).map(|(i, _)| i).take(3).collect();
        format!("[\"{pc:08x}\",\"{}\",{},{n},{a},{b},\"{}\",{:?},{:?}]", if *k == 1 { "dma" } else { "byte" }, *dc as u8, code.iter().map(|x| format!("{x:02x}")).collect::<String>(), at, m.soc.site_regs.get(&(*pc, *dc)).map(|r| [r.0, r.1]).unwrap_or_default()) }).collect();
    let baud = m.soc.peek_baud(); let lim: Vec<String> = m.soc.limits.iter().map(|x| format!("[\"{:08x}\",{},{}]", x.0, x.1 & 0xff, x.2)).collect(); Ok(format!(",\"limits\":[{}],\"baud\":{baud},\"ms\":{},\"halt\":{:?},\"app\":[{},{}],\"next\":{next},\"area\":[{},{}],\"end\":{},\"raw\":{},\"used\":{used},\"sites\":[{}]", lim.join(","), m.soc.periph.ms(), err.unwrap_or_default().chars().filter(|c| c.is_ascii()).take(80).collect::<String>(), app.offset, app.size, u.area, u.size, u.end, u.raw.len(), s.join(",")))
}
