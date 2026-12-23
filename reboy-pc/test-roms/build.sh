#!/usr/bin/env bash
# Compile les jeux de test (libres, écrits pour ReBoy) dans le dossier donné. Demande gcc-arm-none-eabi.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
out="${1:?dossier de sortie}"
mkdir -p "$out"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
CC=arm-none-eabi-gcc
FLAGS="-O2 -marm -ffreestanding -fno-builtin -nostdlib -Wl,--build-id=none -Wl,-z,noexecstack -Wl,--no-warn-rwx-segments"
link() { # fichier, adresse
  printf 'SECTIONS { . = %s; .all : { *(.start) *(.text*) *(.rodata*) *(.data*) *(.bss*) } /DISCARD/ : { *(.ARM.*) *(.comment) } }\n' "$2" >"$tmp/$1.ld"
}
link gba 0x08000000; link nds9 0x02000000; link nds7 0x02380000
$CC -mcpu=arm7tdmi $FLAGS -T "$tmp/gba.ld" "$here/gba.s" "$here/gba.c" -lgcc -o "$tmp/gba.elf"
$CC -mcpu=arm946e-s $FLAGS -T "$tmp/nds9.ld" "$here/nds9.c" -lgcc -o "$tmp/nds9.elf"
$CC -mcpu=arm7tdmi $FLAGS -T "$tmp/nds7.ld" "$here/nds7.c" -lgcc -o "$tmp/nds7.elf"
for f in gba nds9 nds7; do arm-none-eabi-objcopy -O binary "$tmp/$f.elf" "$tmp/$f.bin"; done
python3 -I - "$tmp" "$out" "$here/rpgm.rb" <<'P'
import struct, sys
tmp, out = sys.argv[1:3]
rd = lambda n: open(f"{tmp}/{n}.bin", "rb").read()

gba = bytearray(rd("gba").ljust(0x8000, b"\0"))
gba[0xA0:0xAC] = b"REBOYTEST".ljust(12, b"\0")
gba[0xB2] = 0x96
gba[0xBD] = (-(0x19 + sum(gba[0xA0:0xBD]))) & 255
open(f"{out}/Test GBA.gba", "wb").write(gba)

def crc16(d):
    c = 0xFFFF
    for b in d:
        c ^= b
        for _ in range(8):
            c = c >> 1 ^ (0xA001 if c & 1 else 0)
    return c
a9, a7 = rd("nds9"), rd("nds7")
pad = lambda n: (n + 0x1FF) & ~0x1FF
# Après la « zone sécurisée » (0x4000 à 0x8000), que les moteurs déchiffrent comme celle d'un vrai jeu
o9 = 0x8000
o7 = o9 + pad(len(a9))
h = bytearray(0x200)
h[0:12] = b"REBOYTEST".ljust(12, b"\0")
h[12:18] = b"####00"
struct.pack_into("<IIII", h, 0x20, o9, 0x02000000, 0x02000000, len(a9))
struct.pack_into("<IIII", h, 0x30, o7, 0x02380000, 0x02380000, len(a7))
struct.pack_into("<II", h, 0x80, o7 + len(a7), 0x4000)
struct.pack_into("<H", h, 0x15C, 0xCF56)
struct.pack_into("<H", h, 0x15E, crc16(h[:0x15E]))
rom = bytes(h).ljust(o9, b"\0") + a9.ljust(pad(len(a9)), b"\0") + a7
open(f"{out}/Test NDS.nds", "wb").write(rom.ljust(0x20000, b"\0"))

# GBC : palette 0 rouge, puis boucle. Assez pour vérifier l'image et les couleurs.
gb = bytearray(0x8000)
gb[0x100:0x104] = b"\x00\xC3\x50\x01"
gb[0x104:0x134] = bytes.fromhex("CEED6666CC0D000B03730083000C000D0008111F8889000EDCCC6EE6DDDDD999BBBB67636E0EECCCDDDC999FBBB9333E")
gb[0x134:0x13D] = b"REBOYTEST"
gb[0x143] = 0xC0
gb[0x14D] = (-sum(gb[0x134:0x14D]) - 25) & 255
code = bytes([0x3E,0x80,0xE0,0x68, 0x3E,0x1F,0xE0,0x69, 0x3E,0x00,0xE0,0x69, 0x18,0xFE])
gb[0x150:0x150 + len(code)] = code
open(f"{out}/Test GBC.gbc", "wb").write(gb)

# RPG Maker XP : un dossier avec Game.ini et les scripts, rangés comme le fait l'éditeur (Marshal de Ruby)
import os, zlib
def num(n):
    if n == 0:
        return b"\0"
    if n < 123:
        return bytes([n + 5])
    b = n.to_bytes((n.bit_length() + 7) // 8, "little")
    return bytes([len(b)]) + b
text = lambda b: b'"' + num(len(b)) + b
script = zlib.compress(open(sys.argv[3], "rb").read())
os.makedirs(f"{out}/Test RPG/Data", exist_ok=True)
open(f"{out}/Test RPG/Data/Scripts.rxdata", "wb").write(b"\x04\x08[" + num(1) + b"[" + num(3) + b"i" + num(1) + text(b"Main") + text(script))
open(f"{out}/Test RPG/Game.ini", "wb").write(b"[Game]\r\nLibrary=RGSS102E.dll\r\nScripts=Data\\Scripts.rxdata\r\nTitle=Test RPG\r\n")
P
ls -l "$out"
