#!/usr/bin/env bash
# Vérifie le son accéléré ou ralenti du réglage « Vitesse du jeu ». Demande kotlinc et java.
set -euo pipefail
cd "$(dirname "$0")/../.."
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
kotlinc -nowarn -include-runtime -d "$tmp/t.jar" app/src/main/java/com/reboy/emulator/TimeStretch.kt scripts/speed-test/StretchTest.kt
java -cp "$tmp/t.jar" StretchTestKt
