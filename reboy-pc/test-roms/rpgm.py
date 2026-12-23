"""Fabrique le jeu de test RPG Maker XP : un dossier avec Game.ini et les scripts, rangés comme le fait l'éditeur (Marshal de Ruby).
Usage : python rpgm.py <dossier>"""
import sys, zlib
from pathlib import Path


def num(n):
    if n == 0:
        return b"\0"
    if n < 123:
        return bytes([n + 5])
    b = n.to_bytes((n.bit_length() + 7) // 8, "little")
    return bytes([len(b)]) + b


def text(b):
    return b'"' + num(len(b)) + b


game = Path(sys.argv[1], "Test RPG")
(game / "Data").mkdir(parents=True, exist_ok=True)
source = Path(__file__).with_suffix(".rb").read_bytes().replace(b"\r\n", b"\n")
scripts = [zlib.compress(s) for s in source.split(b"#--- script suivant\n")]
entries = [b"[" + num(3) + b"i" + num(i) + text(b"Script %d" % i) + text(s) for i, s in enumerate(scripts, 1)]
(game / "Data/Scripts.rxdata").write_bytes(b"\x04\x08[" + num(len(entries)) + b"".join(entries))
(game / "Game.ini").write_bytes(b"[Game]\r\nLibrary=RGSS102E.dll\r\nScripts=Data\\Scripts.rxdata\r\nTitle=Test RPG\r\n")
