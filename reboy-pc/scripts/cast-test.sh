#!/usr/bin/env bash
# Teste la réception d'un jeu diffusé par le téléphone, dans un écran virtuel.
# Usage : scripts/cast-test.sh <programme reboy> <dossier des captures>. Demande python3, xvfb, xdotool et imagemagick.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
reboy="$(realpath "$1")"
mkdir -p "$2"
out="$(realpath "$2")"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
echo '{"receive_cast":true}' >"$tmp/settings.json"
export REBOY_HOME="$tmp" REBOY_NO_INTRO=1 LIBGL_ALWAYS_SOFTWARE=1 reboy tmp out here
xvfb-run -a -s "-screen 0 1280x800x24" bash -euo pipefail -c '
  "$reboy" >"$tmp/log" 2>&1 & pc=$!
  trap "kill $pc 2>/dev/null || true" EXIT
  for i in $(seq 100); do (exec 3<>/dev/tcp/127.0.0.1/47700) 2>/dev/null && break; sleep 0.1; done
  sleep 1
  python3 -I "$here/test-sync/cast_test.py" "$out" || { tail -20 "$tmp/log"; exit 1; }
  kill -0 $pc
'
