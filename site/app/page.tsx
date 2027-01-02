import Image from "next/image";
import { AethnMark } from "@/components/AethnMark";
import { CubeWord } from "@/components/CubeWord";
import { ZeroDownloads } from "@/components/ZeroDownloads";
import { getAndroid, getWindows, REPO_URL, type Download } from "@/lib/releases";
import capture from "@/public/reboy-pc.png";
import captureZero from "@/public/reboy-zero.png";
import paintedZ from "@/public/zero-z.png";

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
          <AethnMark />
          AethN
        </span>
        <nav>
          <a href="#reboy">ReBoy</a>
          <a href="#zero">ReBoy Zero</a>
        </nav>
      </header>

      <main>
        <section className="wrap hero">
          <h1>AethN conçoit ReBoy, l'émulateur qui garde tes consoles sur ton téléphone et ton PC.</h1>
        </section>

        <div className="products">
          <section className="product" id="reboy" aria-labelledby="titre-reboy">
            <div className="sign">
              <CubeWord word="REBOY" />
            </div>
            <h2 id="titre-reboy">ReBoy</h2>
            <p className="pitch">
              Tes jeux Game Boy Color, Game Boy Advance, DS, 3DS et Nintendo 64 partout, et la Wii U sur ton PC. Tes sauvegardes
              passent du téléphone au PC sur le même Wi-Fi.
            </p>
            <Image className="capture" src={capture} alt="L'accueil de ReBoy sur PC : les jeux défilent sous forme de cartouches." sizes="(min-width: 60rem) 40vw, 92vw" priority />
            <div className="downloads">
              <DownloadButton label="Télécharger pour Android" consoles="GBC, GBA, DS, 3DS, N64 et RPG Maker" needs="Android 10 ou plus récent" download={android} />
              <DownloadButton label="Télécharger pour Windows" consoles="GBC, GBA, DS, 3DS, N64, Wii U et RPG Maker" needs="Windows 64 bits" download={windows} />
            </div>
          </section>

          <section className="product zero" id="zero" aria-labelledby="titre-zero">
            <div className="sign">
              <CubeWord word="R" />
              <Image src={paintedZ} alt="" priority />
            </div>
            <h2 id="titre-zero">ReBoy Zero</h2>
            <p className="pitch">
              Tout ReBoy, avec un moteur Switch expérimental sur Android et sur PC. Ta musique continue pendant les jeux, chaque jeu a son
              image de fond, et tu choisis la couleur de l'interface.
            </p>
            <Image className="capture" src={captureZero} alt="L'accueil de ReBoy Zero sur téléphone : le jeu choisi remplit le fond de l'écran." sizes="(min-width: 60rem) 40vw, 92vw" priority />
            <ZeroDownloads />
          </section>
        </div>

        <section className="switch" aria-labelledby="titre-switch">
          <div className="wrap">
            <h2 id="titre-switch">La Switch est en test sur ReBoy Zero PC</h2>
            <p>
              La version 0.5.0 contient le moteur Switch, comme sur Android. Importe les clés et le firmware de ta console
              dans Paramètres, page Switch, puis commence en qualité Équilibré. C'est un premier essai : attends-toi à des
              bugs.
            </p>
          </div>
        </section>

        <section className="wrap columns">
          <div>
            <h2>Avant de jouer</h2>
            <p>Les deux applis sont gratuites et ne fournissent aucun jeu. Ajoute ton dossier, chaque jeu se range dans sa console.</p>
            <p>Les jeux 3DS doivent être déchiffrés et demandent, sur PC, une carte graphique avec OpenGL 4.3.</p>
            <p>La Wii U demande un PC de jeu avec OpenGL 4.5. Les formats .wux et .wud ont besoin des clés de ta propre console.</p>
            <p>La Switch demande les clés et le firmware de ta propre console. Certains jeux seront lents ou ne démarreront pas.</p>
          </div>
          <div>
            <h2>Installer sur Android</h2>
            <ol>
              <li>Ouvre le fichier .apk une fois téléchargé.</li>
              <li>Si Android le demande, autorise ton navigateur à installer des applis.</li>
              <li>Ouvre l'appli et ajoute ton dossier de jeux.</li>
            </ol>
          </div>
          <div>
            <h2>Installer sur Windows</h2>
            <ol>
              <li>Lance l'installateur téléchargé.</li>
              <li>
                Si Windows affiche «&nbsp;Windows a protégé votre ordinateur&nbsp;», clique sur Informations
                complémentaires, puis Exécuter quand même.
              </li>
              <li>Ouvre l'appli et ajoute ton dossier de jeux.</li>
            </ol>
          </div>
        </section>
      </main>

      <footer className="wrap bottom">
        <p>
          ReBoy et ReBoy Zero sont des logiciels libres sous <a href={`${REPO_URL}/blob/main/LICENSE`}>licence GPL-3.0</a>. Le
          moteur Switch vient d'<a href="https://git.eden-emu.dev/eden-emu/eden">Eden</a>. AethN est indépendant, sans lien
          avec Nintendo.
        </p>
        <p>
          <a href={REPO_URL}>Code source de ReBoy</a>, <a href={`${REPO_URL}/issues`}>signaler un problème</a>
        </p>
      </footer>
    </>
  );
}
