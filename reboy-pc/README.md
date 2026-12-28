# ReBoy PC

Émulateur **GBA, GBC, NDS, RPG Maker** (XP, VX, VX Ace) **et Wii U** pour Windows, écrit en Rust : c'est l'ordinateur qui fait tourner le jeu.

**Télécharger** : [ReBoyPC-Installer.exe](https://github.com/gabimarco23-beep/reboy/releases/tag/reboy-pc) (sans droits administrateur).

- **Mode ReBoy**, comme sur le téléphone : carrousel de cartouches, dock, menu principal (F1 / Start), menu rapide (F2 / Select), fonds animés, image, GIF ou vidéo perso, favoris, jaquettes et profils. Souris, clavier, manette ou téléphone.
- **Jeux** : ajoute un dossier, ReBoy range chaque jeu dans sa console et relit la liste quand tu reviens sur la fenêtre.
- **Image** : filtres (pixels nets, lissé, Anime4K léger, HQ, LCD, CRT) calculés à la taille de l'écran ; 3D de la NDS jusqu'à 8× la définition d'origine.
- **Écrans NDS** : quatre dispositions, inversion, stylet à la souris.
- **Wii U** (moteur Cemu) : jeux `.wua`, `.wux`, `.wud` et dossiers `code` / `content` / `meta`. Télé, GamePad ou les deux à l'écran, tactile à la souris, 3D jusqu'à 3×. Il faut un PC de jeu avec OpenGL 4.5. Les `.wux` et `.wud` demandent les clés lues sur ta console (*Paramètres > Wii U*).
- **Manettes** Xbox, PlayStation, Switch Pro ; touches modifiables dans *Paramètres > Touches*.
- **Sauvegardes** dans `ReBoy` (dossier de l'utilisateur), rangées et nommées comme sur le téléphone : `saves/gba/Jeu - Profil.sav`. Elles sont écrites dès que le jeu les change ; celle d'avant la partie reste en `.sav.bak`.

Wii U : chaque profil a sa propre console (`saves/wiiu/Profil`), avec les sauvegardes de tous ses jeux. Pas de sauvegarde rapide : Cemu ne sait pas en faire. Mises à jour et DLC : utilise un `.wua` qui les contient. Au clavier : flèches = stick gauche, I J K L = stick droit, T F G H = croix, E / R = ZL / ZR, V / B = clics des sticks.

En jeu : Échap = menu, Tab = avance rapide, F5 / F8 = sauvegarde rapide / chargement, F11 = plein écran, F12 = capture.

## Code

| Fichier | Rôle |
|---|---|
| `libretro.rs` | charge les moteurs (`cores/*.dll`) et leur répond |
| `sync.rs` | sauvegardes partagées avec le téléphone (voir `docs/sync-protocol.md`) |
| `pad.rs` | mode ReboyRemote : touches du téléphone, écran du bas NDS ou tout le jeu avec le son |
| `cast.rs`, `bluetooth.rs` | réception d'un jeu qui tourne sur le téléphone |
| `rpgm.rs` | jeux RPG Maker : pack RTP, saisie de texte, vieux scripts Ruby 1.8, sauvegardes de `Game.exe` |
| `session.rs` | partie en cours : rythme, sauvegardes, réglages traduits pour les moteurs |
| `video.rs` | disposition des écrans et filtres OpenGL |
| `audio.rs`, `input.rs` | son, clavier et manettes |
| `app.rs`, `app/home.rs`, `background.rs`, `wallpaper.rs`, `ui.rs` | interface (egui) : paramètres et jeu, mode ReBoy, fonds animés, fonds GIF et vidéo, éléments |
| `library.rs`, `covers.rs`, `saves.rs`, `settings.rs` | jeux, jaquettes, fichiers, réglages |

Les moteurs restent en C/C++ : mGBA, SameBoy, melonDS DS, mkxp-z et Cemu (voir `MOTEURS.txt`).

```sh
scripts/fetch-cores.sh windows target/release/cores   # ou linux
cargo run --release
scripts/smoke-test.sh target/release/reboy captures   # Linux : lance les jeux de test et vérifie leur image
```

## Suite prévue

1. Sauvegardes partagées par Google Drive, quand l'un des deux appareils est éteint.
2. RPG Maker.
