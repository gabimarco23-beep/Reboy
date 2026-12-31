/** Dernières versions de ReBoy Zero. À changer à chaque nouvelle version, avec les fichiers de la release `zero`. */
export const ZERO = {
  android: { file: "ReBoyZero.apk", details: "Version 0.7.1, 167\u00a0Mo, 31 décembre 2026" },
  windows: { file: "ReBoyZeroPC-Installer.exe", details: "Version 0.4.0, 52\u00a0Mo, 31 décembre 2026" },
  source: { file: "ReBoyZero-source.zip", details: "" },
} as const;

export type ZeroFile = keyof typeof ZERO;

/**
 * Le dépôt de ReBoy Zero est privé : le site va chercher le fichier avec sa propre clé GitHub, après avoir
 * vérifié le code de la communauté. Les deux se règlent dans Vercel, jamais dans le code.
 */
export const zeroAccess = () => {
  const code = process.env.ZERO_CODE;
  const token = process.env.ZERO_GITHUB_TOKEN;
  return code && token ? { code, token } : null;
};
