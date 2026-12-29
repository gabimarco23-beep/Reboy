package com.reboy.ui.game

/**
 * Shaders du mode fluidité : fabriquent les images intermédiaires entre deux images du jeu.
 *
 * 1. [SEARCH] (une fois par nouvelle image) : pour chaque bloc de 8 × 8 pixels, de combien s'est-il
 *    déplacé depuis l'image précédente ? Les mouvements sont en pixels entiers de la console : un décor qui
 *    défile se retrouve exactement, sans flou.
 * 2. [PICK] (à chaque rafraîchissement de l'écran) : pour chaque point de l'image à l'instant voulu,
 *    choisit parmi les mouvements des blocs voisins celui qui colle le mieux (décor, personnage, score fixe…).
 * 3. Le filtre graphique de [GameRenderer] dessine enfin chaque point à sa position intermédiaire,
 *    à la définition de l'écran du téléphone.
 *
 * scripts/fluidity-test/ vérifie ces shaders sur des scènes dont on connaît la vraie image intermédiaire.
 */
object MotionShaders {
    /** Côté d'un bloc, en pixels de la console. */
    const val BLOCK = 8

    /** Finesse de la carte des mouvements : points par pixel de la console. */
    const val MAP_SCALE = 2

    const val VERTEX = """#version 300 es
in vec2 aPos;
void main() { gl_Position = vec4(aPos, 0.0, 1.0); }
"""

    /**
     * Tout est compté en pixels de la console : [uFactor] = résolution interne de la 3DS (1× à 4×).
     * [uScreens] = écrans de la console ; un mouvement ne passe jamais de l'un à l'autre.
     */
    private const val COMMON = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
uniform sampler2D uPrev;
uniform sampler2D uCur;
uniform int uFactor;
uniform ivec4 uScreens[2];
out vec4 outColor;
ivec4 screenOf(ivec2 p) { return p.y < uScreens[0].w ? uScreens[0] : uScreens[1]; }
bool inside(ivec2 p, ivec4 s) { return p.x >= s.x && p.y >= s.y && p.x < s.z && p.y < s.w; }
vec3 prevAt(ivec2 p) { return texelFetch(uPrev, p * uFactor + uFactor / 2, 0).rgb; }
vec3 curAt(ivec2 p) { return texelFetch(uCur, p * uFactor + uFactor / 2, 0).rgb; }
float diff(vec3 a, vec3 b) { vec3 d = abs(a - b); return d.r + d.g + d.b; }
vec2 pack(ivec2 v) { return (vec2(v) + 128.0) / 255.0; }
ivec2 unpack(vec4 c) { return ivec2(floor(c.rg * 255.0 + 0.5)) - 128; }
"""

    /** Différence entre un bloc et l'image précédente décalée de v ; abandonne dès que limit est dépassé. */
    private const val BLOCK_COST = """
uniform sampler2D uPrior;
ivec4 zone;
ivec2 center;
float cost(ivec2 v, float outside, float limit) {
    float sum = 0.012 * float(abs(v.x) + abs(v.y));
    for (int y = -5; y <= 5; y += 2) {
        for (int x = -5; x <= 5; x += 2) {
            ivec2 p = clamp(center + ivec2(x, y), zone.xy, zone.zw - 1);
            ivec2 q = p - v;
            sum += inside(q, zone) ? diff(curAt(p), prevAt(q)) : outside;
        }
        if (sum >= limit) return sum;
    }
    return sum;
}
"""

    const val SEARCH = COMMON + BLOCK_COST + """
const int RADIUS = 14;
void main() {
    ivec2 block = ivec2(gl_FragCoord.xy);
    center = block * 8 + 4;
    zone = screenOf(center);
    ivec2 best = ivec2(0);
    float bestCost = cost(best, 0.08, 1e9);
    float still = bestCost;
    ivec2 last = textureSize(uPrior, 0) - 1;
    /* Les mouvements de l'image d'avant d'abord : le plus souvent, ils continuent. */
    for (int i = 0; i < 9 && bestCost > 0.2; i++) {
        ivec2 v = unpack(texelFetch(uPrior, clamp(block + ivec2(i % 3 - 1, i / 3 - 1), ivec2(0), last), 0));
        float c = cost(v, 0.08, bestCost);
        if (c < bestCost) { bestCost = c; best = v; }
    }
    if (bestCost > 0.2) {
        for (int y = -RADIUS; y <= RADIUS; y++) {
            for (int x = -RADIUS; x <= RADIUS; x++) {
                float c = cost(ivec2(x, y), 0.08, bestCost);
                if (c < bestCost) { bestCost = c; best = ivec2(x, y); }
            }
        }
    }
    /* Un mouvement qui n'explique presque rien (fondu, changement de scène) est un hasard : on n'y croit pas. */
    if (cost(best, 0.3, 1e9) > 0.6 * still) { best = ivec2(0); bestCost = still; }
    outColor = vec4(pack(best), min(bestCost / 36.0, 1.0), 1.0);
}
"""

    /**
     * Met les blocs d'accord avec leurs voisins ([uPrior] = résultat de [SEARCH]) : dans un motif répété (briques,
     * fenêtres) ou au bord de l'écran, plusieurs mouvements conviennent et seul l'entourage dit lequel est le bon.
     */
    const val AGREE = COMMON + BLOCK_COST + """
void main() {
    ivec2 block = ivec2(gl_FragCoord.xy);
    center = block * 8 + 4;
    zone = screenOf(center);
    ivec2 last = textureSize(uPrior, 0) - 1;
    ivec2 around[9];
    for (int i = 0; i < 9; i++) {
        int k = (i + 4) % 9;
        around[i] = unpack(texelFetch(uPrior, clamp(block + ivec2(k % 3 - 1, k / 3 - 1), ivec2(0), last), 0));
    }
    ivec2 best = around[0];
    float bestScore = 1e9;
    float bestCost = 0.0;
    for (int i = 0; i < 9; i++) {
        float alone = 0.0;
        for (int j = 1; j < 9; j++) {
            ivec2 d = abs(around[i] - around[j]);
            alone += float(min(d.x + d.y, 4));
        }
        alone *= 0.05;
        if (alone >= bestScore) continue;
        float c = cost(around[i], 0.04, bestScore - alone);
        if (c + alone < bestScore) { bestScore = c + alone; bestCost = c; best = around[i]; }
    }
    outColor = vec4(pack(best), min(bestCost / 36.0, 1.0), 1.0);
}
"""

    const val PICK = COMMON + """
uniform sampler2D uField;
uniform float uTime;
ivec4 zone;
float cost(vec2 pos, ivec2 v) {
    ivec2 a = ivec2(floor(pos - uTime * vec2(v)));
    float sum = 0.0;
    for (int i = 0; i < 9; i++) {
        ivec2 p = a + ivec2(i % 3 - 1, i / 3 - 1);
        ivec2 q = p + v;
        sum += inside(p, zone) && inside(q, zone) ? diff(prevAt(p), curAt(q)) : 0.05;
    }
    return sum;
}
void main() {
    vec2 pos = gl_FragCoord.xy / 2.0;
    zone = screenOf(ivec2(pos));
    ivec2 block = ivec2(pos) / 8;
    ivec2 last = textureSize(uField, 0) - 1;
    ivec2 best = ivec2(0);
    ivec2 seen = ivec2(0);
    float bestCost = 0.0;
    float gap = 1.0;
    /* Le bloc du milieu d'abord : à égalité (couleur unie, trait fin), c'est lui qui a raison. Puis ses voisins. */
    for (int i = 0; i < 9; i++) {
        int k = (i + 4) % 9;
        vec4 f = texelFetch(uField, clamp(block + ivec2(k % 3 - 1, k / 3 - 1), ivec2(0), last), 0);
        ivec2 v = unpack(f);
        gap = min(gap, f.b);
        if (i == 0) { best = v; bestCost = cost(pos, v); continue; }
        if (v == seen || v == best || bestCost <= 0.02) continue;
        seen = v;
        float c = cost(pos, v) + 0.05;
        if (c < bestCost) { bestCost = c; best = v; }
    }
    /* Score, personnage au milieu de l'écran : immobiles devant un décor qui bouge. */
    if (bestCost > 0.02) {
        float c = cost(pos, ivec2(0)) + 0.2;
        if (c < bestCost) { bestCost = c; best = ivec2(0); }
    }
    float doubt = min(bestCost / 9.0, 1.0);
    /* Tous les environs changent un peu sur place : un fondu, qu'on mélange sans crainte. */
    if (best == ivec2(0) && gap > 0.1) doubt *= 0.4;
    /* Ils changent beaucoup : c'est un autre écran, pas un mouvement. */
    if (gap > 0.32) doubt = 1.0;
    outColor = vec4(pack(best), doubt, 1.0);
}
"""
}
