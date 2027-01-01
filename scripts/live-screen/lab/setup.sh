#!/bin/bash
# The lab that makes and tests the live-screen patches: bash scripts/live-screen/lab/setup.sh
# It lives outside the repository (FM1_LAB, or ~/.cache/fm1-research), because it fills with other people's firmwares:
#   fm1-emu/        the emulator, with what the tests need to see (emu.patch)
#   fm1-emu-trace/  the same, noting where a firmware paints (emu-trace.patch)
#   tools/          the test programs, built here from probe/ and sites/
#   inj/live.bin    the part that sends the screen (../live.c)
#   fw/ live7/ tmp/ originals by hash, patched ones, results
# Then: python3 -I scripts/live-screen/lab/update.py
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
lab=${FM1_LAB:-$HOME/.cache/fm1-research}
commit=80943d68cb508865701e057a755be468e51d8837
mkdir -p "$lab"/{fw,live7,tools,inj,tmp/w/v7}

for pair in fm1-emu:emu.patch fm1-emu-trace:emu-trace.patch; do
    dir=$lab/${pair%%:*}
    patch=$here/${pair##*:}
    if [ ! -d "$dir" ]; then
        git clone -q https://github.com/joakimeriksson/fm1-emu "$dir"
        git -C "$dir" checkout -q "$commit"
        git -C "$dir" apply "$patch"
    elif [ "$(git -C "$dir" rev-parse HEAD)" != "$commit" ] || ! git -C "$dir" diff | cmp -s - "$patch"; then
        echo "$dir is not $commit with ${pair##*:}. Move it away, or save what you changed: git -C $dir diff > $patch" >&2
        exit 1
    fi
done

# (copied, not built in place: the emulator's path is beside them)
tools="addr cable held livetest loud vary"
for crate in probe sites; do
    mkdir -p "$lab/$crate"
    cp -r "$here/$crate/." "$lab/$crate/"
done
(cd "$lab/probe" && cargo build -q --release $(printf -- '--bin %s ' $tools))
(cd "$lab/sites" && cargo build -q --release --bin sites)
# (by another name first: a program that is running cannot be written over)
for tool in $tools; do
    cp "$lab/probe/target/release/$tool" "$lab/tools/$tool.new"
    mv "$lab/tools/$tool.new" "$lab/tools/$tool"
done
cp "$lab/sites/target/release/sites" "$lab/tools/sites.new"
mv "$lab/tools/sites.new" "$lab/tools/sites"

[ -f "$lab/inj/live.bin" ] || bash "$here/../build.sh" "$lab/inj/live.bin"
echo "The lab is ready in $lab"
