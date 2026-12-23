#!/bin/sh
# Build fm1-emu (MIT, Joakim Eriksson) for the browser into web/src/jsMain/resources/emu, from the commit in emu/Cargo.toml. Needs rustup and git.
set -e
cd "$(dirname "$0")"
PATH="$HOME/.cargo/bin:$PATH"
REV=$(sed -n 's/^fm1-core.*rev = "\([0-9a-f]*\)".*/\1/p' emu/Cargo.toml)
SRC=build/fm1-emu; OUT=web/src/jsMain/resources/emu
if [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" != "$REV" ]; then
  rm -rf "$SRC"; git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/joakimeriksson/fm1-emu "$REV"
  git -C "$SRC" checkout -q FETCH_HEAD
fi
rustup target add wasm32-unknown-unknown >/dev/null 2>&1
# As upstream's web/build.sh: one unit, more inlining, and a function table the JIT can add blocks to.
export CARGO_PROFILE_RELEASE_CODEGEN_UNITS=1 CARGO_PROFILE_RELEASE_STRIP=symbols
export RUSTFLAGS="-Cllvm-args=-inline-threshold=2000 -Clink-arg=--export-table -Clink-arg=--growable-table --remap-path-prefix=$HOME=/build"
(cd "$SRC" && cargo build --release --locked -p fm1-web --target wasm32-unknown-unknown --target-dir target/wasm)
mkdir -p "$OUT"
cp "$SRC/target/wasm/wasm32-unknown-unknown/release/fm1_web.wasm" "$SRC/web/worklet.js" "$OUT/"
ls -l "$OUT"
