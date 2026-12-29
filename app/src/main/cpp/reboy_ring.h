/*
 * ReBoy : relecture des images dessinées par la carte graphique, sans jamais bloquer le jeu.
 *
 * Chaque image est copiée par la carte graphique dans un des READ_SLOTS tampons, à tour de rôle, et
 * n'est lue qu'aux images suivantes, quand la copie est finie. Le jeu et la carte graphique
 * travaillent ainsi en même temps au lieu de s'attendre l'un l'autre à chaque image.
 */
#ifndef REBOY_RING_H
#define REBOY_RING_H

#include <stdbool.h>
#include <stdint.h>

#define READ_SLOTS 3

/* Image prête à être lue, telle que la carte graphique l'a écrite. */
typedef struct {
    const uint32_t *pixels;
    unsigned w, h;
    bool is_bgra;
    bool flip_y;
} GpuImage;

/* Images de suite où la carte graphique doit avoir été en avance avant qu'on réduise le décalage. */
#define RING_CALM 120

/*
 * Choisit le tampon à lire, ou -1 s'il n'y a rien de nouveau à montrer.
 * [next] : prochain tampon à écrire, donc le plus ancien. [unread] : copie demandée et pas encore lue.
 * [queued] : une copie vient d'être demandée ; elle attend toujours l'image suivante.
 * [latest] : prend la dernière copie demandée, même s'il faut l'attendre (avance rapide, où les images
 * sautées ont pu recouvrir les précédentes).
 *
 * Les images sont montrées une par une, dans l'ordre. Si la carte graphique prend une fois du retard,
 * on garde une image de décalage de plus pendant un moment ([calm]) : sauter tantôt une image, tantôt
 * en répéter une ferait saccader le jeu.
 */
static inline int ring_pick(int next, bool unread[READ_SLOTS], bool queued, bool latest, int *calm,
                            bool (*ready)(int slot)) {
    int newest = (next + READ_SLOTS - 1) % READ_SLOTS;
    int best = -1, ahead = -1; /* la plus ancienne image prête, et la suivante si elle l'est aussi */
    if (latest && unread[newest]) best = newest;
    for (int n = 0; best != newest && ahead < 0 && n < READ_SLOTS; n++) {
        int i = (next + n) % READ_SLOTS;
        if (!unread[i]) continue;
        if ((queued && i == newest) || !ready(i)) break;
        if (best < 0) best = i; else ahead = i;
    }
    *calm = ahead >= 0 ? *calm + 1 : 0;
    if (*calm >= RING_CALM) {
        best = ahead;
        *calm = 0;
    }
    /* Carte graphique en retard : tous les tampons sont pris, il faut libérer le plus ancien. */
    if (best < 0 && unread[next]) best = next;
    if (best < 0) return -1;
    for (int i = next;; i = (i + 1) % READ_SLOTS) {
        unread[i] = false;
        if (i == best) return best;
    }
}

#endif
