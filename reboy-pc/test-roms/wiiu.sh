#!/usr/bin/env bash
# Compile le jeu de test Wii U avec devkitPPC et wut (dossier DEVKITPRO, sinon leur image Docker).
# Usage : wiiu.sh <dossier de sortie>
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "${1:?dossier de sortie}"
out="$(realpath "$1")"
if [ -z "${DEVKITPRO:-}" ]; then
  exec docker run --rm -v "$here:/src:ro" -v "$out:/out" devkitpro/devkitppc:20260202 bash /src/wiiu.sh /out
fi
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
wut="$DEVKITPRO/wut"
"$DEVKITPRO/devkitPPC/bin/powerpc-eabi-g++" -std=c++17 -O2 -mcpu=750 -meabi -mhard-float -D__WIIU__ -D__WUT__ -I"$wut/include" \
  "$here/wiiu.cpp" -specs="$wut/share/wut.specs" -L"$wut/lib" -lwut -o "$tmp/wiiu.elf"
"$DEVKITPRO/tools/bin/elf2rpl" "$tmp/wiiu.elf" "$out/Test Wii U.rpx"
ls -l "$out/Test Wii U.rpx"
