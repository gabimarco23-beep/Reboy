#!/usr/bin/env bash
# Teste le mode ReboyRemote : la manette de l'appli Android joue sur ReBoy PC, dans un écran virtuel.
# Usage : scripts/pad-test.sh <programme reboy> <dossier des captures>. Demande kotlinc, java, xvfb et imagemagick.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
reboy="$(realpath "$1")"
mkdir -p "$2"
out="$(realpath "$2")"
app="$here/../app/src/main/java/com/reboy"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
json="${ORG_JSON_JAR:-$tmp/json.jar}"
[ -f "$json" ] || "$here/scripts/fetch-json.sh" "$json"
kotlinc -nowarn -cp "$json" -include-runtime -d "$tmp/test.jar" "$app/sync/SyncProtocol.kt" "$app/pad/PadLink.kt" "$app/pad/SoundBuffer.kt" "$here/test-sync/PadTest.kt"
games="${GAMES:-nds:1 nds:4 3ds:1 3ds:2 n64:1 n64:4 rpgm:1 wiiu:1 wiiu:2}"
# ROMS : dossier de jeux de test déjà compilés
if [ -n "${ROMS:-}" ]; then ln -s "$(realpath "$ROMS")" "$tmp/roms"; else
  "$here/test-roms/build.sh" "$tmp/roms" >/dev/null
  case "$games" in *wiiu*) "$here/test-roms/wiiu.sh" "$tmp/roms" >/dev/null ;; esac
fi

for game in $games; do
  console="${game%:*}" n="${game#*:}"
  title="Test ${console^^}"
  [ "$console" != wiiu ] || title="Test Wii U"
  case "$console" in wiiu) file="$title.rpx" ;; nds) file="$title.nds" ;; 3ds) file="$title.3dsx" ;; n64) file="$title.z64" ;; rpgm) file="Test RPG/Game.ini" ;; esac
  echo "== $title en ${n}x"
  mkdir -p "$tmp/pc-$console-$n"
  echo "{\"consoles\":{\"$console\":{\"resolution\":$n}}}" >"$tmp/pc-$console-$n/settings.json"
  export REBOY_HOME="$tmp/pc-$console-$n" REBOY_TEST_CODE=246810 LIBGL_ALWAYS_SOFTWARE=1 reboy tmp out json n console file
  xvfb-run -a -s "-screen 0 1280x800x24" bash -euo pipefail -c '
    "$reboy" "$tmp/roms/$file" >"$tmp/log" 2>&1 & pc=$!
    trap "kill $pc 2>/dev/null || true" EXIT
    for i in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/47702) 2>/dev/null && break; sleep 0.1; done
    java -Djava.awt.headless=true -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp "$tmp/test.jar:$json" PadTestKt 246810 "$out/telephone-$console-${n}x.png" "$((n > 1 ? 2 : 1))" 0.19,0.307 "$console" || { tail -20 "$tmp/log"; exit 1; }
    sleep 1
    kill -0 $pc
    import -window root "$out/pc-$console-${n}x.png"
  '
done
