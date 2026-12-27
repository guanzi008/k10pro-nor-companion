#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
out="$PWD/ios/.build/sstv"
mkdir -p "$out"
compiler="$PWD/ios/compiler/node_modules/kotlin-compiler"
if [[ ! -x "$compiler/bin/kotlinc-js" ]]; then
    npm ci --prefix ios/compiler --no-audit --no-fund --ignore-scripts
    compiler="$PWD/ios/compiler/node_modules/kotlin-compiler"
fi
src=android/app/src/main/java/io/github/f0c/k10bleplus/audio/SstvDecoder.kt
if [[ -s "$out/js/sstv.js" && "$out/js/sstv.js" -nt "$src" && "$out/js/sstv.js" -nt ios/SstvBridge.kt && "$out/js/sstv.js" -nt scripts/build-sstv.sh ]]; then exit 0; fi
# Kotlin/JS uses the Kotlin standard library's array copies and ties-to-even rounding.
sed -E 's/Math\.rint\(/kotlin.math.round(/g; s/System\.arraycopy\(([a-zA-Z]+), drop, [a-zA-Z]+, 0, remain\)/\1.copyInto(\1, 0, drop, drop + remain)/' "$src" > "$out/SstvDecoder.kt"
lib="$compiler/lib/kotlin-stdlib-js.klib"
"$compiler/bin/kotlinc-js" -libraries "$lib" -Xir-produce-klib-file -ir-output-dir "$out/klib" -ir-output-name sstv "$out/SstvDecoder.kt" ios/SstvBridge.kt
"$compiler/bin/kotlinc-js" -libraries "$lib" -Xinclude="$out/klib/sstv.klib" -Xir-produce-js -Xir-dce -ir-output-dir "$out/js" -ir-output-name sstv -module-kind plain
