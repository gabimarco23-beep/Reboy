# ReBoy

Émulateur Android open source pour **Game Boy Color**, **Game Boy Advance**, **Nintendo DS**, **Nintendo 3DS** et fan games **RPG Maker**, en Kotlin et Jetpack Compose. Android 10 minimum.

> État : v0.2. Les vrais moteurs sont branchés : **mGBA** (GBA), **SameBoy** (GBC, mGBA en secours) et **melonDS** (NDS), avec leurs BIOS libres intégrés, plus **Azahar** (3DS, téléphones arm64 uniquement) et **mkxp-z** (RPG Maker). Si un moteur manque dans l'APK, un moteur de test (mire animée) prend le relais.

## Ce que contient la v1

- **Interface simple** : les catégories GBA, GBC, NDS, 3DS et RPG Maker l'une sous l'autre, avec les jeux en dessous. Toucher = jouer, appui long = fiche du jeu.
- **Mode ReBoy** : interface immersive plein écran, pensée pour la manette. Noir et blanc, fond animé (par défaut le nom REBOY qui se construit cube par cube), menu principal (Start), menu rapide (Select), bibliothèque avec L/R pour changer de console.
- **Écran de jeu** : affichage OpenGL, mise à l'échelle (adapter, étirer, pixels entiers), filtres graphiques (net, lissé, lissage HQ, Anime4K, écran LCD, télé CRT), correction des couleurs et anti-scintillement GBA/GBC, langue et région NDS, deux écrans NDS avec 4 dispositions et écran tactile, manette tactile, avance rapide, FPS.
- **Menu en jeu** (bouton Menu, Retour, Mode, ou Select + Start) : reprendre, 10 emplacements de sauvegarde rapide avec aperçu, configurer le mode de la console en pleine partie, réglages rapides, capture d'écran, redémarrer, quitter.
- **Paramètres** : général (son, affichage, langue, fond animé, manettes), profils, bibliothèque, sauvegardes, une page par console (touches, image, son, BIOS), réglages par jeu.
- **Profils joueurs** : chaque sauvegarde s'appelle `Nom du jeu - Profil.sav` (sauf en 3DS, où la sauvegarde est commune à tous les profils, voir plus bas).
- **Sauvegardes** physiques sur le téléphone, export et import vers un fichier ou Google Drive.
- **BIOS** : libres et intégrés aux moteurs par défaut (jouable dès l'installation), BIOS personnel possible dans les paramètres. Aucun BIOS ni jeu de Nintendo n'est fourni.
- **Langues** : français, anglais, espagnol.

## Compiler

- **Android Studio** : ouvrir le dossier, attendre la synchronisation, puis *Run*.
- **Ligne de commande** : `./gradlew assembleDebug` (Windows : `gradlew.bat assembleDebug`). L'APK est dans `app/build/outputs/apk/debug/`.
- **Moteurs** : avant de compiler, lancer `scripts/fetch-cores.sh` (Linux, macOS ou Git Bash sous Windows). Il télécharge les cœurs libretro déjà compilés pour Android dans `app/src/main/jniLibs/`. Sans eux, l'APK fonctionne avec le moteur de test.
- **GitHub** : chaque envoi compile l'APK automatiquement, moteurs compris (onglet *Actions*, artefact `ReBoy-debug-apk`).

## Mises à jour intégrées

L'appli vérifie au démarrage, puis toutes les 6 h, si une nouvelle version a été publiée sur GitHub (la release `dernier-apk`, ou celle de la branche d'où vient l'APK). Si oui : notification, puis fenêtre *Mise à jour disponible* qui télécharge l'APK et ouvre l'installateur d'Android. La nouvelle version s'installe **par-dessus** : rien n'est désinstallé, les jeux, sauvegardes et réglages restent. Réglages dans *Paramètres > À propos > Mises à jour*.

Pour que ça marche, chaque APK doit avoir **la même signature**. Le CI signe avec la clé stockée dans les secrets du dépôt (*Settings > Secrets and variables > Actions*) :

- `REBOY_KEYSTORE_B64` : le fichier `reboy.keystore` encodé en base64 (alias `reboy`) ;
- `REBOY_KEYSTORE_PASSWORD` : son mot de passe ;
- `REBOY_UPDATE_TOKEN` (seulement si le dépôt est privé) : jeton GitHub en lecture seule (*fine-grained*, ce dépôt uniquement, permission *Contents : Read*), pour que l'appli puisse lire les releases.

Ne perdez pas la clé : avec une autre clé, il faudrait désinstaller l'appli une fois.

## Organisation du code

```
app/src/main/java/com/reboy/
├── core/        Consoles (Platform), boutons, jeux, profils
├── data/        Réglages, bibliothèque, sauvegardes, BIOS
├── emulator/    Contrat moteur (EmulatorCore), moteurs libretro (LibretroCore), boucle de jeu, annuaire, son
├── input/       Manettes et touches physiques
├── update/      Mises à jour intégrées (GitHub, notification, installation)
├── ui/
│   ├── simple/      Interface simple
│   ├── reboy/       Mode ReBoy (immersif)
│   ├── game/        Écran de jeu, manette tactile, menu en jeu
│   ├── settings/    Paramètres
│   ├── onboarding/  Assistant du premier lancement
│   └── components/  Logo, fond animé, lignes de réglages, jaquettes…
└── util/        Langues, utilitaires
app/src/main/cpp/  Frontal libretro en C (JNI) : charge les cœurs, image, son, touches, sauvegardes
scripts/           fetch-cores.sh : téléchargement des moteurs
```

## Les moteurs

ReBoy embarque des cœurs **libretro** (le format commun des émulateurs de RetroArch) et les pilote avec son propre petit frontal en C (`app/src/main/cpp/reboy_libretro.c`) :

| Console | Moteur | Licence | Code source |
|---|---|---|---|
| GBA | mGBA | MPL-2.0 | https://github.com/libretro/mgba |
| GBC | SameBoy (sinon mGBA) | MIT | https://github.com/libretro/SameBoy |
| NDS | melonDS DS (sinon melonDS) | GPL-3.0 | https://github.com/JesseTG/melonds-ds |
| 3DS (arm64-v8a) | Azahar | GPL-2.0 | https://github.com/azahar-emu/azahar |
| RPG Maker XP/VX/VX Ace | mkxp-z | GPL-2.0 | https://github.com/mkxp-z/mkxp-z |

**Fan games RPG Maker** (Pokémon Essentials : Solar Eclipse, Insurgence…) : ajoute dans la catégorie « RPG Maker » le dossier qui contient tes jeux. Chaque dossier avec un `Game.ini` devient un jeu (le `.exe` ne sert pas). Au premier lancement, le jeu est emballé une fois dans une archive `.mkxpz` non compressée, dans le stockage interne de l'appli (`files/rpgmaker/`) : mkxp-z lit son index d'un coup au lieu de parcourir des milliers de fichiers. les sauvegardes vont dans `saves/rpgm/<jeu - profil>/`. mkxp-z dessine en OpenGL ES : le frontal crée un contexte EGL hors écran et relit l'image.

**Saisie de texte RPG Maker** : le cœur libretro laisse `Input.gets` vide. `RpgMakerFiles.kt` ajoute donc à l'archive un script Ruby (`reboy_text_input.rb`, déclaré dans `mkxp.json`) qui relie le clavier virtuel et les boutons ESC, DEL et ENTER au jeu. Après une modification de ce script, augmenter `CACHE_VERSION` pour que les archives soient refaites.

**Nintendo 3DS** : Azahar dessine en OpenGL ES (par défaut), en Vulkan (`reboy_vulkan.c`) ou en logiciel, de 1× à 4×. Avec Vulkan, un pilote Mesa Turnip (`.zip`) peut être importé grâce à libadrenotools, téléchargé par `fetch-cores.sh`. Les sauvegardes sont dans `saves/3ds/Azahar/sdmc/…/title/00040000/<id du jeu>/data/00000001/` ; un dossier `sdmc` d'Azahar peut être importé depuis les paramètres 3DS.

Les réglages de ReBoy (BIOS, correction des couleurs, anti-scintillement, langue NDS…) sont traduits en options du cœur dans `LibretroCore.kt`. L'image est affichée par `GameRenderer.kt` (OpenGL ES 2) qui applique les filtres graphiques.

Pour ajouter un moteur : l'ajouter à `scripts/fetch-cores.sh` et à la liste de `CoreRegistry`.

## Licence

GPL-3.0. Le code est ouvert : chacun peut le modifier à sa guise. melonDS étant sous GPL-3.0, toute version distribuée de ReBoy doit rester sous cette licence.

## Mode ReBoy Remote (écran sur le PC)

Le jeu continue de tourner sur le téléphone, mais son image et son son s'affichent sur le PC :

- **GBA / GBC** : tout l'écran sur le PC, le téléphone devient la manette ;
- **NDS** : l'écran du haut sur le PC, l'écran tactile du bas reste sur le téléphone.

Sur le PC, télécharge **ReBoy Remote** ([téléchargement](https://github.com/gabimarco23-beep/reboy/releases/tag/reboy-remote-pc), code dans `remote-pc/`, en Rust) et lance-le une fois : sous Windows, il s'installe tout seul et apparaît ensuite dans le menu Démarrer et sur le Bureau sous le nom « ReBoy Remote ».
Sur le téléphone : menu en jeu > **ReBoy Remote**, puis choisis le PC :

- **Wi-Fi** : PC et téléphone sur le même réseau, le PC apparaît tout seul ;
- **câble USB** : active le *partage de connexion USB* du téléphone (le PC apparaît comme en Wi-Fi), ou utilise adb (débogage USB) ;
- **Bluetooth** : jumelle d'abord le PC (Windows), puis choisis-le dans la liste.

Le mode reste actif d'une partie à l'autre jusqu'à « Arrêter le mode Remote ». Le clavier du PC
peut aussi jouer (flèches, X = A, Z/W = B, S = X, A/Q = Y, D = L, C = R, Entrée = Start, Retour = Select).
Détails techniques : [docs/remote-protocol.md](docs/remote-protocol.md).
