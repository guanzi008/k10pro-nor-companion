#!/usr/bin/env bash
set -euo pipefail
root=$(cd -- "$(dirname -- "$0")/.." && pwd)
farad=${1:-"$root/../farad"}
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
