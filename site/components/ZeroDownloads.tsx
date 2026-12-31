"use client";

import { useState } from "react";
import { ZERO, type ZeroFile } from "@/lib/zero";

const CONSOLES = {
  android: { label: "Télécharger pour Android", consoles: "Switch en test, GBC, GBA, DS, 3DS, N64 et RPG Maker", needs: "Android 10 ou plus récent, puce Snapdragon conseillée pour la Switch" },
  windows: { label: "Télécharger pour Windows", consoles: "GBC, GBA, DS, 3DS, N64, Wii U et RPG Maker", needs: "Windows 64 bits" },
};

/** Les téléchargements réservés à la communauté : un code, puis les mêmes boutons que ReBoy. */
export function ZeroDownloads({ open }: { open: boolean }) {
  const [code, setCode] = useState("");
  const [busy, setBusy] = useState<ZeroFile | null>(null);
  const [error, setError] = useState("");

  async function download(file: ZeroFile) {
    if (!code.trim()) return setError("Entre d'abord le code de la communauté.");
    setBusy(file);
    setError("");
    try {
      const res = await fetch("/api/zero", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ code, file }) });
      const answer = await res.json();
      if (res.ok) window.location.assign(answer.url);
      else setError(answer.error);
    } catch {
      setError("Pas de connexion. Vérifie ton réseau, puis réessaie.");
    }
    setBusy(null);
  }

  return (
    <div className="downloads">
      {open ? (
        <label className="code">
          Code de la communauté
          <input value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" autoCapitalize="none" spellCheck={false} aria-describedby="erreur-code" />
        </label>
      ) : (
        <p className="soon">Les téléchargements ouvrent bientôt pour la communauté.</p>
      )}
      <p id="erreur-code" className="error" role="alert">{error}</p>
      {(["android", "windows"] as const).map((f) => (
        <div key={f}>
          <button className="button" type="button" disabled={!open || busy !== null} onClick={() => download(f)}>
            {busy === f ? "Préparation…" : CONSOLES[f].label}
          </button>
          <p className="consoles">{CONSOLES[f].consoles}</p>
          <p className="details">
            {CONSOLES[f].needs}
            <br />
            {ZERO[f].details}
          </p>
        </div>
      ))}
      {open && (
        <button className="link" type="button" disabled={busy !== null} onClick={() => download("source")}>
          Télécharger le code source
        </button>
      )}
    </div>
  );
}
