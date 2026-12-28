# Site de ReBoy

Page de téléchargement en Next.js : les boutons lancent directement le téléchargement de l'APK et de l'installateur Windows.

```sh
npm install
npm run dev        # http://localhost:3000
npm run build
```

- **Téléchargements** (`lib/releases.ts`) : les boutons pointent vers les versions `dernier-apk` et `reboy-pc`, que le CI remplace à chaque mise à jour de `main`. Les liens ne changent donc jamais. La version, la taille et la date sont relues sur GitHub toutes les 10 minutes ; si GitHub ne répond pas, le site garde la dernière page complète (ou les masque juste après une mise en ligne) et les boutons marchent toujours.
- **Mise en ligne** : sur Vercel, importer le dépôt et choisir `site` comme *Root Directory*. Chaque envoi sur `main` met ensuite le site à jour.
- **Image** (`public/reboy-pc.png`) : vraie capture de ReBoy PC, avec des jeux et des jaquettes inventés pour l'occasion.
