#!/bin/sh
# Build the emulator library for Android into app/src/main/jniLibs. Needs rustup and the NDK.
set -e
cd "$(dirname "$0")/emu"
../scripts/upstream.sh
PATH="$HOME/.cargo/bin:$PATH"
SDK="${ANDROID_HOME:-/opt/android-sdk}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android26-clang"
export CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER="$BIN/x86_64-linux-android26-clang"
export RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384 --remap-path-prefix=$HOME=/build"
rustup target add aarch64-linux-android x86_64-linux-android >/dev/null 2>&1
cargo test --release --locked --lib
for t in aarch64-linux-android:arm64-v8a x86_64-linux-android:x86_64; do
  cargo build --release --locked --lib --target "${t%%:*}"
  mkdir -p "../app/src/main/jniLibs/${t##*:}"
  cp "target/${t%%:*}/release/libcrate_emu.so" "../app/src/main/jniLibs/${t##*:}/"
done
ls -l ../app/src/main/jniLibs/*/
