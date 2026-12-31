# Protocole ReBoy Remote (version 1)

Le jeu tourne sur le téléphone. Le téléphone envoie au PC l'image et le son ; le PC les affiche et renvoie
les touches de son clavier et de sa manette. Le PC est ReBoy PC (`reboy-pc/src/cast.rs`, option « Recevoir les
jeux de mon téléphone ») ou l'ancien logiciel `remote-pc`.

| Console | Sur le PC | Sur le téléphone |
|---|---|---|
| GBA, GBC | tout l'écran du jeu | la manette tactile |
| NDS | l'écran du haut (256 × 192) | l'écran tactile du bas + les touches |

## Liaisons

| Liaison | Comment | Côté téléphone |
|---|---|---|
| Wi-Fi | même réseau ; découverte automatique | TCP vers l'IP du PC, port 47700 |
| Câble USB, partage de connexion | « Partage de connexion USB » activé sur le téléphone : un vrai réseau filaire, la découverte marche pareil | TCP vers l'IP du PC sur l'interface `rndis`/`usb`/`ncm` |
| Câble USB, adb | débogage USB activé et `adb` trouvé par le PC, qui lance `adb reverse tcp:47700 tcp:47700` toutes les 3 s | TCP vers `127.0.0.1:47700` |
| Bluetooth | PC jumelé ; le PC annonce un service RFCOMM (Windows) | RFCOMM vers l'UUID `7f3c2a10-5b8e-4d6a-9c1f-2e4b6d8a0c13` |

Le Bluetooth a un débit faible : le téléphone envoie alors un son mono 24 kHz, et l'image saute des
trames quand la liaison n'arrive pas à suivre (seule la dernière image est envoyée, jamais de file d'attente).

## Découverte (UDP 47701)

Le téléphone diffuse `RBRM?` sur chaque réseau. Le PC répond `RBRM!` + port TCP (u16) + nom du PC (UTF-8).

## Flux

Tous les nombres sont en petit-boutiste. Accueil : le téléphone envoie `RBRM` + version (u8 = 1) ;
le PC répond `RBRM` + version + longueur du nom (u8) + nom.

Ensuite, des messages : type (u8), longueur (u32), contenu.

| Type | Sens | Contenu |
|---|---|---|
| `0x01` SESSION | tél → PC | console (u8 : 0 GBA, 1 GBC, 2 NDS, 3 interface de ReBoy, 4 RPG Maker, 7 N64), largeur (u16), hauteur (u16), fréquence du son (u32), canaux (u8), longueur du titre (u16), titre |
| `0x02` VIDEO | tél → PC | drapeaux (u8, bit 0 = image complète, bit 1 = RVB 24 bits, bit 2 = H.264), numéro (u32), données zlib, ou H.264 si bit 2 |
| `0x03` AUDIO | tél → PC | échantillons i16 entrelacés |
| `0x04` PING | tél → PC | horloge du téléphone (u64, ns), dernier aller-retour mesuré (u32, µs) |
| `0x05` END | tél → PC | fin de partie ou arrêt du mode Remote |
| `0x81` BUTTONS | PC → tél | touches du clavier du PC (u16, bits dans l'ordre : haut, bas, gauche, droite, A, B, X, Y, L, R, Start, Select, ZL, ZR). N64 : u32, avec en plus à partir du bit 16 : C haut, bas, gauche, droite, puis stick haut, bas, gauche, droite |
| `0x82` KEYFRAME | PC → tél | demande une image complète (image perdue ou abîmée) |
| `0x84` PONG | PC → tél | les 8 premiers octets du PING |
| `0x85` FULL_COLOR | PC → tél | envoyé par ReBoy PC à la connexion : il accepte le RVB 24 bits, et pendant la diffusion de toute l'interface l'image du jeu seule, à sa définition d'origine (un nouveau SESSION l'annonce) |
| `0x86` PLAYS_H264 | PC → tél | envoyé par ReBoy PC à la connexion : il lit la vidéo H.264 |

### Image

Pixels RGB565 (2 octets, petit-boutiste), ligne par ligne. Une image complète est envoyée telle
quelle ; les autres sont la différence (XOR octet par octet) avec l'image précédente, ce qui donne
surtout des zéros que zlib (niveau 1) compresse très bien. Une image complète part au début, toutes
les 300 images, et à la demande du PC.

### Vidéo H.264

Si le PC a envoyé PLAYS_H264, un jeu calculé au-dessus de la définition de sa console part en vidéo, encodée par la
puce du téléphone (`VideoEncoder.kt`) : l'image garde ainsi sa haute définition et ses packs de textures, avec moins de
données que les pixels. En Bluetooth, toutes les images partent ainsi, à 30 par seconde et 1 Mbit/s au plus.

Un message par image (Annexe B, sans image B) ; une image complète porte aussi SPS et PPS. Couleurs : BT.601, plage
réduite. SESSION annonce la taille de la vidéo. Le débit baisse quand les PONG tardent, puis remonte.
