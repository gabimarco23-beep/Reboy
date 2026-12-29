/*
 * Vérifie l'ordre des images relues depuis la carte graphique (app/src/main/cpp/reboy_ring.h) :
 *   cc -Wall -I app/src/main/cpp scripts/3ds-test/ring.c -o /tmp/ring && /tmp/ring
 */
#include "reboy_ring.h"
#include <stdio.h>
#include <stdlib.h>

static double now, done[READ_SLOTS];
static bool ready(int i) { return done[i] <= now; }

/* Une image toutes les 16,7 ms ; la carte graphique en met [gpu], plus ou moins [jitter]. */
static int play(const char *name, double gpu, double jitter, int skip, int max_repeats, double max_blocked) {
    bool unread[READ_SLOTS] = {false};
    int content[READ_SLOTS] = {0}, next = 0, calm = 0, shown = -1, repeats = 0, back = 0, frames = 600;
    double gpu_free = 0, blocked = 0;
    now = 0;
    srand(1);
    for (int f = 0; f < frames; f++) {
        now += 16.7;
        bool queued = f % (skip + 1) == skip;
        if (!queued) continue;
        double cost = gpu + jitter * (rand() / (double)RAND_MAX * 2 - 1);
        gpu_free = (gpu_free > now ? gpu_free : now) + cost;
        done[next] = gpu_free;
        content[next] = f;
        unread[next] = true;
        next = (next + 1) % READ_SLOTS;
        int i = ring_pick(next, unread, queued, skip > 0, &calm, ready);
        if (i < 0) { repeats++; continue; }
        if (done[i] > now) { blocked += done[i] - now; now = done[i]; }
        if (content[i] <= shown) back++;
        shown = content[i];
        if (unread[next]) { printf("ECHEC %s : tampon recouvert avant lecture\n", name); return 1; }
    }
    bool ok = back == 0 && repeats <= max_repeats && blocked / frames <= max_blocked;
    printf("%s %s : %d images répétées, %d à l'envers, %.1f ms d'attente par image\n", ok ? "OK" : "ECHEC", name, repeats, back, blocked / frames);
    return !ok;
}

int main(void) {
    int bad = 0;
    bad += play("carte rapide", 4, 1, 0, 1, 0);
    bad += play("carte juste assez rapide", 14, 2, 0, 1, 0);
    bad += play("carte irrégulière", 13, 8, 0, 12, 0.5);
    bad += play("carte trop lente", 25, 2, 0, 10, 9);
    bad += play("avance rapide", 10, 2, 2, 0, 5);
    return bad != 0;
}
