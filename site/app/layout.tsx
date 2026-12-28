import type { Metadata, Viewport } from "next";
import { Familjen_Grotesk } from "next/font/google";
import "./globals.css";

const font = Familjen_Grotesk({ subsets: ["latin"], display: "swap" });

export const metadata: Metadata = {
  title: "ReBoy, émulateur GBC, GBA et DS pour Android et Windows",
  description:
    "Télécharge ReBoy gratuitement et joue à tes jeux Game Boy Color, Game Boy Advance, Nintendo DS et RPG Maker sur ton téléphone et ton PC.",
};

export const viewport: Viewport = { themeColor: "#ffffff" };

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="fr" className={font.className}>
      <body>{children}</body>
    </html>
  );
}
