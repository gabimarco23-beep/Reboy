"""Faux téléphone : diffuse un jeu vers ReBoy PC. Lancé par scripts/cast-test.sh <dossier des captures>."""
import os, socket, struct, subprocess, sys, threading, time, zlib

out = sys.argv[1]


def ok(what, good):
    print("✓" if good else "✗", what, flush=True)
    if not good:
        sys.exit(1)


def exact(s, n):
    b = b""
    while len(b) < n:
        c = s.recv(n - len(b))
        if not c:
            raise EOFError
        b += c
    return b


def pixel(name, x, y):
    subprocess.run(["import", "-window", "root", f"{out}/{name}.png"], check=True)
    r = subprocess.run(["convert", f"{out}/{name}.png", "-format", f"%[fx:round(255*p{{{x},{y}}}.r)] %[fx:round(255*p{{{x},{y}}}.g)] %[fx:round(255*p{{{x},{y}}}.b)]", "info:"], capture_output=True, text=True, check=True)
    return [int(v) for v in r.stdout.split()]


udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
udp.settimeout(2)
udp.sendto(b"RBRM?", ("127.0.0.1", 47701))
answer = udp.recv(300)
ok("le PC répond à la recherche", answer[:5] == b"RBRM!" and struct.unpack("<H", answer[5:7])[0] == 47700)

s = socket.create_connection(("127.0.0.1", 47700), 5)
s.sendall(b"RBRM\x01")
head = exact(s, 6)
exact(s, head[5])
ok("accueil", head[:5] == b"RBRM\x01")

got = {"buttons": [], "pong": 0, "color": False, "h264": False, "key": 0}


def receive():
    try:
        while True:
            kind, n = struct.unpack("<BI", exact(s, 5))
            d = exact(s, n)
            if kind == 0x81:
                got["buttons"].append(int.from_bytes(d, "little"))
                got["size"] = n
            got["pong"] += kind == 0x84
            got["key"] += kind == 0x82
            got["color"] |= kind == 0x85
            got["h264"] |= kind == 0x86
    except (EOFError, OSError):
        got["closed"] = True


threading.Thread(target=receive, daemon=True).start()
lock = threading.Lock()


def send(kind, d=b""):
    with lock:
        s.sendall(struct.pack("<BI", kind, len(d)) + d)


def session(kind, w, h, title):
    send(1, struct.pack("<BHHIBH", kind, w, h, 48000, 2, len(title)) + title)


def video(flags, d):
    send(2, struct.pack("<BI", flags, 0) + zlib.compress(d, 1))


running = True


def pump():
    try:
        while running:
            send(4, struct.pack("<QI", time.monotonic_ns(), 7000))
            send(3, b"\0" * 4 * 960)
            time.sleep(0.02)
    except OSError:
        pass  # diffusion arrêtée par le PC


threading.Thread(target=pump, daemon=True).start()
session(3, 96, 54, b"ReBoy")
video(1, struct.pack("<H", 0x07E0) * 96 * 54)
time.sleep(1.5)
ok("l'interface du téléphone s'affiche (vert)", pixel("diffusion-interface", 640, 400)[1] > 200)
session(0, 240, 160, "Pokémon".encode())
video(3, bytes([250, 20, 20]) * 240 * 160)
video(2, bytes([250 ^ 20, 0, 230 ^ 20]) * 240 * 160)
time.sleep(1)
c = pixel("diffusion-jeu", 640, 400)
ok(f"un jeu le remplace, en différence et en couleurs complètes {c}", c[2] > 200 and c[0] < 60)
# Haute définition : le même faux jeu en vidéo H.264, rouge puis bleu
media = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../test-media/rouge-bleu")
with open(media + ".h264", "rb") as f, open(media + ".txt") as t:
    stream, second = f.read(), int(t.read())
session(2, 48, 32, b"NDS")
for flags, d in (5, stream[:second]), (4, stream[second:]):
    send(2, struct.pack("<BI", flags, 0) + d)
    time.sleep(0.8)
    c = pixel("diffusion-video", 640, 400)
    ok(f"vidéo {c}", c[0 if flags == 5 else 2] > 200 and c[2 if flags == 5 else 0] < 60)
ok("le PC annonce qu'il lit la vidéo", got["h264"])
session(0, 240, 160, "Pokémon".encode())
video(3, bytes([20, 20, 250]) * 240 * 160)
time.sleep(0.4)
ok("le PC accepte les couleurs complètes, répond aux signes de vie", got["color"] and got["pong"] > 10)
subprocess.run(["xdotool", "search", "--onlyvisible", "--name", "ReBoy", "windowfocus"], check=True)
time.sleep(0.3)
subprocess.run(["xdotool", "keydown", "x"], check=True)
time.sleep(0.4)
subprocess.run(["xdotool", "keyup", "x"], check=True)
time.sleep(0.4)
ok(f"le clavier du PC joue sur le téléphone {got['buttons']}", got["buttons"][-2:] == [1 << 4, 0])
ok("en deux octets, comme les anciens téléphones l'attendent", got["size"] == 2)
session(7, 320, 240, b"N64")
video(1, struct.pack("<H", 0x07E0) * 320 * 240)
time.sleep(0.6)
for key, bit in ("i", 16), ("l", 19), ("Up", 20), ("Right", 23), ("e", 12):
    subprocess.run(["xdotool", "keydown", key], check=True)
    time.sleep(0.3)
    subprocess.run(["xdotool", "keyup", key], check=True)
    time.sleep(0.3)
    ok(f"N64, touche {key} du PC {got['buttons'][-2:]}", got["buttons"][-2:] == [1 << bit, 0] and got["size"] == 4)
video(2, b"abc")
time.sleep(0.4)
ok("une image abîmée est redemandée", got["key"] == 1)
subprocess.run(["xdotool", "key", "Escape"], check=True)
time.sleep(1)
running = False
ok("Échap arrête la diffusion", got.get("closed", False))
pixel("diffusion-fin", 5, 5)
print("Tout est bon.")
