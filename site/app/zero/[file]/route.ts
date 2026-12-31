import { REPO_URL } from "@/lib/releases";
import { PART, ZERO, type ZeroFile } from "@/lib/zero";

/** Un morceau du fichier chiffré : GitHub ne laisse pas une autre page le lire directement. */
export async function GET(request: Request, { params }: { params: Promise<{ file: string }> }) {
  const { file } = await params;
  const part = Number(new URL(request.url).searchParams.get("part"));
  if (!Object.hasOwn(ZERO, file)) return new Response(null, { status: 404 });
  const { rev, size } = ZERO[file as ZeroFile];
  if (!Number.isInteger(part) || part < 0 || part * PART >= size) return new Response(null, { status: 404 });
  const end = Math.min((part + 1) * PART, size) - 1;
  const res = await fetch(`${REPO_URL}/releases/download/zero/${file}-${rev}.bin`, { headers: { Range: `bytes=${part * PART}-${end}` }, cache: "no-store" });
  if (res.status !== 206) return new Response(null, { status: 502 });
  return new Response(res.body, { headers: { "Content-Type": "application/octet-stream", "Cache-Control": "public, max-age=3600, s-maxage=31536000" } });
}
