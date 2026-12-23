#!/usr/bin/env bash
# Teste les sauvegardes partagées : le code de l'appli Android parle au vrai programme du PC.
# Usage : scripts/sync-test.sh <programme reboy>. Demande kotlinc et java.
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
reboy="$(realpath "$1")"
tmp="$(mktemp -d)"
server=
trap '[ -z "$server" ] || kill "$server"; rm -rf "$tmp"' EXIT
json="${ORG_JSON_JAR:-$tmp/json.jar}"
[ -f "$json" ] || "$here/scripts/fetch-json.sh" "$json"
kotlinc -nowarn -cp "$json" -include-runtime -d "$tmp/test.jar" "$here"/../app/src/main/java/com/reboy/sync/{SyncProtocol,SaveSyncEngine,RpgSaves}.kt "$here/test-sync/SyncTest.kt"
mkdir -p "$tmp/pc" "$tmp/phone"
REBOY_HOME="$tmp/pc" "$reboy" --sync-test 012345 &
server=$!
sleep 1
java -Dfile.encoding=UTF-8 -Dsun.jnu.encoding=UTF-8 -cp "$tmp/test.jar:$json" SyncTestKt "$tmp/pc" "$tmp/phone"
