package com.reboy.emulator;

/**
 * Essaie l'affichage direct avec un vrai moteur : un fil fait tourner le jeu, un autre joue l'écran.
 * Voir direct.sh.
 */
public class LibretroBridge {
    static native void nativeSetGpuDriver(String hook, String dir, String lib, boolean vulkan);
    static native boolean nativeInit(String core, String system, String save);
    static native void nativeSetOption(String key, String value);
    static native double[] nativeLoadGame(String rom);
    static native void nativeRunFrame(int[] pixels, int w, int h, boolean copy);
    static native void nativeSetDirect(boolean on);
    static native boolean nativeDirectReady();
    static native long nativeRunDirect();
    static native long nativeDirectSize();
    static native boolean nativeDirectRead(int[] pixels);
    static native void nativeShutdown();
    /** Ajouté par screen.c : { largeur, hauteur, pixel au milieu du haut, pixel au milieu du bas, images vues }. */
    static native int[] screenStep();

    static int failures = 0;

    static void check(boolean ok, String what) {
        System.out.println((ok ? "OK " : "ECHEC ") + what);
        if (!ok) failures++;
    }

    static volatile boolean stop;
    static volatile int[] seen;

    static double time(int frames, Runnable r) {
        long t = System.nanoTime();
        for (int i = 0; i < frames; i++) r.run();
        return (System.nanoTime() - t) / 1e6 / frames;
    }

    static boolean near(int a, int b) {
        for (int s = 0; s < 24; s += 8) if (Math.abs((a >> s & 255) - (b >> s & 255)) > 12) return false;
        return true;
    }

    public static void main(String[] a) throws Exception {
        String core = a[0], rom = a[1], save = a[2];
        boolean n3ds = core.contains("azahar");
        int unitW = n3ds ? 400 : 320, unitH = n3ds ? 480 : 240, scale = n3ds ? 4 : 1;
        System.load(a[3]);
        nativeSetGpuDriver("", "", "", false);
        nativeSetDirect(true);
        check(nativeInit(core, save, save), "moteur ouvert");
        if (n3ds) {
            nativeSetOption("citra_graphics_api", "OpenGL");
            nativeSetOption("citra_use_libretro_save_path", "LibRetro Default");
            nativeSetOption("citra_layout_option", "default");
            nativeSetOption("citra_resolution_factor", "" + scale);
        }
        check(nativeLoadGame(rom) != null, "jeu chargé");
        check(nativeDirectReady(), "affichage direct prêt");

        Thread screen = new Thread(() -> {
            while (!stop) {
                seen = screenStep();
                try { Thread.sleep(3); } catch (InterruptedException e) { return; }
            }
        });
        screen.start();
        for (int i = 0; i < 150; i++) nativeRunDirect();
        long size = nativeDirectSize();
        int w = (int) (size >> 32), h = (int) size;
        check(w == unitW * scale || !n3ds, "taille " + w + "x" + h);
        int[] direct = new int[w * h];
        check(nativeDirectRead(direct), "capture d'écran");
        Thread.sleep(200);
        int[] s = seen;
        int top = direct[h / 4 * w + w / 2], bottom = direct[h * 3 / 4 * w + w / 2];
        System.out.printf("écran : %dx%d haut %08x bas %08x, %d images ; capture : haut %08x bas %08x%n", s[0], s[1], s[2], s[3], s[4], top, bottom);
        check(s[0] == w && s[1] == h && s[4] > 20, "l'écran suit le jeu");
        check(near(s[2], top) && near(s[3], bottom), "l'écran montre la même image que la capture");

        int[] read = new int[w * h];
        for (int i = 0; i < 10; i++) nativeRunFrame(read, w, h, true);
        int diff = 0;
        for (int i = 0; i < read.length; i++) if (!near(read[i], direct[i])) diff++;
        check(diff < read.length / 100, "même image que par la relecture (" + diff + " pixels différents)");
        check(top != bottom || !n3ds, "les deux écrans sont différents");

        final int fw = w, fh = h;
        double slow = time(60, () -> nativeRunFrame(read, fw, fh, true)), fast = time(60, LibretroBridge::nativeRunDirect);
        System.out.printf("temps par image : relecture %.1f ms, direct %.1f ms%n", slow, fast);

        if (n3ds) {
            for (int f : new int[]{1, 6, 2}) {
                nativeSetOption("citra_resolution_factor", "" + f);
                for (int i = 0; i < 20; i++) nativeRunDirect();
                size = nativeDirectSize();
                check(size == ((long) unitW * f << 32 | unitH * f), "définition changée en jeu : " + f + "x");
                int[] px = new int[unitW * f * unitH * f];
                check(nativeDirectRead(px) && near(px[unitH * f / 4 * unitW * f + unitW * f / 2], top)
                    && near(px[unitH * f * 3 / 4 * unitW * f + unitW * f / 2], bottom), "image juste à " + f + "x");
            }
        }
        nativeShutdown(); // pendant que l'écran tourne encore, comme dans l'appli
        Thread.sleep(50);
        check(seen[0] == 0, "plus d'image après la fermeture");

        nativeSetDirect(false);
        nativeInit(core, save, save);
        if (n3ds) nativeSetOption("citra_graphics_api", "OpenGL");
        check(nativeLoadGame(rom) != null && !nativeDirectReady(), "affichage direct coupé par le réglage");
        int[] px = new int[unitW * unitH];
        for (int i = 0; i < 150; i++) nativeRunFrame(px, unitW, unitH, true);
        if (n3ds) check(near(px[unitH / 4 * unitW + unitW / 2], top), "la relecture seule marche toujours");
        nativeShutdown();
        stop = true;
        screen.join();
        System.out.println(failures == 0 ? "TOUT EST BON" : failures + " ECHEC(S)");
        Runtime.getRuntime().halt(failures == 0 ? 0 : 1);
    }
}
