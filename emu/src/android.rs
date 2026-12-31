//! The JNI side: com.toonvank.crate.Emulator. A handle is a leaked box; Kotlin frees it once, after
//! the threads that use it have ended.

use crate::{Emu, Finger};
use fm1_soc::Action;
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JShortArray};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::Ordering;

/// # Safety
/// `h` is a live handle from `create`.
unsafe fn emu<'a>(h: jlong) -> &'a Emu { &*(h as *const Emu) }

fn throw(env: &mut JNIEnv, why: &str) { let _ = env.throw_new("java/lang/IllegalStateException", why); }

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_create(mut env: JNIEnv, _: JClass, pkg: JByteArray, new_chip: jboolean, mhz: jint) -> jlong {
    let bytes = match env.convert_byte_array(&pkg) { Ok(b) => b, Err(_) => return 0 };
    match catch_unwind(AssertUnwindSafe(|| Emu::new(&bytes, new_chip != 0, mhz.clamp(48, 480) as u64))) {
        Ok(Ok(e)) => Box::into_raw(Box::new(e)) as jlong,
        Ok(Err(e)) => { throw(&mut env, &e); 0 }
        Err(_) => { throw(&mut env, "The emulator could not start this firmware"); 0 }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_destroy(_: JNIEnv, _: JClass, h: jlong) {
    if h != 0 { drop(unsafe { Box::from_raw(h as *mut Emu) }); }
}

/// Frames of real sound, or -1 when the emulation failed.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_render(env: JNIEnv, _: JClass, h: jlong, out: JShortArray, frames: jint) -> jint {
    let mut buf = [0i16; 2048];
    let n = (frames.clamp(0, 1024) * 2) as usize;
    let have = match catch_unwind(AssertUnwindSafe(|| unsafe { emu(h) }.render(&mut buf[..n]))) { Ok(v) => v as jint, Err(_) => return -1 };
    if env.set_short_array_region(&out, 0, &buf[..n]).is_err() { return -1; }
    if unsafe { emu(h) }.error().is_some() { -1 } else { have }
}

/// The picture into `out` when it is newer than `seen`; returns its revision.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_screen(env: JNIEnv, _: JClass, h: jlong, out: JIntArray, seen: jint) -> jint {
    let e = unsafe { emu(h) };
    let rev = e.revision() as jint;
    if rev == seen { return rev; }
    let mut px = vec![0i32; crate::LCD];
    e.argb(&mut px);
    let _ = env.set_int_array_region(&out, 0, &px);
    rev
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_leds(env: JNIEnv, _: JClass, h: jlong, out: JFloatArray) {
    let _ = env.set_float_array_region(&out, 0, &unsafe { emu(h) }.leds());
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_key(_: JNIEnv, _: JClass, h: jlong, id: jint, down: jboolean) {
    if (0..41).contains(&id) { unsafe { emu(h) }.send(Action::Key { id: id as u8, down: down != 0 }); }
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_turn(_: JNIEnv, _: JClass, h: jlong, enc: jint, clicks: jint) {
    if (0..7).contains(&enc) { unsafe { emu(h) }.send(Action::Enc { enc: enc as u8, clicks: clicks.clamp(-24, 24) }); }
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_volume(_: JNIEnv, _: JClass, h: jlong, v: jint) {
    unsafe { emu(h) }.send(Action::Adc { ch: 4, value: v.clamp(0, 1023) as u16 });
}

/// `n`: how often the phone ran out of sound so far. Returns the clock the firmware runs at now, in MHz.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_drops(_: JNIEnv, _: JClass, h: jlong, n: jint) -> jint {
    let e = unsafe { emu(h) };
    e.drops.store(n.max(0) as u32, Ordering::Relaxed);
    e.mhz.load(Ordering::Relaxed) as jint
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_error(env: JNIEnv, _: JClass, h: jlong) -> jstring {
    match unsafe { emu(h) }.error().and_then(|e| env.new_string(e).ok()) { Some(s) => s.into_raw(), None => std::ptr::null_mut() }
}

/// # Safety
/// `f` is a live handle from `finger`.
unsafe fn hand<'a>(f: jlong) -> &'a Finger { &*(f as *const Finger) }

/// 0 when it could not start: then there is no touch, and nothing else is missing.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_finger(env: JNIEnv, _: JClass, pkg: JByteArray, new_chip: jboolean, mhz: jint) -> jlong {
    let Ok(bytes) = env.convert_byte_array(&pkg) else { return 0 };
    // One core plays, one is for the screen; the rest can look.
    let hands = std::thread::available_parallelism().map_or(1, |n| (n.get() / 2).clamp(1, 3));
    match catch_unwind(AssertUnwindSafe(|| Finger::new(&bytes, new_chip != 0, mhz.clamp(48, 480) as u64, hands))) {
        Ok(Ok(f)) => Box::into_raw(Box::new(f)) as jlong,
        _ => 0,
    }
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_fingerEnd(_: JNIEnv, _: JClass, f: jlong) {
    if f != 0 { drop(unsafe { Box::from_raw(f as *mut Finger) }); }
}

/// Takes a second or two; `fingerStop` ends it.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_look(_: JNIEnv, _: JClass, f: jlong, h: jlong, soon: jboolean) {
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe { hand(f).look(emu(h), soon != 0) }));
}

/// Into `out`: the knob for across and its clicks for each pixel right and down, the same for along, the key, whether it is
/// sure, how much of the picture around the spot is new, and what was tried: 0 not yet the knobs, 1 the knobs, 2 all. -1: no knob, no key.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_spot(env: JNIEnv, _: JClass, f: jlong, h: jlong, x: f32, y: f32, out: JFloatArray) {
    let (s, new, (knobs, all)) = unsafe { hand(f).spot(emu(h), x, y) };
    let d = |d: Option<crate::touch::Drag>| d.map_or([-1.0, 0.0, 0.0], |d| [d.knob as f32, d.x, d.y]);
    let (a, b) = (d(s.across), d(s.along));
    let _ = env.set_float_array_region(&out, 0, &[a[0], a[1], a[2], b[0], b[1], b[2], s.key.map_or(-1.0, |k| k as f32), s.sure as u8 as f32, new, knobs as u8 as f32 + all as u8 as f32]);
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_stale(_: JNIEnv, _: JClass, f: jlong, h: jlong) -> f32 { unsafe { hand(f).stale(emu(h)) } }

/// The knob times 256 and its clicks plus 128, or 0.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_seek(_: JNIEnv, _: JClass, f: jlong, x: f32, y: f32) -> jint {
    catch_unwind(AssertUnwindSafe(|| unsafe { hand(f) }.seek(x, y))).ok().flatten().map_or(0, |(k, n)| k as jint * 256 + n + 128)
}

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_fingerStop(_: JNIEnv, _: JClass, f: jlong) { unsafe { hand(f) }.stop.store(true, std::sync::atomic::Ordering::Relaxed); }

/// # Safety
/// `w` is a live handle from `work`.
unsafe fn work<'a>(w: jlong) -> &'a crate::screen::Work { &*(w as *const crate::screen::Work) }

/// Something to follow and to stop a long piece of work with: `screenRecipe`, `screenCheck`.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_work(_: JNIEnv, _: JClass) -> jlong { Box::into_raw(Box::<crate::screen::Work>::default()) as jlong }

/// After the work that uses it has returned.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_workEnd(_: JNIEnv, _: JClass, w: jlong) {
    if w != 0 { drop(unsafe { Box::from_raw(w as *mut crate::screen::Work) }); }
}

/// How far it is, in thousandths.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_workAt(_: JNIEnv, _: JClass, w: jlong) -> jint { unsafe { work(w) }.done.load(Ordering::Relaxed) as jint }

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_workStop(_: JNIEnv, _: JClass, w: jlong) { unsafe { work(w) }.stop.store(true, Ordering::Relaxed); }

/// On a thread of its own with room to work in: the one that calls has the small stack of a Java thread.
fn roomy(f: impl FnOnce() -> Result<String, String> + Send) -> std::thread::Result<Result<String, String>> {
    std::thread::scope(|s| match std::thread::Builder::new().name("fm1-screen".into()).stack_size(16 << 20).spawn_scoped(s, f) {
        Ok(t) => t.join(),
        Err(_) => Ok(Err("the phone has no memory left for it".into())),
    })
}

/// "+" and the answer, or "-" and why not.
fn told(env: &mut JNIEnv, r: std::thread::Result<Result<String, String>>) -> jstring {
    let s = match r { Ok(Ok(s)) => format!("+{s}"), Ok(Err(e)) => format!("-{e}"), Err(_) => "-the emulator could not run it".into() };
    env.new_string(s).map_or(std::ptr::null_mut(), |s| s.into_raw())
}

/// Where a live screen goes in this firmware, as core's ScreenRecipe reads it. `size`: of what gets sent. Takes a minute.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_screenRecipe(mut env: JNIEnv, _: JClass, pkg: JByteArray, new_chip: jboolean, size: jint, w: jlong) -> jstring {
    let Ok(bytes) = env.convert_byte_array(&pkg) else { return std::ptr::null_mut() };
    let w = unsafe { work(w) };
    let r = roomy(|| crate::screen::recipe(&bytes, new_chip != 0, size.max(0) as usize, w));
    told(&mut env, r)
}

/// Whether the patched one is as good as the original, and shows its screen: the letters of core's ScreenPatch. Takes a minute or two.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_screenCheck(mut env: JNIEnv, _: JClass, original: JByteArray, patched: JByteArray, new_chip: jboolean, w: jlong) -> jstring {
    let (Ok(a), Ok(b)) = (env.convert_byte_array(&original), env.convert_byte_array(&patched)) else { return std::ptr::null_mut() };
    let w = unsafe { work(w) };
    let r = roomy(|| crate::screen::check(&a, &b, new_chip != 0, w));
    told(&mut env, r)
}

extern "C" { fn sched_setaffinity(pid: i32, size: usize, mask: *const u64) -> i32; }

/// Keeps the calling thread on the phone's fast cores. Android may put it on a slow one, which cannot keep up. Returns how many there are, 0 when it stays as it was.
#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_fast(_: JNIEnv, _: JClass) -> jint {
    let read = |what: &str| -> Vec<u32> {
        (0..64).map_while(|i| std::fs::read_to_string(format!("/sys/devices/system/cpu/cpu{i}/{what}")).ok()?.trim().parse().ok()).collect()
    };
    let Some(fast) = crate::fast_cores(&read("cpu_capacity"), &read("cpufreq/cpuinfo_max_freq")) else { return 0 };
    let mask = fast.iter().fold(0u64, |m, i| m | 1 << i);
    if unsafe { sched_setaffinity(0, 8, &mask) } == 0 { fast.len() as jint } else { 0 }
}
