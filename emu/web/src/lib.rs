//! What Crate's phone app does through JNI (../src/android.rs: screenRecipe, screenCheck), for a web worker: web/src/jsMain/resources/emu/lab.js.
//! One call at a time, and a worker for each: after a trap nothing here can be trusted.
#![cfg(target_arch = "wasm32")]

#[path = "../../src/screen.rs"]
#[allow(dead_code)]
mod screen;

use screen::Work;

static mut OUT: Vec<u8> = Vec::new();

/// Room for a package: fill it, then pass it to `lab_recipe` or `lab_check`, which take it over.
#[no_mangle]
pub extern "C" fn lab_alloc(len: u32) -> *mut u8 {
    let mut v = vec![0u8; len as usize].into_boxed_slice();
    let p = v.as_mut_ptr();
    std::mem::forget(v);
    p
}

unsafe fn take(p: *mut u8, len: u32) -> Box<[u8]> { Box::from_raw(std::ptr::slice_from_raw_parts_mut(p, len as usize)) }

#[allow(static_mut_refs)]
fn give(r: Result<String, String>) -> u32 {
    let (ok, text) = match r { Ok(s) => (1, s), Err(e) => (0, e) };
    unsafe { OUT = text.into_bytes(); }
    ok
}

/// The answer of the last call: the recipe or the letters when that returned 1, else why not.
#[no_mangle]
#[allow(static_mut_refs)]
pub extern "C" fn lab_out() -> *const u8 { unsafe { OUT.as_ptr() } }
#[no_mangle]
#[allow(static_mut_refs)]
pub extern "C" fn lab_out_len() -> u32 { unsafe { OUT.len() as u32 } }

/// Where a live screen goes in this firmware. `size`: of what gets sent.
#[no_mangle]
pub unsafe extern "C" fn lab_recipe(pkg: *mut u8, len: u32, new_chip: u32, size: u32) -> u32 {
    let pkg = take(pkg, len);
    give(screen::recipe(&pkg, new_chip != 0, size as usize, &Work::default()))
}

/// One of the three pieces of `lab_check` (0 to 2), for three workers at the same time. Its answer is for `lab_judge`.
#[no_mangle]
#[allow(static_mut_refs)]
pub unsafe extern "C" fn lab_piece(original: *mut u8, len: u32, patched: *mut u8, patched_len: u32, new_chip: u32, which: u32) -> u32 {
    let (a, b) = (take(original, len), take(patched, patched_len));
    match screen::web::piece(&a, &b, new_chip != 0, which as usize) {
        Ok(found) => { OUT = found; 1 }
        Err(e) => give(Err(e)),
    }
}

/// What `lab_check` says, from the three pieces.
#[no_mangle]
pub unsafe extern "C" fn lab_judge(original: *mut u8, len: u32, new_chip: u32, first: *mut u8, first_len: u32, second: *mut u8, second_len: u32, third: *mut u8, third_len: u32) -> u32 {
    let (o, a, b, c) = (take(original, len), take(first, first_len), take(second, second_len), take(third, third_len));
    give(screen::web::judged(&o, new_chip != 0, &a, &b, &c))
}

/// Whether the patched one is as good as the original, and shows its screen.
#[no_mangle]
pub unsafe extern "C" fn lab_check(original: *mut u8, len: u32, patched: *mut u8, patched_len: u32, new_chip: u32) -> u32 {
    let (a, b) = (take(original, len), take(patched, patched_len));
    give(screen::check(&a, &b, new_chip != 0, &Work::default()))
}
