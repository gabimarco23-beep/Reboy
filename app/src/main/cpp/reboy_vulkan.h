/*
 * ReBoy : backend Vulkan hors écran (+ chargement de pilotes Turnip via libadrenotools).
 *
 * Permet à des cœurs libretro Vulkan (comme Azahar 3DS) de rendre avec Vulkan
 * et un pilote Mesa Turnip custom (.so extrait d'un .zip), puis de relire l'image
 * dans le tampon ARGB commun à ReBoy (shaders GLES, captures, Cast / ReBoy Remote).
 */
#ifndef REBOY_VULKAN_H
#define REBOY_VULKAN_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include "libretro.h"
#include "reboy_ring.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Configure le pilote Vulkan à charger au prochain lancement de cœur.
 * Chaînes vides pour driver_dir/driver_lib = pilote Vulkan système Android. */
void reboy_vk_set_driver(const char *hook_dir, const char *driver_dir, const char *driver_lib);

/* Indique si un pilote custom est actuellement configuré. */
bool reboy_vk_has_custom_driver(void);

/* Enregistre l'interface de négociation Vulkan envoyée par le cœur. */
void reboy_vk_set_negotiation(const void *iface);

/* Retourne l'interface retro_hw_render_interface_vulkan active (ou NULL). */
const void *reboy_vk_get_hw_interface(void);

/* Initialise Vulkan (instance, GPU, device via négociation, command buffer, fence). */
bool reboy_vk_init(void);

/* true si le contexte Vulkan est actif et prêt. */
bool reboy_vk_is_active(void);

/*
 * Fin d'une image du cœur. [copy] : demande à la carte graphique de copier l'image donnée par
 * set_image(), sans l'attendre ; elle sera rendue plus tard par reboy_vk_next_image.
 */
void reboy_vk_end_frame(unsigned width, unsigned height, bool flip_y, bool copy);

/* Prochaine image à montrer, valable jusqu'à la suivante ; false s'il n'y a rien de nouveau. [latest] : voir ring_pick. */
bool reboy_vk_next_image(bool latest, GpuImage *out);

/*
 * Affichage direct (voir reboy_direct.h) : l'image du cœur est copiée par la carte graphique dans un
 * AHardwareBuffer que l'écran lit en OpenGL. [set_direct] avant reboy_vk_init ; [direct_ready] après.
 * direct_frame s'appelle avant reboy_vk_end_frame ; false : cette carte ne sait pas faire.
 */
void reboy_vk_set_direct(bool on);
bool reboy_vk_direct_ready(void);
bool reboy_vk_direct_frame(unsigned width, unsigned height, bool flip_y);

/* Libère les ressources Vulkan de la session courante. */
void reboy_vk_teardown(void);

/* Nom du GPU / pilote actif (pour les logs et l'interface). */
const char *reboy_vk_active_gpu_name(void);

#ifdef __cplusplus
}
#endif

#endif /* REBOY_VULKAN_H */
