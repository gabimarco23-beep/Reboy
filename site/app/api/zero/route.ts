import { createHash, timingSafeEqual } from "node:crypto";
import { ZERO, zeroAccess, type ZeroFile } from "@/lib/zero";

const RELEASE = "https://api.github.com/repos/gabimarco23-beep/Reboy-Zero/releases/tags/zero";

const hash = (s: string) => createHash("sha256").update(s.trim().toLowerCase()).digest();
const fail = (error: string, status: number) => Response.json({ error }, { status });

/** Vérifie le code de la communauté, puis rend un lien de téléchargement valable quelques minutes. */
export async function POST(request: Request) {
  const access = zeroAccess();
  if (!access) return fail("Les téléchargements de ReBoy Zero ne sont pas encore ouverts.", 503);
  const { code, file } = await request.json().catch(() => ({}));
  if (typeof code !== "string" || !Object.hasOwn(ZERO, file)) return fail("Demande incomplète.", 400);
  if (!timingSafeEqual(hash(code), hash(access.code))) {
    await new Promise((r) => setTimeout(r, 800));
    return fail("Ce code n'est pas le bon. Demande-le à la communauté.", 401);
  }
  const headers = { Authorization: `Bearer ${access.token}`, "X-GitHub-Api-Version": "2022-11-28" };
  try {
    const release = await fetch(RELEASE, { headers, cache: "no-store" });
    if (!release.ok) throw new Error(`release ${release.status}`);
    const { assets } = (await release.json()) as { assets: { name: string; url: string }[] };
    const asset = assets.find((a) => a.name === ZERO[file as ZeroFile].file);
    if (!asset) throw new Error("fichier absent de la release");
    // GitHub répond par une adresse signée et temporaire : le fichier ne passe pas par Vercel
    const res = await fetch(asset.url, { headers: { ...headers, Accept: "application/octet-stream" }, redirect: "manual", cache: "no-store" });
    const url = res.headers.get("location");
    if (!url) throw new Error(`fichier ${res.status}`);
    return Response.json({ url });
  } catch (error) {
    console.error("ReBoy Zero :", error);
    return fail("Le téléchargement ne répond pas. Réessaie dans quelques minutes.", 502);
  }
}
