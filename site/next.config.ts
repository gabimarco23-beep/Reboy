import type { NextConfig } from "next";

// Le site vit dans un sous-dossier du dépôt : on fixe sa racine.
const config: NextConfig = { turbopack: { root: __dirname } };

export default config;
