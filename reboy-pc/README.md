# ReBoy PC

Émulateur **GBA, GBC, NDS et RPG Maker** (XP, VX, VX Ace) pour Windows, écrit en Rust : c'est l'ordinateur qui fait tourner le jeu.

**Télécharger** : [ReBoyPC-Installer.exe](https://github.com/gabimarco23-beep/reboy/releases/tag/reboy-pc) (sans droits administrateur).

- **Mode ReBoy**, comme sur le téléphone : carrousel de cartouches, dock, menu principal (F1 / Start), menu rapide (F2 / Select), fonds animés, image, GIF ou vidéo perso, favoris, jaquettes et profils. Souris, clavier, manette ou téléphone.
- **Jeux** : ajoute un dossier, ReBoy range chaque jeu dans sa console et relit la liste quand tu reviens sur la fenêtre.
- **Image** : filtres (pixels nets, lissé, Anime4K léger, HQ, LCD, CRT) calculés à la taille de l'écran ; 3D de la NDS jusqu'à 8× la définition d'origine.
- **Écrans NDS** : quatre dispositions, inversion, stylet à la souris.
- **Manettes** Xbox, PlayStation, Switch Pro ; touches modifiables dans *Paramètres > Touches*.
- **Sauvegardes** dans `ReBoy` (dossier de l'utilisateur), rangées et nommées comme sur le téléphone : `saves/gba/Jeu - Profil.sav`. Elles sont écrites dès que le jeu les change ; celle d'avant la partie reste en `.sav.bak`.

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

Les moteurs restent en C/C++ : mGBA, SameBoy, melonDS DS et mkxp-z (voir `MOTEURS.txt`).

```sh
scripts/fetch-cores.sh windows target/release/cores   # ou linux
cargo run --release
scripts/smoke-test.sh target/release/reboy captures   # Linux : lance les jeux de test et vérifie leur image
```

## Suite prévue

1. Sauvegardes partagées par Google Drive, quand l'un des deux appareils est éteint.
2. RPG Maker.
