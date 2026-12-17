#!/usr/bin/env bash
# Télécharge les moteurs libretro (cœurs déjà compilés pour Android) depuis le serveur officiel
# de libretro, et les range dans app/src/main/jniLibs/<abi>/lib<cœur>_libretro.so.
#
#   GBA : mGBA (MPL-2.0)              https://github.com/libretro/mgba
#   GBC : SameBoy (MIT)               https://github.com/libretro/SameBoy
#   NDS : melonDS DS (GPL-3.0), ou melonDS si absent
#                                     https://github.com/JesseTG/melonds-ds
#                                     https://github.com/libretro/melonDS
#   RPG Maker XP/VX/VX Ace : mkxp-z (GPL-2.0)   https://github.com/mkxp-z/mkxp-z
#
# Usage : scripts/fetch-cores.sh [abi…]   (par défaut : arm64-v8a armeabi-v7a)
set -euo pipefail

BASE="${LIBRETRO_BUILDBOT:-https://buildbot.libretro.com/nightly/android/latest}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(arm64-v8a armeabi-v7a)
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

# Télécharge un cœur ; renvoie 1 s'il n'existe pas pour cette architecture.
fetch() {
  local abi="$1" core="$2" out="$ROOT/app/src/main/jniLibs/$1"
  mkdir -p "$out"
  local zip="$TMP/${core}_${abi}.zip"
  if ! curl -fsSL --retry 3 -o "$zip" "$BASE/$abi/${core}_libretro_android.so.zip"; then
    echo "  - $core ($abi) indisponible"
    return 1
  fi
  unzip -o -q "$zip" -d "$TMP/$abi"
  mv "$TMP/$abi/${core}_libretro_android.so" "$out/lib${core}_libretro.so"
  echo "  + $core ($abi) : $(du -h "$out/lib${core}_libretro.so" | cut -f1)"
}

for abi in "${ABIS[@]}"; do
  echo "Moteurs pour $abi :"
  fetch "$abi" mgba
  fetch "$abi" sameboy || true
  fetch "$abi" melondsds || fetch "$abi" melonds || true
  fetch "$abi" mkxp-z || true
done
