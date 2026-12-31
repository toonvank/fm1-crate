//! screen FILE.fwsc..: the recipe for a live screen, a line each.  screen --check ORIGINAL PATCHED: whether that one passes.
use crate_emu::screen::{check, recipe, Work};
fn main() {
    let a: Vec<String> = std::env::args().skip(1).collect();
    let size = std::env::var("SENDER").ok().and_then(|v| v.parse().ok()).unwrap_or(1148);
    if a[0] == "--check" {
        let t = std::time::Instant::now();
        println!("{:?} {:.1}s", check(&std::fs::read(&a[1]).unwrap(), &std::fs::read(&a[2]).unwrap(), false, &Work::default()), t.elapsed().as_secs_f32());
        return;
    }
    for f in a {
        let t = std::time::Instant::now();
        let r = std::panic::catch_unwind(|| recipe(&std::fs::read(&f).unwrap(), false, size, &Work::default())).unwrap_or(Err("panic".into()));
        println!("{} {:.1} {}", f.rsplit('/').next().unwrap().chars().take(12).collect::<String>(), t.elapsed().as_secs_f32(), match r { Ok(s) => s, Err(e) => format!("NO {e}") });
    }
}
