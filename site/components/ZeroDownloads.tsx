"use client";

import { useState } from "react";
import { PART, ZERO, type ZeroFile } from "@/lib/zero";

const CONSOLES = {
  android: { label: "Télécharger pour Android", consoles: "Switch en test, GBC, GBA, DS, 3DS, N64 et RPG Maker", needs: "Android 10 ou plus récent, puce Snapdragon conseillée pour la Switch" },
  windows: { label: "Télécharger pour Windows", consoles: "Switch en test, GBC, GBA, DS, 3DS, N64, Wii U et RPG Maker", needs: "Windows 64 bits, PC de jeu conseillé pour la Switch" },
};

async function getPart(file: ZeroFile, part: number) {
  for (let attempt = 0; ; attempt++) {
    try {
      const res = await fetch(`/zero/${file}?part=${part}&rev=${ZERO[file].rev}`);
      if (res.ok) return await res.arrayBuffer();
    } catch {}
    if (attempt === 3) throw new Error("réseau");
    await new Promise((r) => setTimeout(r, 1500 * (attempt + 1)));
  }
}

/** Les téléchargements réservés à la communauté : le fichier est déchiffré ici, dans le navigateur, avec le code. */
export function ZeroDownloads() {
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState<{ file: ZeroFile; done: number } | null>(null);
  const [error, setError] = useState("");

  async function download(file: ZeroFile) {
    const words = code.trim().toLowerCase();
    if (!words) return setError("Entre d'abord le code de la communauté.");
    setBusy({ file, done: 0 });
    setError("");
    const { size, salt, name, type } = ZERO[file];
    try {
      const secret = await crypto.subtle.importKey("raw", new TextEncoder().encode(words), "PBKDF2", false, ["deriveKey"]);
      const key = await crypto.subtle.deriveKey(
        { name: "PBKDF2", hash: "SHA-256", salt: Uint8Array.from(salt.match(/../g)!, (h) => parseInt(h, 16)), iterations: 600000 },
        secret,
        { name: "AES-GCM", length: 256 },
        false,
        ["decrypt"],
      );
      const parts: Blob[] = [];
      const count = Math.ceil(size / PART);
      for (let i = 0; i < count; i++) {
        const data = await getPart(file, i);
        const iv = new Uint8Array(12);
        new DataView(iv.buffer).setUint32(8, i);
        try {
          parts.push(new Blob([await crypto.subtle.decrypt({ name: "AES-GCM", iv }, key, data)]));
        } catch {
          setError(i === 0 ? "Ce code n'est pas le bon. Demande-le à la communauté." : "Le fichier est arrivé abîmé. Relance le téléchargement.");
          return setBusy(null);
        }
        setBusy({ file, done: Math.round(((i + 1) / count) * 100) });
      }
      const link = document.createElement("a");
      link.href = URL.createObjectURL(new Blob(parts, { type }));
      link.download = name;
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href), 60000);
    } catch {
      setError("La connexion a coupé. Vérifie ton réseau, puis relance le téléchargement.");
    }
    setBusy(null);
  }

  return (
    <div className="downloads">
      <label className="code">
        Code de la communauté
        <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" autoCapitalize="none" spellCheck={false} aria-describedby="erreur-code" />
      </label>
      <p id="erreur-code" className="error" role="alert">{error}</p>
      {(["android", "windows"] as const).map((f) => (
        <div key={f}>
          <button className="button" type="button" disabled={busy !== null} onClick={() => download(f)}>
            {busy?.file === f ? `Téléchargement, ${busy.done} %` : CONSOLES[f].label}
          </button>
          <p className="consoles">{CONSOLES[f].consoles}</p>
          <p className="details">
            {CONSOLES[f].needs}
            <br />
            {ZERO[f].details}
          </p>
        </div>
      ))}
      {busy && <p>Garde cette page ouverte jusqu'à la fin.</p>}
      <button className="link" type="button" disabled={busy !== null} onClick={() => download("source")}>
        Télécharger le code source
      </button>
    </div>
  );
}
