export const REPO_URL = "https://github.com/gabimarco23-beep/reboy";
const API_URL = "https://api.github.com/repos/gabimarco23-beep/reboy";

export type Download = {
  /** Lien direct vers le fichier : le téléchargement démarre sans passer par une page GitHub. */
  url: string;
  /** « Version 0.2.175, 130 Mo, 23 décembre 2026 », ou null si GitHub ne répond pas. */
  details: string | null;
};

type Release = {
  body: string | null;
  published_at: string;
  assets: { name: string; size: number }[];
};

/**
 * Le CI republie chaque version sous la même étiquette : le lien ne change jamais et donne
 * toujours le dernier fichier. L'API ne sert qu'à afficher la version, la taille et la date.
 */
async function getDownload(tag: string, file: string): Promise<Download> {
  const url = `${REPO_URL}/releases/download/${tag}/${file}`;
  try {
    const res = await fetch(`${API_URL}/releases/tags/${tag}`, {
      headers: { Accept: "application/vnd.github+json" },
      next: { revalidate: 600 },
      signal: AbortSignal.timeout(5000),
    });
    if (!res.ok) throw new Error(`GitHub a répondu ${res.status} pour ${tag}`);
    return { url, details: describe((await res.json()) as Release, file) };
  } catch (error) {
    // GitHub limite les demandes par adresse IP, et Vercel partage les siennes. Site déjà en ligne :
    // l'erreur fait garder à Next.js la dernière page complète. Pendant la compilation, il n'y en a pas
    // encore : on masque la version.
    if (process.env.NODE_ENV === "production" && process.env.NEXT_PHASE !== "phase-production-build") throw error;
    return { url, details: null };
  }
}

function describe(release: Release, file: string): string | null {
  const asset = release.assets.find((a) => a.name === file);
  if (!asset) return null;
  const version = release.body?.match(/reboy-version-name:\s*(\S+)/)?.[1];
  const date = new Date(release.published_at).toLocaleDateString("fr-FR", {
    day: "numeric",
    month: "long",
    year: "numeric",
    timeZone: "Europe/Paris",
  });
  return [version && `Version ${version}`, `${Math.round(asset.size / 1e6)}\u00a0Mo`, date].filter(Boolean).join(", ");
}

export const getAndroid = () => getDownload("dernier-apk", "ReBoy.apk");
export const getWindows = () => getDownload("reboy-pc", "ReBoyPC-Installer.exe");
