/*
 * ReBoy : affichage direct (3DS et N64).
 *
 * L'image dessinée par le moteur reste sur la carte graphique : elle est recopiée par la carte
 * elle-même dans une des DIRECT_SLOTS textures, que l'écran affiche telle quelle. Sans cela, chaque
 * image fait l'aller-retour par la mémoire du processeur (12 Mo par image en 4×), ce qui coûte cher.
 *
 * Trois contextes OpenGL partagent leurs textures : un contexte racine (jamais détruit), celui du
 * moteur et celui de l'écran (GLSurfaceView). En Vulkan, les textures sont des AHardwareBuffer
 * (voir reboy_vulkan.c). Si le téléphone ne sait pas faire, l'ancien chemin reprend la main.
 */
#ifndef REBOY_DIRECT_H
#define REBOY_DIRECT_H

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <stdbool.h>
#include <stdint.h>

/* Une affichée, une que l'écran finit de lire, une prête, une en cours d'écriture. */
#define DIRECT_SLOTS 4

/* Contexte racine, partagé par les autres. EGL_NO_CONTEXT si le téléphone refuse. */
EGLContext direct_root(void);
EGLDisplay direct_display(void);

/* Rend le contexte racine actif sur ce fil (et le réserve) ; à finir par direct_root_leave. */
bool direct_root_enter(void);
void direct_root_leave(void);

/*
 * Côté moteur. direct_take réserve une texture (-1 si l'écran les tient toutes), puis
 * direct_publish la montre ou direct_cancel la rend.
 * [wait] (Vulkan) attend la fin du dessin ; NULL en OpenGL, où [ready] suffit.
 */
int direct_take(void);
GLuint direct_texture(int slot);
void direct_set_texture(int slot, GLuint tex);
void direct_publish(int slot, unsigned w, unsigned h, GLsync ready, bool (*wait)(int slot));
void direct_cancel(int slot);

/* Copie [w]×[h] pixels de [fbo] dans une texture libre et la montre. Contexte du moteur actif. */
bool direct_blit(GLuint fbo, unsigned w, unsigned h, bool flip_y);

/* Relit la dernière image (RGBA, haut en premier) dans [out], w × h × 4 octets ; NULL : donne seulement la taille. */
bool direct_read(void *out, unsigned *w, unsigned *h);

/* Oublie toutes les images. Un contexte du groupe doit être actif. */
void direct_clear(void);

/* Côté écran (fil de GLSurfaceView). Renvoie la texture à dessiner, 0 s'il n'y en a pas. */
GLuint direct_acquire(unsigned *w, unsigned *h);
void direct_drawn(void);

#endif
