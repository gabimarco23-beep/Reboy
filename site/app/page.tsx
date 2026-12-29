import Image from "next/image";
import { CubeWord } from "@/components/CubeWord";
import { Logo } from "@/components/Logo";
import { getAndroid, getWindows, REPO_URL, type Download } from "@/lib/releases";
import capture from "@/public/reboy-pc.png";

function DownloadButton({ label, consoles, needs, download }: { label: string; consoles: string; needs: string; download: Download }) {
  return (
    <div>
      <a className="button" href={download.url}>
        {label}
      </a>
      <p className="consoles">{consoles}</p>
      <p className="details">
        {needs}
        {download.details && (
          <>
            <br />
            {download.details}
          </>
        )}
      </p>
    </div>
  );
}

export default async function Home() {
  const [android, windows] = await Promise.all([getAndroid(), getWindows()]);

  return (
    <>
      <header className="wrap top">
        <span className="brand">
          <Logo />
          ReBoy
        </span>
        <a href={REPO_URL}>Code source</a>
      </header>

      <main>
        <section className="wrap hero">
          <CubeWord />
          <div className="intro">
            <h1>Tes jeux Game Boy Color, Game Boy Advance, DS, 3DS et Nintendo 64, sur ton téléphone et ton PC. La Wii U, sur ton PC.</h1>
            <div className="downloads" id="telecharger">
              <DownloadButton
                label="Télécharger pour Android"
                consoles="GBC, GBA, DS, 3DS, N64 et RPG Maker"
                needs="Android 10 ou plus récent"
                download={android}
              />
              <DownloadButton
                label="Télécharger pour Windows"
                consoles="GBC, GBA, DS, 3DS, N64, Wii U et RPG Maker"
                needs="Windows 64 bits"
                download={windows}
              />
            </div>
          </div>
        </section>

        <section className="wrap">
          <Image
            className="capture"
            src={capture}
            alt="L'accueil de ReBoy sur PC : les jeux défilent sous forme de cartouches."
            sizes="(min-width: 1200px) 1120px, 94vw"
            priority
          />
        </section>

        <section className="wrap about">
          <h2>Gratuit et sans jeu fourni</h2>
          <div>
            <p>
              Ajoute ton dossier de jeux, ReBoy range chacun dans sa console. Il lance aussi les jeux RPG Maker XP, VX
              et VX Ace.
            </p>
            <p>
              Tes sauvegardes GBC, GBA, DS, N64 et RPG Maker passent du téléphone au PC sur le même Wi-Fi, et le téléphone
              peut servir de manette. Les jeux 3DS doivent être déchiffrés et
              demandent, sur PC, une carte graphique avec OpenGL 4.3.
            </p>
            <p>
              La Wii U demande un PC de jeu avec OpenGL 4.5, et ton téléphone peut servir de GamePad. ReBoy lit les formats .wua, .rpx,
              .wux et .wud, ces deux derniers avec les clés de ta propre console.
            </p>
          </div>
        </section>

        <section className="wrap install">
          <div>
            <h2>Installer sur Android</h2>
            <ol>
              <li>Ouvre le fichier ReBoy.apk une fois téléchargé.</li>
              <li>Si Android le demande, autorise ton navigateur à installer des applis.</li>
              <li>Ouvre ReBoy et ajoute ton dossier de jeux.</li>
            </ol>
          </div>
          <div>
            <h2>Installer sur Windows</h2>
            <ol>
              <li>Lance ReBoyPC-Installer.exe.</li>
              <li>
                Si Windows affiche «&nbsp;Windows a protégé votre ordinateur&nbsp;», clique sur Informations
                complémentaires, puis Exécuter quand même.
              </li>
              <li>Ouvre ReBoy et ajoute ton dossier de jeux.</li>
            </ol>
          </div>
        </section>
      </main>

      <footer className="wrap bottom">
        <p>
          ReBoy est un logiciel libre sous <a href={`${REPO_URL}/blob/main/LICENSE`}>licence GPL-3.0</a>. Projet
          indépendant, sans lien avec Nintendo.
        </p>
        <a href={`${REPO_URL}/issues`}>Signaler un problème</a>
      </footer>
    </>
  );
}
