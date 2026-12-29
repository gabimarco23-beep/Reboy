# Sauvegardes partagées entre ReBoy (Android) et ReBoy PC

Code : `app/src/main/java/com/reboy/sync/` et `reboy-pc/src/sync.rs`.
Test des deux côtés ensemble : `reboy-pc/scripts/sync-test.sh`.

## Règles

- Sont partagées les sauvegardes de cartouche GBA, GBC, NDS et N64, `saves/<gba|gbc|nds|n64>/« Jeu - Profil.sav »`, et
  celles des jeux RPG Maker (voir plus bas).
  Celles des jeux 3DS ne le sont pas : elles tiennent dans la carte SD virtuelle d'Azahar, qui se copie en entier
  (fiche d'un jeu 3DS sur le PC).
  Les sauvegardes rapides non plus : elles dépendent de la version exacte du moteur.
- Celles de la N64 ne partent que si la liste du PC porte `"n64": true` : un ReBoy PC plus ancien les refuserait.
- Le téléphone retient, pour chaque sauvegarde, l'empreinte de la dernière version commune :
  - un seul côté a changé : sa version est copiée sur l'autre, l'ancienne devient `.sav.bak` ;
  - les deux ont changé : le joueur choisit, l'autre version part dans `conflits/<console>/` de l'appareil où elle était.
- Une cartouche vierge (que des 0 ou que des FF) ne remplace jamais une vraie sauvegarde.
- Un effacement n'est jamais transmis : la sauvegarde revient de l'autre appareil.
- La sauvegarde d'un jeu ouvert n'est jamais remplacée. Elle suit quand le jeu est fermé.
- L'envoi donne la version que le téléphone croit remplacer (`base`). Si le PC en a une autre, il refuse.

Le téléphone lance l'échange à l'ouverture de l'appli, avant et après chaque partie, à la mise en pause,
puis toutes les 20 secondes tant que l'appli est affichée hors d'un jeu.

## RPG Maker

Un jeu écrit plusieurs fichiers dans `saves/rpgm/« Jeu - Profil »/mkxp-z/Saves/<titre>/`. Ils sont partagés ensemble,
comme un seul fichier nommé `rpgm/« Jeu - Profil.sav »` dans les échanges. Code : `RpgSaves.kt` et `rpgsave.rs`.

- Contenu : `RBRP1`, puis pour chaque fichier, dans l'ordre des octets de son nom : taille du nom (u16), nom
  (`<titre>/Game.rxdata`, en UTF-8), taille (u32), données. Seuls `.rxdata`, `.rvdata` et `.rvdata2` y sont, 16 Mo au plus.
- Le nom du dossier du jeu doit être le même sur les deux appareils : c'est lui qui donne « Jeu ».
- À l'arrivée, un fichier remplacé ou absent de la nouvelle version devient `.bak`. Après un conflit, l'autre version
  part dans le dossier `conflits/rpgm/« Jeu - Profil (PC, date) »/`.
- Le PC annonce qu'il sait le faire par `"rpgm": true` dans la réponse à `list`. Sinon, le téléphone n'envoie que les cartouches.

## Réseau

Port **47702**, en UDP pour la recherche et en TCP pour l'échange. ReBoy PC n'écoute que si un téléphone est
associé ou qu'une association est en cours. Les entiers sont en petit-boutiste.

Recherche : le téléphone diffuse `RBSY?`, le PC répond `RBSY!`, port (u16), identifiant du PC (16 octets), nom.

### Association : `RBS1`, `1`

1. Téléphone : clé publique P-256 non compressée (65), identifiant (16), taille du nom (u8), nom.
2. PC : `0`, clé publique (65), identifiant (16), taille du nom (u8), nom ; ou `1` si aucun code n'est affiché.
3. `S = HMAC(ECDH, "reboy-pair" + SHA-256(messages 1 et 2))`, sans l'en-tête ni l'état.
4. Téléphone : `HMAC(S, "phone" + code)`. PC : `0` et `HMAC(S, "pc" + code)`, ou `2` si le code est faux.
5. Clé gardée des deux côtés : `HMAC(S, "key")`.

Le code a 6 chiffres, sert une fois, dure 5 minutes et disparaît après 5 erreurs. Quelqu'un qui écoute le réseau
ne peut pas en tirer la clé. Limite connue : un pirate déjà placé entre les deux appareils au moment précis de
l'association pourrait retrouver le code par essais. Associer sur un réseau de confiance.

### Échange : `RBS1`, `2`

Téléphone : identifiant (16), hasard (16). PC : `0`, hasard (16), ou `3` si le téléphone n'est pas associé.
Clés : `HMAC(clé, "c2s" + hasard du téléphone + hasard du PC)` et de même avec `"s2c"`.

Chaque message : taille (u32), puis AES-256-GCM de : taille du JSON (u32), JSON, contenu. Le numéro du message
(u64, puis 4 octets nuls) sert de nonce dans chaque sens.

| Demande | Réponse |
| --- | --- |
| `{"op":"list"}` | `{"files":[{"path","hash","mtime","blank"}],"rpgm","n64","running"}` |
| `{"op":"get","path"}` | `{"hash","mtime"}` + contenu |
| `{"op":"put","path","hash","base","mtime","aside"?}` + contenu | `{"ok":true}` |

`hash` est un SHA-256 en hexadécimal, `base` est vide si le PC n'a pas cette sauvegarde, `aside` est la date à
mettre dans le nom de la version mise de côté. Erreurs : `{"error":"busy"}` (jeu ouvert), `changed`, `damaged`, `path`.

## Mode ReboyRemote : `RBS1`, `3`

Même association, même ouverture et même chiffrement que l'échange, puis des messages dans les deux sens sans
attendre de réponse. Code : `pad/PadLink.kt` et `reboy-pc/src/pad.rs`. Test : `reboy-pc/scripts/pad-test.sh`.

| Téléphone vers PC | Contenu |
| --- | --- |
| `1` touches | u16 : tous les boutons enfoncés, un bit par numéro libretro (ZL et ZR : 12 et 13 ; clics des sticks : 14 et 15). N64 : Z est ZL, et les boutons C haut, bas, gauche, droite sont X (9), ZR (13), Y (1) et R3 (15), qu'elle n'a pas |
| `2` écran tactile | appuyé (u8), x et y (u16, de 0 à 65535 sur l'écran du bas) |
| `3` image reçue | |
| `4` commande | `1` menu, `2` avance rapide, `3` télé ou GamePad (seulement si la console est la Wii U) |
| `5` signe de vie | u32 renvoyé tel quel, chaque seconde |
| `6` mode | `1` tout le jeu sur le téléphone, `0` seulement l'écran du bas ; seulement si le PC l'annonce |
| `7` sticks | gauche x, y, droit x, y (i8, de -127 à 127, y vers le bas) ; seulement si le PC l'annonce |
| `8` texte | tapé sur le téléphone, en UTF-8 ; U+0008 efface, U+000A valide ; seulement si le PC l'annonce |

| PC vers téléphone | Contenu |
| --- | --- |
| `1` état | console (0 aucune, 1 GBA, 2 GBC, 3 NDS, 4 RPG Maker, 5 3DS, 6 Wii U, 7 N64), bits : 1 menu ouvert, 2 avance rapide, 4 « je sais envoyer tout le jeu », 8 « je comprends les messages 7 et 8 », 16 « le jeu attend un texte », puis nom du jeu |
| `2` image | drapeaux (u8 : 1 différence, 2 jeu entier, 4 fenêtre de ReBoy, 8 JPEG ; ni 2 ni 4 = écran du bas, ou celui du GamePad de la Wii U), largeur et hauteur (u16), RVB compressé par zlib, en XOR avec l'image d'avant si différence |
| `3` signe de vie | le u32 reçu |
| `4` son | stéréo 16 bits, 48 kHz, en mode « tout le jeu » |

L'écran est envoyé sans perte, en 512 × 384 si la 3D est calculée en 2× ou plus, sinon en 256 × 192 (3DS : 640 × 480 ou 320 × 240). Deux images
au plus sont en route. Si les accusés tardent (45 ms), le PC repasse en 256 × 192 pendant 15 secondes. Sans nouvelles
pendant 4 secondes, le PC relâche toutes les touches et réaffiche les deux écrans.
