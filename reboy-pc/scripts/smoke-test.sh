#!/usr/bin/env bash
# Lance les jeux de test avec les moteurs installés, sur un écran virtuel, et vérifie leurs images.
# Usage : scripts/smoke-test.sh <programme reboy> <dossier des captures>
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
reboy="$(realpath "$1")"
mkdir -p "$2"
out="$(realpath "$2")"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$here/test-roms/build.sh" "$tmp/roms"
export REBOY_HOME="$tmp/home" REBOY_DEBUG=1 LIBGL_ALWAYS_SOFTWARE=1

shot() { # nom, jeu, nombre d'images (90)
  echo "== $1"
  xvfb-run -a -s "-screen 0 1280x800x24" timeout 150 "$reboy" --shot "$tmp/roms/$2" "$out/$1.png" "${3:-90}" 2>&1 | grep -v ALSA || true
  test -s "$out/$1.png"
}
expect() { # nom, x, y (de 0 à 100 %), canal qui doit dominer
  local w h rgb
  read -r w h < <(identify -format '%w %h\n' "$out/$1.png")
  rgb="$(convert "$out/$1.png" -format "%[fx:round(255*p{$((w * $2 / 100)),$((h * $3 / 100))}.r)] %[fx:round(255*p{$((w * $2 / 100)),$((h * $3 / 100))}.g)] %[fx:round(255*p{$((w * $2 / 100)),$((h * $3 / 100))}.b)]" info:)"
  echo "$1 ${w}x$h ($2 %, $3 %) : $rgb, attendu : $4"
  awk -v c="$4" '{ v["r"]=$1; v["g"]=$2; v["b"]=$3; for (k in v) if (k != c && v[k] + 40 > v[c]) exit 1 }' <<<"$rgb"
}
# Couleurs brutes : la correction d'écran GBA / GBC changerait les teintes attendues
settings() {
  mkdir -p "$REBOY_HOME"
  echo "{\"consoles\":{\"gba\":{\"color_correction\":false},\"gbc\":{\"color_correction\":false},\"nds\":{\"resolution\":$1}}}" >"$REBOY_HOME/settings.json"
}

settings 1
shot gba "Test GBA.gba"
expect gba 50 50 r
# SameBoy joue d'abord l'animation de démarrage de la console
shot gbc "Test GBC.gbc" 600
expect gbc 50 50 r
shot nds-1x "Test NDS.nds"
expect nds-1x 14 42 r
expect nds-1x 88 38 g
settings 4
shot nds-4x "Test NDS.nds"
expect nds-4x 14 42 r
expect nds-4x 88 38 g
test "$(identify -format '%w' "$out/nds-4x.png")" = 1024
# Deuxième lancement : la sauvegarde du premier est relue (deux carrés blancs)
shot gba-2 "Test GBA.gba"
convert "$out/gba-2.png" -crop 1x1+25+13 -format '%[fx:mean>0.9]' info: | grep -qx 1
# RPG Maker : fond rouge, touches et texte lus, sauvegarde relue (carré blanc) ; le dossier du jeu ne change pas
(cd "$tmp/roms/Test RPG" && find . -type f -exec sha256sum {} + | sort) >"$tmp/rpg-avant"
shot rpgm "Test RPG/Game.ini"
expect rpgm 50 50 r
test -n "$(find "$REBOY_HOME/saves/rpgm" -name 'Save1.rxdata')"
shot rpgm-2 "Test RPG/Game.ini"
convert "$out/rpgm-2.png" -crop 1x1+25+25 -format '%[fx:mean>0.9]' info: | grep -qx 1
(cd "$tmp/roms/Test RPG" && find . -type f -exec sha256sum {} + | sort) | cmp - "$tmp/rpg-avant"
# Jeu NDS qui a déjà une sauvegarde, comme celle reçue du téléphone : elle doit rester intacte
sav="$REBOY_HOME/saves/nds/Test NDS - Joueur 1.sav"
mkdir -p "$(dirname "$sav")"
head -c 524288 /dev/urandom >"$sav"
cp "$sav" "$tmp/avant.sav"
for n in 1 4; do
  settings "$n"
  shot "nds-sauvegarde-${n}x" "Test NDS.nds"
  expect "nds-sauvegarde-${n}x" 14 42 r
  cmp "$sav" "$tmp/avant.sav"
done
# Plusieurs jeux à la suite sans fermer ReBoy, dont deux fois la même console
for n in 1 4; do
  echo "== suite, NDS en ${n}x"
  settings "$n"
  mkdir -p "$out/suite-$n"
  xvfb-run -a -s "-screen 0 1280x800x24" timeout 200 "$reboy" --tour "$out/suite-$n" 60 \
    "$tmp/roms/Test NDS.nds" "$tmp/roms/Test GBA.gba" "$tmp/roms/Test NDS.nds" "$tmp/roms/Test NDS.nds" "$tmp/roms/Test GBC.gbc" "$tmp/roms/Test GBA.gba" "$tmp/roms/Test GBC.gbc" 2>&1 | grep -v ALSA
  for i in 1 3 4; do expect "suite-$n/$i" 14 42 r; done
  for i in 2 6; do expect "suite-$n/$i" 50 50 r; done
  test -s "$out/suite-$n/7.png"
done
# Wii U : télé rouge avec un carré blanc, GamePad vert. Le deuxième lancement vérifie aussi que le premier s'est bien fermé.
"$here/test-roms/wiiu.sh" "$tmp/roms"
wiiu() { # écran
  echo "{\"consoles\":{\"wiiu\":{\"filter\":\"Smooth\",\"resolution\":1,\"wiiu_screen\":\"$1\"}}}" >"$REBOY_HOME/settings.json"
}
wiiu Tv
shot wiiu "Test Wii U.rpx" 200
expect wiiu 50 50 r
test -d "$REBOY_HOME/saves/wiiu/Joueur 1/Cemu/mlc01"
wiiu GamePad
shot wiiu-gamepad "Test Wii U.rpx" 200
expect wiiu-gamepad 50 50 g
echo "Tout est bon."
