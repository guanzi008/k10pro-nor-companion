#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# The phone has its own launcher. Bundle its dependencies into a classic
# script so WKWebView needs no module fetches across custom URL schemes.
bash scripts/build-sstv.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cp -R web/core web/protocol web/vendor web/*-panel.mjs "$work/"
cp ios/Interface/*.mjs "$work/"
npm exec --yes --package=esbuild@0.25.12 -- esbuild "$work/app.mjs" \
  --bundle --format=iife --target=safari16 --outfile="$work/app.js"
node --check "$work/app.js"
mkdir -p "$work/Site"
cp ios/Interface/{index.html,style.css} "$work/app.js" web/vendor/satellite.LICENSE.md LICENSE "$work/Site/"
cp ios/.build/sstv/js/sstv.js "$work/Site/"
cp android/NOTICE "$work/Site/NOTICE"
cp android/LICENSE "$work/Site/LICENSE-APACHE"
if [[ -d ios/Site ]]; then mv ios/Site "$work/previous"; fi
mv "$work/Site" ios/Site
cp android/app/src/main/res/mipmap-xxxhdpi/ic_launcher.png ios/Assets.xcassets/AppIcon.appiconset/AppIcon.png
