/**
 * Dernières versions de ReBoy Zero, chiffrées avec le code de la communauté dans la release `zero`.
 * `rev` entre dans le nom du fichier : on l'augmente à chaque nouvelle version.
 */
export const ZERO = {
  android: { name: "ReBoyZero-0.7.3.apk", type: "application/vnd.android.package-archive", details: "Version 0.7.3, 167\u00a0Mo, 31 décembre 2026", rev: 1, size: 167055127, salt: "b5da372ce510b8c910392b77389229f4" },
  windows: { name: "ReBoyZeroPC-0.5.1-Installer.exe", type: "application/octet-stream", details: "Version 0.5.1, 55\u00a0Mo, 2 janvier 2027", rev: 3, size: 54705439, salt: "93c8bdfdf33e8c8e60f225794247101b" },
  source: { name: "ReBoyZero-source.zip", type: "application/zip", details: "", rev: 3, size: 4271806, salt: "73923434cc73854a7d76f75d4b93f1ab" },
} as const;

export type ZeroFile = keyof typeof ZERO;

/** Taille d'un morceau chiffré : assez petit pour repartir de là si le réseau coupe. */
export const PART = 4 * 1024 * 1024;
