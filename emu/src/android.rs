//! The JNI side: com.toonvank.crate.Emulator. A handle is a leaked `Arc<Emu>`; Kotlin frees it once,
//! after its audio thread has ended.

use crate::Emu;
use fm1_soc::Action;
use jni::objects::{JByteArray, JClass, JFloatArray, JIntArray, JShortArray};
use jni::sys::{jboolean, jint, jlong, jstring};
use jni::JNIEnv;
use std::panic::{catch_unwind, AssertUnwindSafe};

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

#[no_mangle]
pub extern "system" fn Java_com_toonvank_crate_Emulator_error(env: JNIEnv, _: JClass, h: jlong) -> jstring {
    match unsafe { emu(h) }.error().and_then(|e| env.new_string(e).ok()) { Some(s) => s.into_raw(), None => std::ptr::null_mut() }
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
