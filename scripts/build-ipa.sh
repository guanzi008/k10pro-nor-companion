#!/usr/bin/env bash
# SPDX-License-Identifier: MIT
set -euo pipefail
cd "$(dirname "$0")/.."
bash scripts/build-ios-site.sh
xcodegen generate --spec ios/project.yml --project ios
xcodebuild -project ios/K10ProCompanion.xcodeproj -scheme K10ProCompanion \
  -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' \
  -derivedDataPath ios/.build CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO \
  ARCHS=arm64 ONLY_ACTIVE_ARCH=NO build

app=ios/.build/Build/Products/Release-iphoneos/K10ProCompanion.app
version=$(/usr/libexec/PlistBuddy -c 'Print :CFBundleShortVersionString' "$app/Info.plist")
dist="$PWD/ios/.build/dist"
mkdir -p "$dist"
archive="$dist/K10Pro-Companion-$version-unsigned.ipa"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir "$work/Payload"
ditto "$app" "$work/Payload/K10ProCompanion.app"
(cd "$work" && /usr/bin/zip -qry app.ipa Payload)
python3 scripts/verify-ipa.py "$work/app.ipa" "$version"
mv "$work/app.ipa" "$archive"
(cd "$dist" && shasum -a 256 "$(basename "$archive")" > SHA256SUMS-iOS)
