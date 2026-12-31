#!/bin/sh
# fm1-emu (MIT, Joakim Eriksson) into build/fm1-emu: the commit in emu/upstream/commit with emu/upstream/state.patch on it,
# which lets a machine go on from another's state. Both emulator builds use it.
# After a change in build/fm1-emu: scripts/upstream.sh --save writes the patch again.
set -e
cd "$(dirname "$0")/.."
SRC=build/fm1-emu; REV=$(cat emu/upstream/commit); PATCH=emu/upstream/state.patch
stamp() { echo "$REV $(sha256sum "$PATCH" | cut -d' ' -f1)"; }
if [ "$1" = --save ]; then
  git -C "$SRC" add -N . && git -C "$SRC" diff > "$PATCH"; stamp > "$SRC/.git/crate"; exit
fi
[ "$(cat "$SRC/.git/crate" 2>/dev/null)" = "$(stamp)" ] && exit
if [ "$(git -C "$SRC" rev-parse HEAD 2>/dev/null)" != "$REV" ]; then
  rm -rf "$SRC"; git init -q "$SRC"
  git -C "$SRC" fetch -q --depth 1 https://github.com/joakimeriksson/fm1-emu "$REV"
fi
git -C "$SRC" checkout -qf FETCH_HEAD 2>/dev/null || git -C "$SRC" checkout -qf "$REV"
git -C "$SRC" clean -fdq
git -C "$SRC" apply "$PWD/$PATCH"
stamp > "$SRC/.git/crate"
