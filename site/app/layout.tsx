import type { Metadata, Viewport } from "next";
import { Familjen_Grotesk } from "next/font/google";
import "./globals.css";

const font = Familjen_Grotesk({ subsets: ["latin"], display: "swap" });

export const metadata: Metadata = {
  title: "AethN, les créateurs de ReBoy et ReBoy Zero",
  description:
    "AethN conçoit ReBoy et ReBoy Zero. Télécharge ReBoy gratuitement et joue à tes jeux Game Boy Color, Game Boy Advance, Nintendo DS, 3DS, Nintendo 64 et RPG Maker sur ton téléphone et ton PC, et à tes jeux Wii U sur ton PC.",
};

export const viewport: Viewport = { themeColor: "#000000", colorScheme: "dark" };

export default function RootLayout({ children }: { children: React.ReactNode }) {
  return (
    <html lang="fr" className={font.className}>
      <body>{children}</body>
    </html>
  );
}
