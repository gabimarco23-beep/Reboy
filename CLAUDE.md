# ReBoy : à lire avant de modifier le code

Le propriétaire travaille avec plusieurs outils : Claude et **Antigravity**. Antigravity envoie aussi des commits, parfois directement sur `main`, signés « Gabix Marco » (ceux de Claude sont signés « Claude »).

- Avant de commencer : `git fetch origin main`, puis lire `git log` depuis la dernière entrée ci-dessous. Le code de `main` fait foi, pas les anciennes conversations.
- Ne pas s'appuyer sur la page des releases pour l'historique : chaque compilation remplace la release de sa branche (`dernier-apk` pour `main`). L'historique est dans git.
- La version de l'appli est `0.2.<numéro de compilation GitHub>`.
- Architecture, moteurs et formats de sauvegarde : voir [README.md](README.md).

## Mises à jour faites avec Antigravity

### 18 et 19 décembre 2026 : `60261f8` à `5f5680f` (version 0.2.113)

- **Nintendo 3DS** : moteur Azahar (arm64 seulement), Circle Pad tactile, résolution 1× à 4×, réglages complets, écran du haut sur le PC en mode Cast / Remote.
- **Vulkan pour la 3DS** : `reboy_vulkan.c`, import de pilotes Turnip avec libadrenotools (`GpuDriverManager.kt`).
- **Sauvegardes 3DS** : lues et écrites dans le `sdmc` d'Azahar (`N3dsTitleId.kt`, `SaveManager.kt`), migration des anciens `.sav`, import d'un dossier `sdmc`.
- **RPG Maker** : archive `.mkxpz` au lieu de la copie du dossier, clavier virtuel, boutons ESC, DEL et ENTER déplaçables, script `reboy_text_input.rb` (`RpgMakerFiles.kt`).
- **Dossiers** : explorateur intégré (`FolderPicker.kt`) qui contourne le sélecteur d'Android ; les dossiers sont alors enregistrés en `file://`, les anciens restent en `content://`. Gérer les deux.
- **Interface** : filtre Anime4K, 5 styles de boutons tactiles, bannière de mise à jour sur l'accueil simple, sortie de jeu sans blocage.

### Points à surveiller

- En 3DS, la sauvegarde ne dépend pas du profil : `SaveManager.saveFile` renvoie le même fichier pour tous les joueurs.
- En 3DS, la sauvegarde rapide automatique à la sortie du jeu est désactivée (`GameScreen.kt`).
