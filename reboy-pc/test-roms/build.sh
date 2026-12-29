#!/usr/bin/env bash
# Compile les jeux de test (libres, écrits pour ReBoy) dans le dossier donné. Demande gcc-arm-none-eabi, clang, lld et llvm.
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
link gba 0x08000000; link nds9 0x02000000; link nds7 0x02380000; link n3ds 0x00100000
$CC -mcpu=arm7tdmi $FLAGS -T "$tmp/gba.ld" "$here/gba.s" "$here/gba.c" -lgcc -o "$tmp/gba.elf"
$CC -mcpu=arm946e-s $FLAGS -T "$tmp/nds9.ld" "$here/nds9.c" -lgcc -o "$tmp/nds9.elf"
$CC -mcpu=arm7tdmi $FLAGS -T "$tmp/nds7.ld" "$here/nds7.c" -lgcc -o "$tmp/nds7.elf"
$CC -mcpu=mpcore $FLAGS -T "$tmp/n3ds.ld" "$here/n3ds.c" -lgcc -o "$tmp/n3ds.elf"
for f in gba nds9 nds7 n3ds; do arm-none-eabi-objcopy -O binary "$tmp/$f.elf" "$tmp/$f.bin"; done
# Ubuntu 26.04 n'a plus de gcc pour MIPS : clang sait le faire
MIPS="clang --target=mips-linux-gnu -O2 -march=mips3 -mabi=32 -mfp32 -msoft-float -mno-abicalls -fno-pic -G0 -ffreestanding -fno-builtin -nostdlib -static -fuse-ld=lld -Wl,--entry=0 -Wl,--build-id=none"
n64() { # fichier, source, adresse
  printf 'SECTIONS { . = %s; .all : { *(.start) *(.text*) *(.rodata*) *(.data*) bss_start = .; *(.bss* COMMON) . = ALIGN(4); bss_end = .; } /DISCARD/ : { *(.MIPS.*) *(.reginfo) *(.comment) *(.pdr) *(.gnu.attributes) } }\n' "$3" >"$tmp/$1.ld"
  $MIPS -T "$tmp/$1.ld" "$here/$2" -o "$tmp/$1.elf"
  llvm-objcopy -O binary "$tmp/$1.elf" "$tmp/$1.bin"
}
n64 n64boot n64.S 0xA4000040
n64 n64 n64.c 0x80000400
python3 -I - "$tmp" "$out" <<'P'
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

# 3DS : programme au format 3DSX, un seul bloc de code et rien à déplacer
code = rd("n3ds")
code = code.ljust((len(code) + 0xFFF) & ~0xFFF, b"\0")
open(f"{out}/Test 3DS.3dsx", "wb").write(b"3DSX" + struct.pack("<HHIIIIII", 32, 8, 0, 0, len(code), 0, 0, 0) + bytes(24) + code)

# N64 : en-tête, amorce, puis le jeu, que l'amorce copie d'un bloc (64 Ko)
n64 = bytearray(0x101000)
struct.pack_into(">IIII", n64, 0, 0x80371240, 0x0000000F, 0x80000400, 0x00001444)
n64[0x20:0x34] = b"REBOY TEST".ljust(20)
n64[0x3B:0x3F] = b"NRBE"
boot, game = rd("n64boot"), rd("n64")
assert len(boot) <= 0xFC0 and len(game) <= 0x10000
n64[0x40:0x40 + len(boot)] = boot
n64[0x1000:0x1000 + len(game)] = game
open(f"{out}/Test N64.z64", "wb").write(n64)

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
P
python3 -I "$here/rpgm.py" "$out"
ls -l "$out"
