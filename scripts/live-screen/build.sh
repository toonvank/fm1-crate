#!/bin/bash
# Rebuild the shared USB sender. This does not read or write a firmware package.
set -euo pipefail
toolchain=${JIELI_TOOLCHAIN:-"$HOME/.jieli/toolchain"}
out=${1:?Usage: bash scripts/live-screen/build.sh path/to/live.bin}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
"$toolchain/pi32v2/bin/clang" -target pi32v2 -Os -fno-builtin -mcpu=r3 -mfprev1 -Wall -Werror \
    -c "$(dirname "$0")/live.c" -o "$work/live.o"
cat > "$work/live.ld" <<'EOF'
SECTIONS {
    .text 0x02000000 : { *(.live) *(.text*) *(.rodata*) }
    /DISCARD/ : { *(.comment) *(.note*) }
}
EOF
"$toolchain/pi32v2/bin/ld" -e live -T "$work/live.ld" "$work/live.o" -o "$work/live.elf"
"$toolchain/common/bin/objdump" -h "$work/live.elf" > "$work/sections"
if grep -E '\.(data|bss|rodata)' "$work/sections"; then
    echo "The sender must fit in the text section." >&2
    exit 1
fi
"$toolchain/common/bin/objcopy" -O binary -j .text "$work/live.elf" "$out"
sha256sum "$out"
