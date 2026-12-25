#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
farad=$(cd -- "${1:-"$root/../farad"}" && pwd)
dest=${2:-"$root/web"}
target=${K10_WASM_TARGET_DIR:-"$root/.local/wasm-target"}
if [[ "$dest" != "$root/web" ]]; then
    mkdir -p "$dest"
    cp -R "$root/web/." "$dest/"
fi
cargo +stable build --manifest-path "$farad/emu/Cargo.toml" --target-dir "$target" \
    --target wasm32-unknown-unknown --lib --release --locked
install -m 644 "$target/wasm32-unknown-unknown/release/farad_emu.wasm" "$dest/sim/farad_emu.wasm"
install -m 644 "$farad/LICENSE" "$dest/sim/LICENSE-GPL-3.0.txt"

mkdir -p "$dest/sim/generated"
dest=$(cd -- "$dest" && pwd)
(
    cd -- "$farad"
    sysroot=$(rustc --print sysroot)
    host=$(rustc -vV | sed -n 's/^host: //p')
    llvm_tools="$sysroot/lib/rustlib/$host/bin"
    PATH="$llvm_tools:$PATH" ./farad size --target UV-K10Pro --deny-warnings
    "$llvm_tools/llvm-objcopy" -O binary target/thumbv6m-none-eabi/release/firmware \
        "$dest/sim/generated/farad-k10pro.bin"
)
