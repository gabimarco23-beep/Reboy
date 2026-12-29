#!/usr/bin/env bash
# Télécharge les moteurs libretro (cœurs déjà compilés pour Android) depuis le serveur officiel
# de libretro, et les range dans app/src/main/jniLibs/<abi>/lib<cœur>_libretro.so.
#
#   GBA : mGBA (MPL-2.0)              https://github.com/libretro/mgba
#   GBC : SameBoy (MIT)               https://github.com/libretro/SameBoy
#   NDS : melonDS DS (GPL-3.0), ou melonDS si absent
#                                     https://github.com/JesseTG/melonds-ds
#                                     https://github.com/libretro/melonDS
#   3DS : Azahar (GPL-2.0, arm64-v8a uniquement)
#                                     https://github.com/azahar-emu/azahar
#   N64 : Mupen64Plus-Next (GPL-2.0)  https://github.com/libretro/mupen64plus-libretro-nx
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

# mkxp-z n'est pas sur le serveur libretro pour Android : il est compilé par
# .github/workflows/mkxp-z.yml et rangé dans la version GitHub « moteur-mkxp-z » de ce dépôt.
fetch_mkxpz_release() {
  local abi="$1" out="$ROOT/app/src/main/jniLibs/$1"
  local repo="${GITHUB_REPOSITORY:-gabimarco23-beep/reboy}"
  command -v gh >/dev/null || { echo "  - mkxp-z ($abi) : outil gh absent"; return 1; }
  mkdir -p "$TMP/mkxpz" "$out"
  if ! gh release download moteur-mkxp-z --repo "$repo" --clobber -D "$TMP/mkxpz" \
      -p "mkxp-z_libretro_${abi}.so" -p "libc++_shared_${abi}.so" 2>/dev/null; then
    echo "  - mkxp-z ($abi) indisponible (lancer le workflow « Compiler le moteur RPG Maker »)"
    return 1
  fi
  [ -f "$TMP/mkxpz/mkxp-z_libretro_${abi}.so" ] || { echo "  - mkxp-z ($abi) absent de la version"; return 1; }
  mv "$TMP/mkxpz/mkxp-z_libretro_${abi}.so" "$out/libmkxp-z_libretro.so"
  [ -f "$TMP/mkxpz/libc++_shared_${abi}.so" ] && mv "$TMP/mkxpz/libc++_shared_${abi}.so" "$out/libc++_shared.so"
  echo "  + mkxp-z ($abi) : $(du -h "$out/libmkxp-z_libretro.so" | cut -f1)"
}

# Télécharge Azahar (3DS) : sur le serveur libretro, le nom n'a pas le suffixe « _android ».
fetch_azahar() {
  local abi="$1" out="$ROOT/app/src/main/jniLibs/$1"
  [ "$abi" = "arm64-v8a" ] || return 0
  mkdir -p "$out"
  local zip="$TMP/azahar_${abi}.zip"
  if ! curl -fsSL --retry 3 -o "$zip" "$BASE/$abi/azahar_libretro.so.zip"; then
    echo "  - azahar ($abi) indisponible"
    return 1
  fi
  unzip -o -q "$zip" -d "$TMP/$abi"
  mv "$TMP/$abi/azahar_libretro.so" "$out/libazahar_libretro.so"
  echo "  + azahar ($abi) : $(du -h "$out/libazahar_libretro.so" | cut -f1)"
}

# Télécharge libadrenotools (+ linkernsbypass) pour charger les pilotes GPU Turnip custom sur Adreno (arm64-v8a).
fetch_adrenotools() {
  local dest="$ROOT/app/src/main/cpp/third_party/libadrenotools"
  if [ -f "$dest/CMakeLists.txt" ] && [ -f "$dest/lib/linkernsbypass/CMakeLists.txt" ]; then
    echo "  + libadrenotools déjà présent"
    return 0
  fi
  rm -rf "$dest"
  mkdir -p "$(dirname "$dest")"
  git clone --depth 1 --recursive https://github.com/bylaws/libadrenotools.git "$dest"
  echo "  + libadrenotools cloné ($(git -C "$dest" rev-parse --short HEAD))"
}

fetch_adrenotools

for abi in "${ABIS[@]}"; do
  echo "Moteurs pour $abi :"
  fetch "$abi" mgba
  fetch "$abi" sameboy || true
  fetch "$abi" melondsds || fetch "$abi" melonds || true
  fetch_azahar "$abi" || true
  fetch "$abi" mupen64plus_next_gles3 || true
  fetch "$abi" mkxp-z 2>/dev/null || fetch_mkxpz_release "$abi" || true
done
