# Site d'AethN

AethN conçoit ReBoy et ReBoy Zero.

Page de téléchargement en Next.js : les boutons lancent directement le téléchargement de l'APK et de l'installateur Windows.

```sh
npm install
npm run dev        # http://localhost:3000
npm run build
```

- **Téléchargements** (`lib/releases.ts`) : les boutons pointent vers les versions `dernier-apk` et `reboy-pc`, que le CI remplace à chaque mise à jour de `main`. Les liens ne changent donc jamais. La version, la taille et la date sont relues sur GitHub toutes les 10 minutes ; si GitHub ne répond pas, le site garde la dernière page complète (ou les masque juste après une mise en ligne) et les boutons marchent toujours.
- **ReBoy Zero** (`lib/zero.ts`, `app/api/zero`) : son dépôt est privé. Les fichiers viennent de sa release `zero`, une fois le code de la communauté vérifié. Dans Vercel, régler `ZERO_CODE` (le code) et `ZERO_GITHUB_TOKEN` (clé GitHub limitée à ce dépôt, « Contents » en lecture). Sans eux, la page annonce que les téléchargements ouvrent bientôt.
- **Mise en ligne** : sur Vercel, importer le dépôt et choisir `site` comme *Root Directory*. Chaque envoi sur `main` met ensuite le site à jour.
- **Images** (`public/reboy-pc.png`, `public/reboy-zero.png`) : vraies captures des applis, avec des jeux et des jaquettes inventés pour l'occasion.
