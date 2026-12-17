# ReBoy

Émulateur Android open source pour **Game Boy Color**, **Game Boy Advance** et **Nintendo DS**, en Kotlin et Jetpack Compose. Android 10 minimum.

> État : v1 de l'interface. Les écrans, les réglages, les profils et les sauvegardes fonctionnent avec un **moteur de test** (une mire animée qui réagit aux touches). Les vrais moteurs (mGBA, SameBoy, melonDS) seront branchés ensuite.

## Ce que contient la v1

- **Interface simple** : les catégories GBA, GBC et NDS l'une sous l'autre, avec les jeux en dessous. Toucher = jouer, appui long = fiche du jeu.
- **Mode ReBoy** : interface immersive plein écran, pensée pour la manette. Noir et blanc, fond animé (par défaut le nom REBOY qui se construit cube par cube), menu principal (Start), menu rapide (Select), bibliothèque avec L/R pour changer de console.
- **Écran de jeu** : mise à l'échelle (adapter, étirer, pixels entiers), filtres (net, lissé, LCD), deux écrans NDS avec 4 dispositions et écran tactile, manette tactile, avance rapide, FPS.
- **Menu en jeu** (bouton Menu, Retour, Mode, ou Select + Start) : reprendre, 10 emplacements de sauvegarde rapide avec aperçu, configurer le mode de la console en pleine partie, réglages rapides, capture d'écran, redémarrer, quitter.
- **Paramètres** : général (son, affichage, langue, fond animé, manettes), profils, bibliothèque, sauvegardes, une page par console (touches, image, son, BIOS), réglages par jeu.
- **Profils joueurs** : chaque sauvegarde s'appelle `Nom du jeu - Profil.sav`.
- **Sauvegardes** physiques sur le téléphone, export et import vers un fichier ou Google Drive.
- **BIOS** : libres et intégrés aux moteurs par défaut (jouable dès l'installation), BIOS personnel possible dans les paramètres. Aucun BIOS ni jeu de Nintendo n'est fourni.
- **Langues** : français, anglais, espagnol.

## Compiler

- **Android Studio** : ouvrir le dossier, attendre la synchronisation, puis *Run*.
- **Ligne de commande** : `./gradlew assembleDebug` (Windows : `gradlew.bat assembleDebug`). L'APK est dans `app/build/outputs/apk/debug/`.
- **GitHub** : chaque envoi sur `main` compile l'APK automatiquement (onglet *Actions*, artefact `ReBoy-debug-apk`).

## Organisation du code

```
app/src/main/java/com/reboy/
├── core/        Consoles (Platform), boutons, jeux, profils
├── data/        Réglages, bibliothèque, sauvegardes, BIOS
├── emulator/    Contrat moteur (EmulatorCore), annuaire (CoreRegistry), moteur de test, sortie son
├── input/       Manettes et touches physiques
├── ui/
│   ├── simple/      Interface simple
│   ├── reboy/       Mode ReBoy (immersif)
│   ├── game/        Écran de jeu, manette tactile, menu en jeu
│   ├── settings/    Paramètres
│   ├── onboarding/  Assistant du premier lancement
│   └── components/  Logo, fond animé, lignes de réglages, jaquettes…
└── util/        Langues, utilitaires
```

## Brancher un vrai moteur

1. Ajouter le code du moteur (C/C++) dans le projet avec le NDK et CMake.
2. Écrire une classe Kotlin qui implémente `EmulatorCore` (charger, avancer d'une image, touches, son, sauvegardes).
3. L'enregistrer dans `ReBoyApp.onCreate` : `CoreRegistry.register(Platform.GBA) { MgbaCore() }`.

Les écrans n'ont rien à changer.

## Licence

GPL-3.0. Le code est ouvert : chacun peut le modifier à sa guise. melonDS étant sous GPL-3.0, toute version distribuée de ReBoy doit rester sous cette licence.
