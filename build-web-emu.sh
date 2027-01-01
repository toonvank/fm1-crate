#!/bin/sh
# Build fm1-emu (MIT, Joakim Eriksson) for the browser into web/src/jsMain/resources/emu, with what Crate adds to it (scripts/upstream.sh). Needs rustup and git.
set -e
cd "$(dirname "$0")"
PATH="$HOME/.cargo/bin:$PATH"
SRC=build/fm1-emu; OUT=web/src/jsMain/resources/emu
scripts/upstream.sh
rustup target add wasm32-unknown-unknown >/dev/null 2>&1
# As upstream's web/build.sh: one unit, more inlining, and a function table the JIT can add blocks to.
export CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 CARGO_PROFILE_RELEASE_STRIP=symbols
export RUSTFLAGS="-Cllvm-args=-inline-threshold=2000 -Clink-arg=--export-table -Clink-arg=--growable-table --remap-path-prefix=$HOME=/build"
(cd "$SRC" && cargo build --release --locked -p fm1-web --target wasm32-unknown-unknown --target-dir target/wasm)
mkdir -p "$OUT"
cp "$SRC/target/wasm/wasm32-unknown-unknown/release/fm1_web.wasm" "$SRC/web/worklet.js" "$SRC/web/jit.js" "$OUT/"
# What makes and tries a live screen for a firmware nobody tried (emu/src/screen.rs), for lab.js. It runs whole firmwares for minutes: more stack.
(cd emu/web && RUSTFLAGS="$RUSTFLAGS -Clink-arg=-zstack-size=16777216" cargo build --release --locked --target wasm32-unknown-unknown)
cp emu/web/target/wasm32-unknown-unknown/release/crate_lab.wasm "$OUT/lab.wasm"
ls -l "$OUT"
