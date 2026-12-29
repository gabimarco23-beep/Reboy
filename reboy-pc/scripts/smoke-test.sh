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
  echo "{\"consoles\":{\"gba\":{\"color_correction\":false},\"gbc\":{\"color_correction\":false},\"nds\":{\"resolution\":$1},\"3ds\":{\"resolution\":$1},\"n64\":{\"resolution\":$1}}}" >"$REBOY_HOME/settings.json"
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
# 3DS : écran du haut rouge, celui du bas vert, plus étroit et centré, chacun avec un carré blanc en haut à gauche.
# En bas à droite, un autre dit que le jeu a lu le nom du joueur
for n in 1 2; do
  settings "$n"
  shot "3ds-${n}x" "Test 3DS.3dsx"
  expect "3ds-${n}x" 50 25 r
  expect "3ds-${n}x" 50 75 g
  expect "3ds-${n}x" 12 98 g
  test "$(identify -format '%wx%h' "$out/3ds-${n}x.png")" = "$((400 * n))x$((480 * n))"
  convert "$out/3ds-${n}x.png" -format '%[fx:min(min(p{w*0.03,h*0.03},p{w*0.13,h*0.53}),p{w*0.87,h*0.97})>0.9&&p{w*0.05,h*0.75}<0.1]' info: | grep -qx 1
done
# Le jeu de test écrit son image avec le processeur de la 3DS. Celui-ci (Checkpoint, libre) la dessine avec la puce
# graphique, comme les vrais jeux : sans ses dessins, il ne reste qu'un fond uni
curl -fsSL --retry 3 -o "$tmp/roms/Checkpoint.3dsx" https://github.com/BernardoGiordano/Checkpoint/releases/download/v5.3.0/Checkpoint.3dsx
echo "952545dd76646049db653d951948f98a1d94cdd1a58ca732a31f0fa4db37509e  $tmp/roms/Checkpoint.3dsx" | sha256sum -c --quiet
settings 1
shot 3ds-puce "Checkpoint.3dsx" 400
test "$(convert "$out/3ds-puce.png" -crop 400x30+0+0 +repage -format '%k' info:)" -gt 50
# Sans OpenGL 4.3 : image calculée par le processeur
MESA_GL_VERSION_OVERRIDE=4.1 shot 3ds-processeur "Test 3DS.3dsx"
expect 3ds-processeur 50 25 r
expect 3ds-processeur 50 75 g
settings 4
# Deuxième lancement : la sauvegarde du premier est relue (deux carrés blancs)
shot gba-2 "Test GBA.gba"
convert "$out/gba-2.png" -crop 1x1+25+13 -format '%[fx:mean>0.9]' info: | grep -qx 1
# N64 : fond rouge et stick au centre, à la définition choisie ; le deuxième lancement relit la sauvegarde (carré blanc)
for n in 1 4; do
  settings "$n"
  shot "n64-${n}x" "Test N64.z64"
  expect "n64-${n}x" 50 25 r
  test "$(identify -format '%wx%h' "$out/n64-${n}x.png")" = "$((320 * n))x$((240 * n))"
  convert "$out/n64-${n}x.png" -format "%[fx:p{w*18/320,h*18/240}.b>0.8]" info: | grep -qx "$((n == 4))"
done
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
# Plusieurs jeux à la suite sans fermer ReBoy, dont deux fois la même console, et la 3DS entre deux autres
for n in 1 4; do
  echo "== suite, NDS en ${n}x"
  settings "$n"
  mkdir -p "$out/suite-$n"
  xvfb-run -a -s "-screen 0 1280x800x24" timeout 300 "$reboy" --tour "$out/suite-$n" 60 \
    "$tmp/roms/Test NDS.nds" "$tmp/roms/Test GBA.gba" "$tmp/roms/Test NDS.nds" "$tmp/roms/Test NDS.nds" "$tmp/roms/Test GBC.gbc" "$tmp/roms/Test GBA.gba" "$tmp/roms/Test GBC.gbc" \
    "$tmp/roms/Test 3DS.3dsx" "$tmp/roms/Test 3DS.3dsx" "$tmp/roms/Test NDS.nds" "$tmp/roms/Test 3DS.3dsx" \
    "$tmp/roms/Test N64.z64" "$tmp/roms/Test N64.z64" "$tmp/roms/Test GBA.gba" "$tmp/roms/Test N64.z64" 2>&1 | grep -v ALSA
  for i in 1 3 4 10; do expect "suite-$n/$i" 14 42 r; done
  for i in 2 6 14; do expect "suite-$n/$i" 50 50 r; done
  test -s "$out/suite-$n/7.png"
  for i in 12 13 15; do expect "suite-$n/$i" 50 25 r; done
  for i in 8 9 11; do expect "suite-$n/$i" 50 25 r; expect "suite-$n/$i" 50 75 g; done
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
