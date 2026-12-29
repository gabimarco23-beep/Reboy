#!/usr/bin/env bash
# Télécharge les moteurs libretro pour PC (serveur officiel de libretro, et mkxp-z compilé par ReBoy) dans un dossier.
# Usage : scripts/fetch-cores.sh windows|linux <dossier>
set -euo pipefail
case "${1:?windows ou linux}" in
  windows) ext=dll ;;
  linux) ext=so ;;
  *) echo "Système inconnu : $1" >&2; exit 2 ;;
esac
out="${2:?dossier de sortie}"
base="https://buildbot.libretro.com/nightly/$1/x86_64/latest"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$out"
fetch() {
  curl -fsSL --retry 3 -o "$tmp/$1.zip" "$base/$1_libretro.$ext.zip" || return 1
  if command -v unzip >/dev/null; then
    unzip -o -q "$tmp/$1.zip" "$1_libretro.$ext" -d "$out"
  else # Windows (Git Bash)
    7z x -y -o"$out" "$tmp/$1.zip" "$1_libretro.$ext" >/dev/null
  fi
  echo "+ $1"
}
fetch mgba
fetch sameboy || echo "- sameboy absent : mGBA fera tourner les jeux GBC"
fetch melondsds || fetch melonds
fetch azahar
fetch mupen64plus_next
fetch cemu
# Pas chez libretro : compilé par .github/workflows/mkxp-z-pc.yml
curl -fsSL --retry 3 -o "$out/mkxp-z_libretro.$ext" "https://github.com/gabimarco23-beep/reboy/releases/download/moteur-mkxp-z-pc/mkxp-z_libretro.$ext"
echo "+ mkxp-z"
