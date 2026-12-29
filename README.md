# ReBoy

Émulateur Android open source pour **Game Boy Color**, **Game Boy Advance**, **Nintendo DS**, **3DS** et **Nintendo 64**, en Kotlin et Jetpack Compose. Android 10 minimum.

> État : v0.2. Les vrais moteurs sont branchés : **mGBA** (GBA), **SameBoy** (GBC, mGBA en secours) et **melonDS** (NDS), avec leurs BIOS libres intégrés. Si un moteur manque dans l'APK, un moteur de test (mire animée) prend le relais.

## Ce que contient la v1

- **Interface simple** : les catégories GBA, GBC et NDS l'une sous l'autre, avec les jeux en dessous. Toucher = jouer, appui long = fiche du jeu.
- **Mode ReBoy** : interface immersive plein écran, pensée pour la manette. Noir et blanc, fond animé (par défaut le nom REBOY qui se construit cube par cube), menu principal (Start), menu rapide (Select), bibliothèque avec L/R pour changer de console.
- **Écran de jeu** : affichage OpenGL, mise à l'échelle (adapter, étirer, pixels entiers), filtres graphiques (net, lissé, lissage HQ, écran LCD, télé CRT), correction des couleurs et anti-scintillement GBA/GBC, langue et région NDS, deux écrans NDS avec 4 dispositions et écran tactile, manette tactile (avec le stick C de la New 3DS ; sur N64 : le stick, la croix, Z et les quatre boutons C), avance rapide, vitesse du jeu de 50 à 200 % (par console ou par jeu, le son suit sans changer de hauteur), FPS.
- **Mode fluidité** (bouton *FPS* en jeu) : 30, 60, 90 ou 120 images par seconde pour tous les jeux. ReBoy ne les accélère pas : il repère ce qui a bougé entre deux images du jeu et dessine les positions intermédiaires. Le jeu s'affiche alors avec une image de retard (environ 20 ms pour un jeu à 60 FPS, 40 ms à 30 FPS).
- **Menu en jeu** (bouton Menu, Retour, Mode, ou Select + Start) : reprendre, 10 emplacements de sauvegarde rapide avec aperçu, configurer le mode de la console en pleine partie, réglages rapides, capture d'écran, redémarrer, quitter.
- **Paramètres** : général (son, affichage, langue, fond animé, manettes), profils, bibliothèque, sauvegardes, une page par console (touches, image, son, BIOS), réglages par jeu.
- **Sauvegardes partagées avec ReBoy PC** : *Paramètres > Sauvegardes > Associer un PC*. Les sauvegardes GBA, GBC, NDS, N64 et RPG Maker passent d'un appareil à l'autre sur le même Wi-Fi ; si une partie a avancé des deux côtés, ReBoy demande laquelle garder et met l'autre de côté.
- **Profils joueurs** : chaque sauvegarde s'appelle `Nom du jeu - Profil.sav`.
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
| N64 | Mupen64Plus-Next (GLideN64) | GPL-2.0 | https://github.com/libretro/mupen64plus-libretro-nx |
| RPG Maker XP/VX/VX Ace | mkxp-z | GPL-2.0 | https://github.com/mkxp-z/mkxp-z |

**N64** : jeux `.z64`, `.n64` et `.v64`. La 3D se règle de 1× à 4× la définition d'origine (2× au départ), au prochain lancement du jeu. Avec une manette branchée, le stick gauche est celui de la console, le stick droit fait les boutons C et la gâchette gauche est Z.

**Fan games RPG Maker** (Pokémon Essentials : Solar Eclipse, Insurgence…) : ajoute dans la catégorie « RPG Maker » le dossier qui contient tes jeux. Chaque dossier avec un `Game.ini` devient un jeu (le `.exe` ne sert pas). Au premier lancement, le jeu est recopié une fois dans `Android/data/com.reboy.emulator/files/rpgmaker/` car mkxp-z lit de vrais fichiers ; les sauvegardes vont dans `saves/rpgm/<jeu - profil>/`. mkxp-z dessine en OpenGL ES : le frontal crée un contexte EGL hors écran et relit l'image.

Les réglages de ReBoy (BIOS, correction des couleurs, anti-scintillement, langue NDS…) sont traduits en options du cœur dans `LibretroCore.kt`. L'image est affichée par `GameRenderer.kt` (OpenGL ES 2) qui applique les filtres graphiques.

Le mode fluidité tient dans `FrameTimeline.kt` (rythme), `MotionInterpolator.kt` et `MotionShaders.kt` (recherche des mouvements, OpenGL ES 3) et `FramePacer.kt` (fréquence de l'écran). Tests : `node scripts/fluidity-test/test.mjs` (qualité des images, avec Playwright) et `scripts/fluidity-test/timeline.sh` (régularité, avec kotlinc).

Pour ajouter un moteur : l'ajouter à `scripts/fetch-cores.sh` et à la liste de `CoreRegistry`.

## Licence

GPL-3.0. Le code est ouvert : chacun peut le modifier à sa guise. melonDS étant sous GPL-3.0, toute version distribuée de ReBoy doit rester sous cette licence.

## ReBoy PC

Le dossier [`reboy-pc/`](reboy-pc/README.md) contient l'émulateur pour ordinateur, en Rust : ici, c'est le PC qui fait tourner les jeux.

## Site de téléchargement

Le dossier [`site/`](site/README.md) contient le site (Next.js) d'où l'on télécharge ReBoy pour Android et Windows en un clic.

## Mode ReboyRemote (manette de ReBoy PC)

*Paramètres > Mode ReboyRemote* : ReBoy PC fait tourner le jeu, le téléphone devient une manette personnalisable et, pour la NDS, l'écran tactile du bas. Marche en Wi-Fi ou avec le partage de connexion USB, une fois le PC associé.

## Ancien mode ReBoy Remote (le téléphone diffuse sur le PC)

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
