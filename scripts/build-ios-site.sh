#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p ios/Site
cp -R web/. ios/Site/
cp ios/Interface/* ios/Site/
