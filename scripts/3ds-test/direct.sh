#!/usr/bin/env bash
# Essaie l'affichage direct (app/src/main/cpp/reboy_direct.c) sur ordinateur, avec un vrai moteur en OpenGL :
#   scripts/3ds-test/direct.sh azahar_libretro.so "Test 3DS.3dsx"
# Demande gcc, un JDK, libegl-dev et libgles-dev. Les jeux de test viennent de reboy-pc/test-roms/build.sh.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
cpp="$here/../../app/src/main/cpp"
core="$(realpath "$1")"; rom="$(realpath "$2")"
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
jdk="$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")"
gcc -g -O2 -Wall -fPIC -shared -include "$here/desktop.h" -I"$cpp" -I"$jdk/include" -I"$jdk/include/linux" \
  "$cpp"/reboy_{libretro,vulkan,direct}.c "$here/screen.c" -o "$tmp/libreboy.so" -lEGL -lGLESv2 -ldl -lpthread
javac -d "$tmp" "$here/com/reboy/emulator/LibretroBridge.java"
mkdir "$tmp/save"
EGL_PLATFORM="${EGL_PLATFORM:-surfaceless}" java -cp "$tmp" com.reboy.emulator.LibretroBridge "$core" "$rom" "$tmp/save" "$tmp/libreboy.so"
