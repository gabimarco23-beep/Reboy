# ReBoy PC

Émulateur **GBA, GBC, NDS, 3DS, N64, RPG Maker** (XP, VX, VX Ace) **et Wii U** pour Windows, écrit en Rust : c'est l'ordinateur qui fait tourner le jeu.

**Télécharger** : [ReBoyPC-Installer.exe](https://github.com/gabimarco23-beep/reboy/releases/tag/reboy-pc) (sans droits administrateur).

- **Mode ReBoy**, comme sur le téléphone : carrousel de cartouches, dock, menu principal (F1 / Start), menu rapide (F2 / Select), fonds animés, image, GIF ou vidéo perso, favoris, jaquettes et profils. Souris, clavier, manette ou téléphone.
- **Jeux** : ajoute un dossier, ReBoy range chaque jeu dans sa console et relit la liste quand tu reviens sur la fenêtre.
- **Image** : filtres (pixels nets, lissé, Anime4K léger, HQ, LCD, CRT) calculés à la taille de l'écran ; 3D de la NDS et de la 3DS jusqu'à 8×, de la N64 jusqu'à 6× la définition d'origine.
- **Écrans NDS et 3DS** : quatre dispositions, inversion, stylet à la souris.
- **3DS** (moteur Azahar) : jeux déchiffrés `.3ds`, `.cci`, `.cxi`, `.3dsx` et leurs versions compressées `.z3ds`, `.zcci`, `.zcxi`. Demande une carte graphique avec OpenGL 4.3 ; sans elle, le jeu tourne au ralenti. Le moteur range lui-même les sauvegardes dans `saves/3ds/Azahar/sdmc`, communes à tous les profils ; la fiche d'un jeu reprend celles d'Azahar, de Citra ou du téléphone. Il ne sait pas afficher le clavier de la console : il répond le nom du joueur, choisi dans les réglages 3DS.
- **N64** (moteur Mupen64Plus-Next) : jeux `.z64`, `.n64` et `.v64`. Au clavier : flèches = stick, I J K L = boutons C, E = Z, T F G H = croix. À la manette : stick gauche = stick, stick droit = boutons C, gâchette gauche = Z.
- **Wii U** (moteur Cemu) : jeux `.wua`, `.wux`, `.wud` et dossiers `code` / `content` / `meta`. Télé, GamePad ou les deux à l'écran, tactile à la souris, 3D jusqu'à 3×. Il faut un PC de jeu avec OpenGL 4.5. Les `.wux` et `.wud` demandent les clés lues sur ta console (*Paramètres > Wii U*).
- **Touches** : *Paramètres > Touches*, ou *Échap > Touches* pendant le jeu. Sur 3DS : ZL et ZR sur E et V ou les gâchettes, stick C sur I, J, K, L ou le stick droit. Sur Wii U, le GamePad est dessiné avec toutes ses touches ; F6 passe de la télé au GamePad.
- **Téléphone** : manette complète, écran tactile et clavier avec le mode ReboyRemote. Sur Wii U, il devient le GamePad : son écran tactile sur le téléphone, la télé sur le PC ; toucher deux fois un stick en gardant le doigt posé le clique, et le clavier s'ouvre quand le jeu attend un texte.
- **Manettes** Xbox, PlayStation, Switch Pro ; touches modifiables dans *Paramètres > Touches*.
- **Sauvegardes** dans `ReBoy` (dossier de l'utilisateur), rangées et nommées comme sur le téléphone : `saves/gba/Jeu - Profil.sav`. Elles sont écrites dès que le jeu les change ; celle d'avant la partie reste en `.sav.bak`.

Wii U : chaque profil a sa propre console (`saves/wiiu/Profil`), avec les sauvegardes de tous ses jeux. Pas de sauvegarde rapide : Cemu ne sait pas en faire. Mises à jour et DLC : utilise un `.wua` qui les contient. Au clavier : flèches = stick gauche, I J K L = stick droit, T F G H = croix, E / R = ZL / ZR, V / B = clics des sticks.

En jeu : Échap = menu, Tab = avance rapide, F5 / F8 = sauvegarde rapide / chargement, F11 = plein écran, F12 = capture. La vitesse du jeu (50 à 200 %, son compris) se règle par console, dans Échap puis Réglages ; pas pour la Wii U, que Cemu cadence lui-même.

Mesurer la fluidité d'un jeu : `REBOY_BENCH=1 reboy --shot <jeu> <image.png> 9000` appuie sur A de temps en temps et écrit, par tranche de 30 secondes, le temps entre deux images et le temps passé dans le moteur, puis chaque arrêt avec la part des shaders. `REBOY_BENCH=<fichier>` suit un scénario de touches (voir `bench.rs`).

## Code

| Fichier | Rôle |
|---|---|
| `libretro.rs` | charge les moteurs (`cores/*.dll`) et leur répond |
| `sync.rs` | sauvegardes partagées avec le téléphone (voir `docs/sync-protocol.md`) |
| `pad.rs` | mode ReboyRemote : touches du téléphone, sticks, clavier, écran du bas (NDS, 3DS) ou tout le jeu avec le son |
| `n3ds.rs` | jeux 3DS : dossier des sauvegardes, reprise d'une carte SD, nom du joueur, messages d'Azahar |
| `shaders.rs`, `gl_worker.rs` | effets graphiques 3DS préparés sur un autre fil, gardés dans `cache/shaders-3ds` |
| `readahead.rs` | lecture du jeu 3DS à l'avance pendant la partie, pour les disques durs |
| `cast.rs`, `bluetooth.rs` | réception d'un jeu qui tourne sur le téléphone |
| `rpgm.rs` | jeux RPG Maker : pack RTP, saisie de texte, vieux scripts Ruby 1.8, sauvegardes de `Game.exe` |
| `session.rs` | partie en cours : rythme, sauvegardes, réglages traduits pour les moteurs |
| `video.rs` | disposition des écrans et filtres OpenGL |
| `audio.rs`, `input.rs` | son, clavier et manettes |
| `app.rs`, `app/home.rs`, `background.rs`, `wallpaper.rs`, `ui.rs` | interface (egui) : paramètres et jeu, mode ReBoy, fonds animés, fonds GIF et vidéo, éléments |
| `library.rs`, `covers.rs`, `saves.rs`, `settings.rs` | jeux, jaquettes, fichiers, réglages |

Les moteurs restent en C/C++ : mGBA, SameBoy, melonDS DS, Azahar, Mupen64Plus-Next, mkxp-z et Cemu (voir `MOTEURS.txt`).

```sh
scripts/fetch-cores.sh windows target/release/cores   # ou linux
cargo run --release
scripts/smoke-test.sh target/release/reboy captures   # Linux : lance les jeux de test et vérifie leur image
```

## Suite prévue

1. Sauvegardes partagées par Google Drive, quand l'un des deux appareils est éteint.
2. RPG Maker.
