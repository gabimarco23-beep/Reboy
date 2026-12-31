/**
 * Dernières versions de ReBoy Zero, chiffrées avec le code de la communauté dans la release `zero`.
 * `rev` entre dans le nom du fichier : on l'augmente à chaque nouvelle version.
 */
export const ZERO = {
  android: { name: "ReBoyZero-0.7.3.apk", type: "application/vnd.android.package-archive", details: "Version 0.7.3, 167\u00a0Mo, 31 décembre 2026", rev: 1, size: 167055127, salt: "b5da372ce510b8c910392b77389229f4" },
  windows: { name: "ReBoyZeroPC-0.4.2-Installer.exe", type: "application/octet-stream", details: "Version 0.4.2, 52\u00a0Mo, 31 décembre 2026", rev: 1, size: 52513369, salt: "7f83b8923cc2631f6ea74872572486d1" },
  source: { name: "ReBoyZero-0.7.3-source.zip", type: "application/zip", details: "", rev: 1, size: 4196669, salt: "29db1fccffc34d71ab9bfedc9eef95c0" },
} as const;

export type ZeroFile = keyof typeof ZERO;

/** Taille d'un morceau chiffré : assez petit pour repartir de là si le réseau coupe. */
export const PART = 4 * 1024 * 1024;
