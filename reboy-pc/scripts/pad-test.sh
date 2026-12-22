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
[ -f "$json" ] || curl -fsSL --retry 3 -o "$json" https://repo1.maven.org/maven2/org/json/json/20240303/json-20240303.jar
kotlinc -nowarn -cp "$json" -include-runtime -d "$tmp/test.jar" "$app/sync/SyncProtocol.kt" "$app/pad/PadLink.kt" "$here/test-sync/PadTest.kt"
"$here/test-roms/build.sh" "$tmp/roms" >/dev/null

for n in 1 4; do
  echo "== NDS en ${n}x"
  mkdir -p "$tmp/pc$n"
  echo "{\"consoles\":{\"nds\":{\"resolution\":$n}}}" >"$tmp/pc$n/settings.json"
  export REBOY_HOME="$tmp/pc$n" REBOY_TEST_CODE=246810 LIBGL_ALWAYS_SOFTWARE=1 reboy tmp out json n
  xvfb-run -a -s "-screen 0 1280x800x24" bash -euo pipefail -c '
    "$reboy" "$tmp/roms/Test NDS.nds" >"$tmp/log" 2>&1 & pc=$!
    trap "kill $pc 2>/dev/null || true" EXIT
    for i in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/47702) 2>/dev/null && break; sleep 0.1; done
    java -Djava.awt.headless=true -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp "$tmp/test.jar:$json" PadTestKt 246810 "$out/telephone-${n}x.png" "$((n > 1 ? 2 : 1))" || { tail -20 "$tmp/log"; exit 1; }
    sleep 1
    kill -0 $pc
    import -window root "$out/pc-${n}x.png"
  '
done
