/**
 * Dernières versions de ReBoy Zero, chiffrées avec le code de la communauté dans la release `zero`.
 * `rev` entre dans le nom du fichier : on l'augmente à chaque nouvelle version.
 */
export const ZERO = {
  android: { name: "ReBoyZero-0.7.3.apk", type: "application/vnd.android.package-archive", details: "Version 0.7.3, 167\u00a0Mo, 31 décembre 2026", rev: 1, size: 167055127, salt: "b5da372ce510b8c910392b77389229f4" },
  windows: { name: "ReBoyZeroPC-0.5.0-Installer.exe", type: "application/octet-stream", details: "Version 0.5.0, 54\u00a0Mo, 1er janvier 2027", rev: 2, size: 54134619, salt: "12baa60a56dc04b572a1cdc0a9feeadc" },
  source: { name: "ReBoyZero-source.zip", type: "application/zip", details: "", rev: 2, size: 4268852, salt: "193c082a03e8a202c3a5baec7ce44906" },
} as const;

export type ZeroFile = keyof typeof ZERO;

/** Taille d'un morceau chiffré : assez petit pour repartir de là si le réseau coupe. */
export const PART = 4 * 1024 * 1024;
