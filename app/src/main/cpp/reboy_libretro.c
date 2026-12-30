/*
 * ReBoy : petit « frontal » libretro.
 *
 * Les vrais moteurs (mGBA, SameBoy, melonDS) sont des cœurs libretro compilés en
 * bibliothèques .so. Ce fichier les charge avec dlopen, leur fournit ce dont ils ont besoin
 * (dossiers, options, image, son, touches) et expose le tout à Kotlin via JNI
 * (classe com.reboy.emulator.LibretroBridge).
 *
 * Un seul jeu tourne à la fois : l'état est global. Kotlin protège les appels par un verrou.
 */
#include <jni.h>
#include <dlfcn.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "libretro.h"
#include "reboy_direct.h"
#include "reboy_vulkan.h"
#include <EGL/egl.h>
#include <GLES3/gl3.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOG_TAG "ReBoyCore"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)
#else
#define LOGI(...) fprintf(stderr, __VA_ARGS__)
#define LOGE(...) fprintf(stderr, __VA_ARGS__)
#endif

/* ------------------------------------------------------------------ */
/* Fonctions du cœur                                                   */
/* ------------------------------------------------------------------ */

typedef struct {
    void *handle;
    char path[1024];
    void (*init)(void);
    void (*deinit)(void);
    unsigned (*api_version)(void);
    void (*get_system_info)(struct retro_system_info *);
    void (*get_system_av_info)(struct retro_system_av_info *);
    void (*set_environment)(retro_environment_t);
    void (*set_video_refresh)(retro_video_refresh_t);
    void (*set_audio_sample)(retro_audio_sample_t);
    void (*set_audio_sample_batch)(retro_audio_sample_batch_t);
    void (*set_input_poll)(retro_input_poll_t);
    void (*set_input_state)(retro_input_state_t);
    void (*set_controller_port_device)(unsigned, unsigned);
    void (*reset)(void);
    void (*run)(void);
    size_t (*serialize_size)(void);
    bool (*serialize)(void *, size_t);
    bool (*unserialize)(const void *, size_t);
    bool (*load_game)(const struct retro_game_info *);
    void (*unload_game)(void);
    void *(*get_memory_data)(unsigned);
    size_t (*get_memory_size)(unsigned);
} Core;

static Core core;
static bool core_initialized = false;
static bool game_loaded = false;

/* ------------------------------------------------------------------ */
/* Options déclarées par le cœur et valeurs choisies par ReBoy         */
/* ------------------------------------------------------------------ */

#define MAX_OPTIONS 256
typedef struct {
    char *key;
    char *default_value;
    char *values; /* valeurs séparées par '|' */
    char *chosen; /* valeur imposée par ReBoy, ou NULL */
} Option;

static Option options[MAX_OPTIONS];
static int option_count = 0;
static bool options_dirty = false;

static char system_dir[1024] = "";
static char save_dir[1024] = "";
static enum retro_pixel_format pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;

static char *dup_str(const char *s) { return s ? strdup(s) : NULL; }

static void clear_options(void) {
    for (int i = 0; i < option_count; i++) {
        free(options[i].key);
        free(options[i].default_value);
        free(options[i].values);
        free(options[i].chosen);
    }
    memset(options, 0, sizeof(options));
    option_count = 0;
}

static Option *find_option(const char *key) {
    for (int i = 0; i < option_count; i++)
        if (strcmp(options[i].key, key) == 0) return &options[i];
    return NULL;
}

static Option *add_option(const char *key) {
    Option *o = find_option(key);
    if (o) return o;
    if (option_count >= MAX_OPTIONS) return NULL;
    o = &options[option_count++];
    o->key = strdup(key);
    return o;
}

/* Ancienne forme : "Description; val1|val2|val3" (la première valeur est celle par défaut). */
static void declare_variables(const struct retro_variable *vars) {
    for (; vars && vars->key; vars++) {
        Option *o = add_option(vars->key);
        if (!o || !vars->value) continue;
        const char *list = strchr(vars->value, ';');
        list = list ? list + 1 : vars->value;
        while (*list == ' ') list++;
        free(o->values);
        o->values = strdup(list);
        free(o->default_value);
        const char *bar = strchr(list, '|');
        size_t n = bar ? (size_t)(bar - list) : strlen(list);
        o->default_value = strndup(list, n);
    }
}

static void declare_values(Option *o, const struct retro_core_option_value *values, const char *def) {
    size_t len = 1;
    for (int i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; i++) len += strlen(values[i].value) + 1;
    char *list = calloc(1, len);
    for (int i = 0; i < RETRO_NUM_CORE_OPTION_VALUES_MAX && values[i].value; i++) {
        if (i) strcat(list, "|");
        strcat(list, values[i].value);
    }
    free(o->values);
    o->values = list;
    free(o->default_value);
    o->default_value = dup_str(def ? def : values[0].value);
}

static void declare_v1(const struct retro_core_option_definition *defs) {
    for (; defs && defs->key; defs++) {
        Option *o = add_option(defs->key);
        if (o) declare_values(o, defs->values, defs->default_value);
    }
}

static void declare_v2(const struct retro_core_options_v2 *opts) {
    if (!opts) return;
    for (const struct retro_core_option_v2_definition *d = opts->definitions; d && d->key; d++) {
        Option *o = add_option(d->key);
        if (o) declare_values(o, d->values, d->default_value);
    }
}

/* ------------------------------------------------------------------ */
/* Rendu OpenGL ES (mkxp-z / RPG Maker) : le cœur dessine dans une     */
/* image hors écran, qu'on relit ensuite comme une image logicielle.   */
/* ------------------------------------------------------------------ */

static struct retro_hw_render_callback hw;
static bool hw_allowed = false; /* pour mkxp-z, Azahar, Citra et Mupen64Plus : les autres consoles restent logicielles */
static bool analog_dpad = false; /* 3DS : duplique la croix sur le Circle Pad (stick analogique gauche) */
static bool async_read = false; /* 3DS et N64 : l'image est relue sans attendre la carte graphique */
static bool vk_preferred = false; /* 3DS avec API = Vulkan */
static bool vk_requested = false; /* le cœur a demandé RETRO_HW_CONTEXT_VULKAN */
static bool hw_enabled = false;
static EGLDisplay egl_dpy = EGL_NO_DISPLAY;
static EGLContext egl_ctx = EGL_NO_CONTEXT;
static EGLSurface egl_surf = EGL_NO_SURFACE;
static GLuint hw_fbo = 0, hw_tex = 0, hw_depth = 0;
static unsigned hw_w = 0, hw_h = 0;
static uint8_t *hw_pixels = NULL;
static size_t hw_pixels_cap = 0;

/* Relecture sans attente (3DS, N64) : voir reboy_ring.h. Les autres moteurs OpenGL relisent l'image directement. */
typedef struct {
    GLuint pbo;
    GLsync done;
    size_t size;
    unsigned w, h;
} PackSlot;
static PackSlot pack_slots[READ_SLOTS];
static bool pack_unread[READ_SLOTS];
static bool pack_queued = false;
static int pack_next = 0, pack_calm = 0;
static bool pack_on = false;
static bool want_image = true;   /* faux pendant les images sautées de l'avance rapide */
static bool images_skipped = false; /* des images ont été sautées depuis la dernière montrée */
static bool direct_wanted = true;  /* réglage du joueur */
static bool direct_on = false;     /* le moteur sait montrer ses images sans les relire : voir reboy_direct.h */
static bool direct_frame = false;  /* l'image en cours part directement à l'écran */
static bool direct_shared = false; /* le contexte OpenGL du moteur partage ses textures avec l'écran */
static unsigned direct_w = 0, direct_h = 0;
static bool size_known = false;    /* 3DS : l'image hors écran suit la taille exacte de l'image */
static bool last_skipped = false; /* la dernière image dessinée par le cœur a été sautée */
static unsigned skipped_w = 0, skipped_h = 0;

/* Le contexte n'est actif que pendant un appel au cœur : les appels peuvent venir de fils différents. */
static void gl_bind(void) {
    if (egl_ctx != EGL_NO_CONTEXT && eglGetCurrentContext() != egl_ctx)
        if (!eglMakeCurrent(egl_dpy, egl_surf, egl_surf, egl_ctx)) LOGE("eglMakeCurrent : 0x%x", eglGetError());
}

static void gl_unbind(void) {
    if (egl_ctx != EGL_NO_CONTEXT) eglMakeCurrent(egl_dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
}

static uintptr_t hw_get_current_framebuffer(void) { return hw_fbo; }

static retro_proc_address_t hw_get_proc_address(const char *sym) {
    void *p = (void *)eglGetProcAddress(sym);
    if (!p) {
        static void *gles = NULL;
        if (!gles) gles = dlopen("libGLESv3.so", RTLD_NOW | RTLD_LOCAL);
        if (!gles) gles = dlopen("libGLESv2.so", RTLD_NOW | RTLD_LOCAL);
        if (gles) p = dlsym(gles, sym);
    }
    return (retro_proc_address_t)p;
}

static bool egl_create(int version) {
    if (egl_dpy == EGL_NO_DISPLAY) {
        egl_dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (egl_dpy == EGL_NO_DISPLAY || !eglInitialize(egl_dpy, NULL, NULL)) { LOGE("EGL indisponible"); return false; }
    }
    const EGLint cfg_attr[] = {
        EGL_RENDERABLE_TYPE, version >= 3 ? 0x40 /* EGL_OPENGL_ES3_BIT_KHR */ : EGL_OPENGL_ES2_BIT,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8,
        EGL_DEPTH_SIZE, 24, EGL_STENCIL_SIZE, 8,
        EGL_NONE,
    };
    EGLConfig cfg;
    EGLint n = 0;
    if (!eglChooseConfig(egl_dpy, cfg_attr, &cfg, 1, &n) || n < 1) return false;
    const EGLint ctx_attr[] = {EGL_CONTEXT_CLIENT_VERSION, version, EGL_NONE};
    direct_shared = false;
    if (async_read && direct_wanted && version >= 3 && direct_root() != EGL_NO_CONTEXT) {
        egl_ctx = eglCreateContext(egl_dpy, cfg, direct_root(), ctx_attr);
        direct_shared = egl_ctx != EGL_NO_CONTEXT;
    }
    if (egl_ctx == EGL_NO_CONTEXT) egl_ctx = eglCreateContext(egl_dpy, cfg, EGL_NO_CONTEXT, ctx_attr);
    if (egl_ctx == EGL_NO_CONTEXT) return false;
    const EGLint pb_attr[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    egl_surf = eglCreatePbufferSurface(egl_dpy, cfg, pb_attr);
    if (egl_surf == EGL_NO_SURFACE) {
        eglDestroyContext(egl_dpy, egl_ctx);
        egl_ctx = EGL_NO_CONTEXT;
        return false;
    }
    gl_bind();
    LOGI("Contexte OpenGL ES %d créé : %s", version, (const char *)glGetString(GL_VERSION));
    return true;
}

static bool hw_set(struct retro_hw_render_callback *cb) {
    if (!hw_allowed) return false;
    if (cb->context_type == RETRO_HW_CONTEXT_VULKAN) {
        LOGI("Rendu matériel Vulkan accepté (version demandée 0x%x)", cb->version_major);
        hw = *cb;
        vk_requested = true;
        hw_enabled = true;
        return true;
    }
    int version;
    switch (cb->context_type) {
#ifndef __ANDROID__
    case RETRO_HW_CONTEXT_OPENGL:
    case RETRO_HW_CONTEXT_OPENGL_CORE: version = 3; break; /* essais sur ordinateur : voir scripts/3ds-test */
#endif
    case RETRO_HW_CONTEXT_OPENGLES2: version = 2; break;
    case RETRO_HW_CONTEXT_OPENGLES3: version = 3; break;
    case RETRO_HW_CONTEXT_OPENGLES_VERSION: version = cb->version_major >= 3 ? 3 : 2; break;
    default:
        LOGI("Rendu matériel refusé (type %d)", (int)cb->context_type);
        return false; /* OpenGL de bureau… : pas sur Android */
    }
    vk_requested = false;
    if (egl_ctx == EGL_NO_CONTEXT && !egl_create(3) && !(version == 2 && egl_create(2))) {
        LOGE("Impossible de créer le contexte OpenGL ES");
        return false;
    }
    /* Le cœur demande d'abord ES 3.2, puis 3.1, puis 3.0 : on ne dit oui qu'à ce que le téléphone sait faire. */
    if (cb->context_type == RETRO_HW_CONTEXT_OPENGLES_VERSION) {
        int maj = 0, min = 0;
        const char *v = (const char *)glGetString(GL_VERSION); /* « OpenGL ES 3.2 … » */
        if (!v || sscanf(v, "OpenGL ES %d.%d", &maj, &min) != 2) return false;
        if (maj < (int)cb->version_major || (maj == (int)cb->version_major && min < (int)cb->version_minor)) return false;
    }
    cb->get_current_framebuffer = hw_get_current_framebuffer;
    cb->get_proc_address = hw_get_proc_address;
    hw = *cb;
    hw_enabled = true;
    return true;
}

/*
 * Image hors écran, puis context_reset. Azahar annonce 8000 × 4800 au plus : à cette taille l'image
 * prend 300 Mo et la carte graphique la parcourt à chaque image. On lui donne donc la taille
 * vraiment utilisée, que hw_grow ajuste quand la définition change.
 */
static void hw_setup_framebuffer(unsigned w, unsigned h) {
    if (!hw_enabled) return;
    if (vk_requested) {
        if (!reboy_vk_init()) {
            LOGE("Échec d'initialisation Vulkan");
            hw_enabled = false;
            return;
        }
        direct_on = reboy_vk_direct_ready();
        if (hw.context_reset) hw.context_reset();
        return;
    }
    gl_bind();
    hw_w = w ? w : 640;
    hw_h = h ? h : 480;
    GLint major = 0; /* reste à 0 en OpenGL ES 2, qui ne connaît pas cette question */
    glGetIntegerv(GL_MAJOR_VERSION, &major);
    while (glGetError() != GL_NO_ERROR) {}
    pack_on = async_read && major >= 3;
    direct_on = pack_on && direct_shared;
    if (pack_on) for (int i = 0; i < READ_SLOTS; i++) glGenBuffers(1, &pack_slots[i].pbo);
    glGenTextures(1, &hw_tex);
    glBindTexture(GL_TEXTURE_2D, hw_tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei)hw_w, (GLsizei)hw_h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    glGenFramebuffers(1, &hw_fbo);
    glBindFramebuffer(GL_FRAMEBUFFER, hw_fbo);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, hw_tex, 0);
    if (hw.depth || hw.stencil) {
        glGenRenderbuffers(1, &hw_depth);
        glBindRenderbuffer(GL_RENDERBUFFER, hw_depth);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, (GLsizei)hw_w, (GLsizei)hw_h);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, hw_depth);
    }
    GLenum status = glCheckFramebufferStatus(GL_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE) LOGE("Image hors écran incomplète : 0x%x", status);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    if (hw.context_reset) hw.context_reset();
}

/* Le jeu a changé la taille de son écran (Graphics.resize_screen) : on agrandit l'image hors écran. */
static void hw_grow(unsigned w, unsigned h) {
    if (vk_requested || !hw_fbo || w == 0 || h == 0) return;
    if (size_known ? (w == hw_w && h == hw_h) : (w <= hw_w && h <= hw_h)) return;
    if (size_known || w > hw_w) hw_w = w;
    if (size_known || h > hw_h) hw_h = h;
    GLint old_tex = 0, old_rb = 0;
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &old_tex);
    glGetIntegerv(GL_RENDERBUFFER_BINDING, &old_rb);
    glBindTexture(GL_TEXTURE_2D, hw_tex);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, (GLsizei)hw_w, (GLsizei)hw_h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    if (hw_depth) {
        glBindRenderbuffer(GL_RENDERBUFFER, hw_depth);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, (GLsizei)hw_w, (GLsizei)hw_h);
    }
    glBindTexture(GL_TEXTURE_2D, (GLuint)old_tex);
    glBindRenderbuffer(GL_RENDERBUFFER, (GLuint)old_rb);
    LOGI("Image hors écran : %ux%u", hw_w, hw_h);
}

static void hw_teardown(void) {
    if (egl_ctx != EGL_NO_CONTEXT) {
        gl_bind();
        if (direct_shared) direct_clear();
        if (hw_fbo) glDeleteFramebuffers(1, &hw_fbo);
        if (hw_tex) glDeleteTextures(1, &hw_tex);
        if (hw_depth) glDeleteRenderbuffers(1, &hw_depth);
        for (int i = 0; pack_on && i < READ_SLOTS; i++) {
            if (pack_slots[i].done) glDeleteSync(pack_slots[i].done);
            glDeleteBuffers(1, &pack_slots[i].pbo);
        }
        gl_unbind();
        eglDestroySurface(egl_dpy, egl_surf);
        eglDestroyContext(egl_dpy, egl_ctx);
    }
    egl_ctx = EGL_NO_CONTEXT;
    egl_surf = EGL_NO_SURFACE;
    hw_fbo = hw_tex = hw_depth = 0;
    memset(pack_slots, 0, sizeof(pack_slots));
    memset(pack_unread, 0, sizeof(pack_unread));
    pack_next = pack_calm = 0;
    pack_on = pack_queued = images_skipped = last_skipped = false;
    direct_on = direct_frame = direct_shared = false;
    direct_w = direct_h = 0;
    hw_enabled = false;
    vk_requested = false;
    reboy_vk_teardown();
    reboy_vk_set_negotiation(NULL);
    memset(&hw, 0, sizeof(hw));
}

/* ------------------------------------------------------------------ */
/* Image                                                               */
/* ------------------------------------------------------------------ */

static uint32_t *frame = NULL; /* ARGB 8888 */
static unsigned touch_w = 0, touch_h = 0; /* image du moteur, pour situer le stylet même sans relecture */
static unsigned frame_w = 0, frame_h = 0;
static size_t frame_cap = 0;

static bool ensure_frame(unsigned width, unsigned height) {
    size_t need = (size_t)width * height;
    if (need > frame_cap) {
        uint32_t *bigger = realloc(frame, need * sizeof(uint32_t));
        if (!bigger) return false;
        frame = bigger;
        frame_cap = need;
    }
    frame_w = touch_w = width;
    frame_h = touch_h = height;
    return true;
}

/* Copie l'image de la carte graphique dans [dst] (ARGB, haut de l'image en premier). Boucles vectorisables. */
static void convert_image(const GpuImage *img, uint32_t *dst_base) {
    const unsigned w = img->w, h = img->h;
    for (unsigned y = 0; y < h; y++) {
        const uint32_t *restrict src = img->pixels + (size_t)(img->flip_y ? h - 1 - y : y) * w;
        uint32_t *restrict dst = dst_base + (size_t)y * w;
        if (img->is_bgra) {
            for (unsigned x = 0; x < w; x++) dst[x] = 0xFF000000u | src[x];
        } else {
            for (unsigned x = 0; x < w; x++) {
                uint32_t px = src[x];
                dst[x] = 0xFF000000u | ((px & 0x000000FFu) << 16) | (px & 0x0000FF00u) | ((px >> 16) & 0x000000FFu);
            }
        }
    }
}

static bool pack_ready(int i) {
    PackSlot *s = &pack_slots[i];
    if (!s->done) return true;
    GLenum r = glClientWaitSync(s->done, 0, 0);
    if (r == GL_TIMEOUT_EXPIRED) return false;
    glDeleteSync(s->done);
    s->done = NULL;
    return true;
}

/* Demande la copie de l'image du cœur, sans l'attendre. */
static void pack_queue(unsigned width, unsigned height) {
    PackSlot *s = &pack_slots[pack_next];
    if (s->done) { glDeleteSync(s->done); s->done = NULL; }
    size_t need = (size_t)width * height * 4;
    glBindBuffer(GL_PIXEL_PACK_BUFFER, s->pbo);
    if (s->size != need) {
        glBufferData(GL_PIXEL_PACK_BUFFER, (GLsizeiptr)need, NULL, GL_STREAM_READ);
        s->size = need;
    }
    glReadPixels(0, 0, (GLsizei)width, (GLsizei)height, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
    s->done = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    glFlush();
    s->w = width;
    s->h = height;
    pack_unread[pack_next] = pack_queued = true;
    pack_next = (pack_next + 1) % READ_SLOTS;
}

/* Image dessinée par le cœur en OpenGL (RGBA, souvent la tête en bas). */
static void video_refresh_hw(unsigned width, unsigned height) {
    if (!hw_fbo || width == 0 || height == 0) return;
    if (width > hw_w) width = hw_w;
    if (height > hw_h) height = hw_h;
    if (direct_frame) {
        if (direct_blit(hw_fbo, width, height, hw.bottom_left_origin)) {
            direct_w = width;
            direct_h = height;
        } else {
            LOGE("Affichage direct impossible : retour à la relecture des images");
            direct_on = false;
        }
        return;
    }
    glBindFramebuffer(GL_FRAMEBUFFER, hw_fbo);
    glPixelStorei(GL_PACK_ALIGNMENT, 4);
    if (pack_on) {
        pack_queue(width, height);
        return;
    }
    size_t need = (size_t)width * height * 4;
    if (need > hw_pixels_cap) {
        uint8_t *bigger = realloc(hw_pixels, need);
        if (!bigger) return;
        hw_pixels = bigger;
        hw_pixels_cap = need;
    }
    if (!ensure_frame(width, height)) return;
    glReadPixels(0, 0, (GLsizei)width, (GLsizei)height, GL_RGBA, GL_UNSIGNED_BYTE, hw_pixels);
    convert_image(&(GpuImage){(const uint32_t *)hw_pixels, width, height, false, hw.bottom_left_origin}, frame);
}

/* Écrit dans [frame] la dernière image finie par la carte graphique (contexte OpenGL actif). */
static void hw_collect(void) {
    GpuImage img;
    if (reboy_vk_is_active()) {
        if (reboy_vk_next_image(images_skipped, &img) && ensure_frame(img.w, img.h)) convert_image(&img, frame);
    } else if (pack_on) {
        int i = ring_pick(pack_next, pack_unread, pack_queued, images_skipped, &pack_calm, pack_ready);
        pack_queued = false;
        if (i >= 0) {
            PackSlot *s = &pack_slots[i];
            glBindBuffer(GL_PIXEL_PACK_BUFFER, s->pbo);
            /* Attend la copie si elle n'est pas finie. */
            const void *px = glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, (GLsizeiptr)s->size, GL_MAP_READ_BIT);
            if (px && ensure_frame(s->w, s->h)) {
                img = (GpuImage){px, s->w, s->h, false, hw.bottom_left_origin};
                convert_image(&img, frame);
            }
            if (px) glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
            glBindBuffer(GL_PIXEL_PACK_BUFFER, 0);
        }
    }
    images_skipped = false;
}

static void video_refresh(const void *data, unsigned width, unsigned height, size_t pitch) {
    if (!data) { /* image identique à la précédente */
        if (want_image && last_skipped) {
            /* … mais la précédente, sautée, n'a jamais été montrée : elle est toujours sur la carte graphique. */
            data = RETRO_HW_FRAME_BUFFER_VALID;
            width = skipped_w;
            height = skipped_h;
        } else {
            if (reboy_vk_is_active()) reboy_vk_end_frame(width, height, false, false);
            return;
        }
    }
    if (data == RETRO_HW_FRAME_BUFFER_VALID) {
        last_skipped = !want_image;
        skipped_w = width;
        skipped_h = height;
    }
    if (data == RETRO_HW_FRAME_BUFFER_VALID) {
        if (width && height) {
            touch_w = width;
            touch_h = height;
        }
        if (reboy_vk_is_active()) {
            bool copy = want_image;
            if (want_image && direct_frame) {
                copy = false;
                if (reboy_vk_direct_frame(width, height, hw.bottom_left_origin)) {
                    direct_w = width;
                    direct_h = height;
                } else {
                    LOGE("Affichage direct impossible : retour à la relecture des images");
                    direct_on = false;
                }
            }
            reboy_vk_end_frame(width, height, hw.bottom_left_origin, copy);
        } else if (hw_enabled && want_image) {
            video_refresh_hw(width, height);
        }
        return;
    }
    if (!ensure_frame(width, height)) return;
    const uint8_t *src = data;
    for (unsigned y = 0; y < height; y++) {
        uint32_t *dst = frame + (size_t)y * width;
        const uint8_t *line = src + (size_t)y * pitch;
        switch (pixel_format) {
        case RETRO_PIXEL_FORMAT_XRGB8888: {
            const uint32_t *p = (const uint32_t *)line;
            for (unsigned x = 0; x < width; x++) dst[x] = 0xFF000000u | (p[x] & 0x00FFFFFFu);
            break;
        }
        case RETRO_PIXEL_FORMAT_RGB565: {
            const uint16_t *p = (const uint16_t *)line;
            for (unsigned x = 0; x < width; x++) {
                uint16_t c = p[x];
                uint32_t r = (c >> 11) & 0x1F, g = (c >> 5) & 0x3F, b = c & 0x1F;
                r = (r << 3) | (r >> 2); g = (g << 2) | (g >> 4); b = (b << 3) | (b >> 2);
                dst[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
            break;
        }
        default: { /* 0RGB1555 */
            const uint16_t *p = (const uint16_t *)line;
            for (unsigned x = 0; x < width; x++) {
                uint16_t c = p[x];
                uint32_t r = (c >> 10) & 0x1F, g = (c >> 5) & 0x1F, b = c & 0x1F;
                r = (r << 3) | (r >> 2); g = (g << 3) | (g >> 2); b = (b << 3) | (b >> 2);
                dst[x] = 0xFF000000u | (r << 16) | (g << 8) | b;
            }
            break;
        }
        }
    }
}

/* ------------------------------------------------------------------ */
/* Son : on accumule ce que produit le cœur, puis on le convertit en 48 kHz */
/* ------------------------------------------------------------------ */

#define OUT_RATE 48000.0
static int16_t *audio_in = NULL; /* stéréo entrelacé */
static size_t audio_in_frames = 0, audio_in_cap = 0;
static double audio_rate = 32768.0;
static double resample_pos = 0.0;
static volatile double current_fps = 60.0;

static void audio_push(const int16_t *data, size_t frames) {
    if (audio_in_frames + frames > audio_in_cap) {
        size_t cap = (audio_in_frames + frames) * 2;
        if (cap > 1 << 20) { audio_in_frames = 0; return; } /* sécurité : on jette */
        int16_t *bigger = realloc(audio_in, cap * 2 * sizeof(int16_t));
        if (!bigger) return;
        audio_in = bigger;
        audio_in_cap = cap;
    }
    memcpy(audio_in + audio_in_frames * 2, data, frames * 2 * sizeof(int16_t));
    audio_in_frames += frames;
}

static void audio_sample(int16_t left, int16_t right) {
    int16_t s[2] = {left, right};
    audio_push(s, 1);
}

static size_t audio_sample_batch(const int16_t *data, size_t frames) {
    audio_push(data, frames);
    return frames;
}

/* ------------------------------------------------------------------ */
/* Touches et écran tactile                                            */
/* ------------------------------------------------------------------ */

static volatile uint32_t buttons = 0; /* bits RETRO_DEVICE_ID_JOYPAD_* */
static volatile int16_t analog_lx = 0, analog_ly = 0; /* stick analogique gauche (Circle Pad 3DS) */
static volatile int16_t analog_rx = 0, analog_ry = 0; /* stick analogique droit (stick C de la New 3DS) */
static volatile int touch_x = 0, touch_y = 0, touch_down = 0;

/*
 * Capteurs de mouvement du téléphone, dans le repère du joueur qui regarde l'écran
 * (x+ vers la droite, y+ vers le haut, z+ vers le joueur), écrits par Kotlin (MotionSensors).
 * Accéléromètre en g (posé à plat : 0, 0, 1), gyroscope en radians par seconde.
 */
static volatile float accel[3] = {0, 0, 1}, gyro[3] = {0, 0, 0};
static volatile bool has_accel = false, has_gyro = false;
static volatile bool motion_read = false; /* le jeu a lu un capteur depuis nativeTakeMotionUse */
static bool motion_3ds = false;           /* Azahar : repère de la 3DS, voir get_sensor_input */

/* Clavier (utilisé par mkxp-z / RPG Maker pour les champs de saisie de nom/texte). */
#define KB_QUEUE_CAP 64
typedef struct {
    unsigned keycode;
    uint32_t unicode;
    uint16_t mods;
    bool down;
} KbEvent;
static retro_keyboard_event_t kb_cb = NULL;
static uint8_t key_states[RETROK_LAST];
static uint8_t key_down_this_frame[RETROK_LAST];
static uint8_t key_pending_up[RETROK_LAST];
static KbEvent kb_queue[KB_QUEUE_CAP];
static int kb_head = 0, kb_tail = 0;
static pthread_mutex_t kb_mutex = PTHREAD_MUTEX_INITIALIZER;

static void kb_flush(void) {
    /* Relâche d'abord les touches dont le « up » avait été différé à la frame suivante. */
    for (int k = 0; k < RETROK_LAST; k++) {
        key_down_this_frame[k] = 0;
        if (key_pending_up[k]) {
            key_pending_up[k] = 0;
            key_states[k] = 0;
            if (kb_cb) kb_cb(false, (unsigned)k, 0, 0);
        }
    }
    pthread_mutex_lock(&kb_mutex);
    while (kb_head != kb_tail) {
        KbEvent ev = kb_queue[kb_tail];
        kb_tail = (kb_tail + 1) % KB_QUEUE_CAP;
        pthread_mutex_unlock(&kb_mutex);
        if (ev.keycode < RETROK_LAST) {
            if (ev.down) {
                key_pending_up[ev.keycode] = 0;
                key_down_this_frame[ev.keycode] = 1;
                key_states[ev.keycode] = 1;
                if (kb_cb) kb_cb(true, ev.keycode, ev.unicode, ev.mods);
            } else if (key_down_this_frame[ev.keycode]) {
                /* Garde la touche appuyée au moins 1 frame complète pour que triggerex? la voie. */
                key_pending_up[ev.keycode] = 1;
            } else {
                key_states[ev.keycode] = 0;
                if (kb_cb) kb_cb(false, ev.keycode, ev.unicode, ev.mods);
            }
        }
        pthread_mutex_lock(&kb_mutex);
    }
    pthread_mutex_unlock(&kb_mutex);
}

static void kb_clear(void) {
    pthread_mutex_lock(&kb_mutex);
    kb_head = kb_tail = 0;
    memset(key_states, 0, sizeof(key_states));
    memset(key_down_this_frame, 0, sizeof(key_down_this_frame));
    memset(key_pending_up, 0, sizeof(key_pending_up));
    kb_cb = NULL;
    pthread_mutex_unlock(&kb_mutex);
}

static bool set_sensor_state(unsigned port, enum retro_sensor_action action, unsigned rate) {
    (void)rate;
    if (port != 0) return false;
    switch (action) {
    case RETRO_SENSOR_ACCELEROMETER_ENABLE: return has_accel;
    case RETRO_SENSOR_GYROSCOPE_ENABLE: return has_gyro;
    case RETRO_SENSOR_ACCELEROMETER_DISABLE:
    case RETRO_SENSOR_GYROSCOPE_DISABLE: return true;
    default: return false;
    }
}

static float get_sensor_input(unsigned port, unsigned id) {
    if (port != 0 || id > RETRO_SENSOR_GYROSCOPE_Z) return 0;
    motion_read = true;
    if (motion_3ds) {
        /*
         * Azahar recopie les valeurs telles quelles dans le repère de la 3DS au lieu de convertir
         * celui de libretro : x+ vers la gauche, y+ sort de l'écran, z+ vers le haut, et son
         * accéléromètre donne la direction de la gravité (posée à plat : 0, -1, 0).
         */
        switch (id) {
        case RETRO_SENSOR_ACCELEROMETER_X: return accel[0];
        case RETRO_SENSOR_ACCELEROMETER_Y: return -accel[2];
        case RETRO_SENSOR_ACCELEROMETER_Z: return -accel[1];
        case RETRO_SENSOR_GYROSCOPE_X: return -gyro[0];
        case RETRO_SENSOR_GYROSCOPE_Y: return gyro[2];
        default: return gyro[1];
        }
    }
    return id <= RETRO_SENSOR_ACCELEROMETER_Z ? accel[id] : gyro[id - RETRO_SENSOR_GYROSCOPE_X];
}

static void input_poll(void) {}

static int16_t input_state(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port != 0) return 0;
    switch (device) {
    case RETRO_DEVICE_JOYPAD:
        if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return (int16_t)buttons;
        return (buttons >> id) & 1;
    case RETRO_DEVICE_ANALOG:
        if (index == RETRO_DEVICE_INDEX_ANALOG_LEFT) {
            int16_t ax = analog_lx, ay = analog_ly;
            if (ax != 0 || ay != 0) {
                if (id == RETRO_DEVICE_ID_ANALOG_X) return ax;
                if (id == RETRO_DEVICE_ID_ANALOG_Y) return ay;
            }
            if (analog_dpad) {
                if (id == RETRO_DEVICE_ID_ANALOG_X) {
                    int left = (buttons >> RETRO_DEVICE_ID_JOYPAD_LEFT) & 1;
                    int right = (buttons >> RETRO_DEVICE_ID_JOYPAD_RIGHT) & 1;
                    return (int16_t)((right - left) * 0x7FFF);
                }
                if (id == RETRO_DEVICE_ID_ANALOG_Y) {
                    int up = (buttons >> RETRO_DEVICE_ID_JOYPAD_UP) & 1;
                    int down = (buttons >> RETRO_DEVICE_ID_JOYPAD_DOWN) & 1;
                    return (int16_t)((down - up) * 0x7FFF);
                }
            }
        } else if (index == RETRO_DEVICE_INDEX_ANALOG_RIGHT) {
            if (id == RETRO_DEVICE_ID_ANALOG_X) return analog_rx;
            if (id == RETRO_DEVICE_ID_ANALOG_Y) return analog_ry;
        }
        return 0;
    case RETRO_DEVICE_POINTER:
        if (index != 0) return 0;
        switch (id) {
        case RETRO_DEVICE_ID_POINTER_PRESSED: return touch_down;
        case RETRO_DEVICE_ID_POINTER_COUNT: return touch_down ? 1 : 0;
        case RETRO_DEVICE_ID_POINTER_X:
            return touch_w ? (int16_t)((touch_x * 2 + 1) * 0x7FFF / (int)touch_w - 0x7FFF) : 0;
        case RETRO_DEVICE_ID_POINTER_Y:
            return touch_h ? (int16_t)((touch_y * 2 + 1) * 0x7FFF / (int)touch_h - 0x7FFF) : 0;
        }
        return 0;
    case RETRO_DEVICE_MOUSE:
        if (id == RETRO_DEVICE_ID_MOUSE_LEFT) return touch_down;
        return 0;
    case RETRO_DEVICE_KEYBOARD:
        return (id < RETROK_LAST) ? key_states[id] : 0;
    }
    return 0;
}

/* ------------------------------------------------------------------ */
/* Environnement : les questions que le cœur pose au frontal           */
/* ------------------------------------------------------------------ */

static void core_log(enum retro_log_level level, const char *fmt, ...) {
    /* Coupe le bruit DEBUG (traces WASI fichier par fichier dans mkxp-z). */
    if (level < RETRO_LOG_INFO) return;
    va_list ap;
    va_start(ap, fmt);
#ifdef __ANDROID__
    int prio = level >= RETRO_LOG_ERROR ? ANDROID_LOG_ERROR : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_vprint(prio, LOG_TAG, fmt, ap);
#else
    (void)level;
    vfprintf(stderr, fmt, ap);
#endif
    va_end(ap);
}

static bool environment(unsigned cmd, void *data) {
    switch (cmd) {
    case RETRO_ENVIRONMENT_GET_CAN_DUPE:
        *(bool *)data = true;
        return true;
    case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
        pixel_format = *(const enum retro_pixel_format *)data;
        return pixel_format <= RETRO_PIXEL_FORMAT_RGB565;
    case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        *(const char **)data = system_dir;
        return true;
    case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
        *(const char **)data = save_dir;
        return true;
    case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
        ((struct retro_log_callback *)data)->log = core_log;
        return true;
    case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
        return true;
    case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
        *(unsigned *)data = 2;
        return true;
    case RETRO_ENVIRONMENT_SET_VARIABLES:
        declare_variables(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        declare_v1(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL:
        declare_v1(((const struct retro_core_options_intl *)data)->us);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        declare_v2(data);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL:
        declare_v2(((const struct retro_core_options_v2_intl *)data)->us);
        return true;
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_DISPLAY:
    case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_UPDATE_DISPLAY_CALLBACK:
        return true;
    case RETRO_ENVIRONMENT_GET_VARIABLE: {
        struct retro_variable *var = data;
        Option *o = var->key ? find_option(var->key) : NULL;
        if (!o) return false;
        var->value = o->chosen ? o->chosen : o->default_value;
        return var->value != NULL;
    }
    case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
        *(bool *)data = options_dirty;
        options_dirty = false;
        return true;
    case RETRO_ENVIRONMENT_SET_GEOMETRY: {
        const struct retro_game_geometry *g = data;
        if (size_known) hw_grow(g->base_width, g->base_height);
        else hw_grow(g->max_width, g->max_height);
        return true;
    }
    case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: {
        const struct retro_system_av_info *av = data;
        if (size_known) hw_grow(av->geometry.base_width, av->geometry.base_height);
        else hw_grow(av->geometry.max_width, av->geometry.max_height);
        if (av->timing.fps > 0) current_fps = av->timing.fps;
        if (av->timing.sample_rate > 0 && av->timing.sample_rate != audio_rate) {
            audio_rate = av->timing.sample_rate;
            audio_in_frames = 0;
            resample_pos = 0;
        }
        return true;
    }
    case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
    case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
    case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
    case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
    case RETRO_ENVIRONMENT_SET_MEMORY_MAPS:
    case RETRO_ENVIRONMENT_SET_SUBSYSTEM_INFO:
    case RETRO_ENVIRONMENT_SET_SUPPORT_ACHIEVEMENTS:
    case RETRO_ENVIRONMENT_SET_SERIALIZATION_QUIRKS:
        return true;
    case RETRO_ENVIRONMENT_GET_LANGUAGE:
        *(unsigned *)data = RETRO_LANGUAGE_ENGLISH;
        return true;
    case RETRO_ENVIRONMENT_GET_SENSOR_INTERFACE: {
        struct retro_sensor_interface *sensors = data;
        sensors->set_sensor_state = set_sensor_state;
        sensors->get_sensor_input = get_sensor_input;
        return true;
    }
    case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK: {
        const struct retro_keyboard_callback *k = data;
        pthread_mutex_lock(&kb_mutex);
        kb_cb = k ? k->callback : NULL;
        pthread_mutex_unlock(&kb_mutex);
        return true;
    }
    case RETRO_ENVIRONMENT_SET_HW_RENDER:
        return hw_set(data);
    case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
        if (!hw_allowed) return false;
        *(unsigned *)data = vk_preferred ? RETRO_HW_CONTEXT_VULKAN : RETRO_HW_CONTEXT_OPENGLES3;
        return true;
    case RETRO_ENVIRONMENT_GET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_SUPPORT: {
        struct retro_hw_render_context_negotiation_interface *iface = data;
        if (!iface) return false;
        if (iface->interface_type == RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN)
            iface->interface_version = 1;
        else
            iface->interface_version = 0;
        return true;
    }
    case RETRO_ENVIRONMENT_SET_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE: {
        const struct retro_hw_render_context_negotiation_interface *iface = data;
        if (iface && iface->interface_type == RETRO_HW_RENDER_CONTEXT_NEGOTIATION_INTERFACE_VULKAN) {
            reboy_vk_set_negotiation(data);
            return true;
        }
        return false;
    }
    case RETRO_ENVIRONMENT_GET_HW_RENDER_INTERFACE: {
        const void *vk_if = reboy_vk_get_hw_interface();
        if (!vk_if) return false;
        *(const void **)data = vk_if;
        return true;
    }
    default:
        return false;
    }
}

/* ------------------------------------------------------------------ */
/* Chargement du cœur                                                  */
/* ------------------------------------------------------------------ */

#define LOAD_SYM(field, name)                                         \
    do {                                                              \
        *(void **)&core.field = dlsym(core.handle, name);             \
        if (!core.field) { LOGE("Symbole manquant : %s", name); return false; } \
    } while (0)

static bool open_core(const char *path) {
    if (core.handle && strcmp(core.path, path) == 0) return true;
    /* On ne ferme jamais un cœur déjà ouvert : beaucoup de cœurs supportent mal dlclose. */
    void *h = dlopen(path, RTLD_NOW | RTLD_LOCAL);
    if (!h) { LOGE("dlopen %s : %s", path, dlerror()); return false; }
    memset(&core, 0, sizeof(core));
    core.handle = h;
    strncpy(core.path, path, sizeof(core.path) - 1);
    LOAD_SYM(init, "retro_init");
    LOAD_SYM(deinit, "retro_deinit");
    LOAD_SYM(api_version, "retro_api_version");
    LOAD_SYM(get_system_info, "retro_get_system_info");
    LOAD_SYM(get_system_av_info, "retro_get_system_av_info");
    LOAD_SYM(set_environment, "retro_set_environment");
    LOAD_SYM(set_video_refresh, "retro_set_video_refresh");
    LOAD_SYM(set_audio_sample, "retro_set_audio_sample");
    LOAD_SYM(set_audio_sample_batch, "retro_set_audio_sample_batch");
    LOAD_SYM(set_input_poll, "retro_set_input_poll");
    LOAD_SYM(set_input_state, "retro_set_input_state");
    LOAD_SYM(set_controller_port_device, "retro_set_controller_port_device");
    LOAD_SYM(reset, "retro_reset");
    LOAD_SYM(run, "retro_run");
    LOAD_SYM(serialize_size, "retro_serialize_size");
    LOAD_SYM(serialize, "retro_serialize");
    LOAD_SYM(unserialize, "retro_unserialize");
    LOAD_SYM(load_game, "retro_load_game");
    LOAD_SYM(unload_game, "retro_unload_game");
    LOAD_SYM(get_memory_data, "retro_get_memory_data");
    LOAD_SYM(get_memory_size, "retro_get_memory_size");
    return true;
}

static void shutdown_core(void) {
    if (!vk_requested) gl_bind();
    /* Dans cet ordre : Azahar plante en OpenGL si on lui retire la carte graphique après avoir fermé le jeu. */
    if (hw_enabled && hw.context_destroy) hw.context_destroy();
    if (game_loaded) { core.unload_game(); game_loaded = false; }
    if (core_initialized) { core.deinit(); core_initialized = false; }
    hw_teardown();
    clear_options();
    audio_in_frames = 0;
    resample_pos = 0;
    buttons = 0;
    analog_lx = analog_ly = 0;
    touch_down = 0;
    accel[0] = accel[1] = 0;
    accel[2] = 1;
    gyro[0] = gyro[1] = gyro[2] = 0;
    motion_read = false;
    kb_clear();
    frame_w = frame_h = touch_w = touch_h = 0;
}

/* ------------------------------------------------------------------ */
/* JNI                                                                 */
/* ------------------------------------------------------------------ */

#define JNI(name) Java_com_reboy_emulator_LibretroBridge_##name

static void copy_jstring(JNIEnv *env, jstring s, char *out, size_t cap) {
    const char *c = (*env)->GetStringUTFChars(env, s, NULL);
    strncpy(out, c, cap - 1);
    out[cap - 1] = 0;
    (*env)->ReleaseStringUTFChars(env, s, c);
}

/** Configure le pilote Vulkan (libadrenotools) avant nativeInit. */
JNIEXPORT void JNICALL JNI(nativeSetGpuDriver)(JNIEnv *env, jclass cls, jstring jhook, jstring jdir, jstring jlib, jboolean prefer_vk) {
    (void)cls;
    char hook[1024], dir[1024], lib[256];
    copy_jstring(env, jhook, hook, sizeof(hook));
    copy_jstring(env, jdir, dir, sizeof(dir));
    copy_jstring(env, jlib, lib, sizeof(lib));
    reboy_vk_set_driver(hook, dir, lib);
    vk_preferred = prefer_vk == JNI_TRUE;
}

/** Nom du GPU Vulkan actif (vide si OpenGL ES / logiciel). */
JNIEXPORT jstring JNICALL JNI(nativeActiveGpu)(JNIEnv *env, jclass cls) {
    (void)cls;
    return (*env)->NewStringUTF(env, reboy_vk_is_active() ? reboy_vk_active_gpu_name() : "");
}

JNIEXPORT jboolean JNICALL JNI(nativeInit)(JNIEnv *env, jclass cls, jstring jpath, jstring jsystem, jstring jsave) {
    (void)cls;
    char path[1024];
    copy_jstring(env, jpath, path, sizeof(path));
    copy_jstring(env, jsystem, system_dir, sizeof(system_dir));
    copy_jstring(env, jsave, save_dir, sizeof(save_dir));
    shutdown_core();
    /* Seulement le nom du fichier : le dossier de l'appli ne compte pas */
    const char *name = strrchr(path, '/');
    name = name ? name + 1 : path;
    analog_dpad = strstr(name, "azahar") != NULL || strstr(name, "citra") != NULL;
    async_read = analog_dpad || strstr(name, "mupen64plus") != NULL;
    hw_allowed = async_read || strstr(name, "mkxp") != NULL;
    motion_3ds = analog_dpad;
    size_known = analog_dpad;
    if (!open_core(path)) return JNI_FALSE;
    if (core.api_version() != RETRO_API_VERSION) { LOGE("Version d'API libretro inattendue"); return JNI_FALSE; }
    pixel_format = RETRO_PIXEL_FORMAT_0RGB1555;
    core.set_environment(environment);
    core.set_video_refresh(video_refresh);
    core.set_audio_sample(audio_sample);
    core.set_audio_sample_batch(audio_sample_batch);
    core.set_input_poll(input_poll);
    core.set_input_state(input_state);
    core.init();
    core_initialized = true;
    return JNI_TRUE;
}

/** { nom, version, extensions, "1" si le cœur veut le chemin du fichier plutôt que son contenu } */
JNIEXPORT jobjectArray JNICALL JNI(nativeSystemInfo)(JNIEnv *env, jclass cls) {
    (void)cls;
    struct retro_system_info info;
    memset(&info, 0, sizeof(info));
    core.get_system_info(&info);
    jobjectArray arr = (*env)->NewObjectArray(env, 4, (*env)->FindClass(env, "java/lang/String"), NULL);
    (*env)->SetObjectArrayElement(env, arr, 0, (*env)->NewStringUTF(env, info.library_name ? info.library_name : ""));
    (*env)->SetObjectArrayElement(env, arr, 1, (*env)->NewStringUTF(env, info.library_version ? info.library_version : ""));
    (*env)->SetObjectArrayElement(env, arr, 2, (*env)->NewStringUTF(env, info.valid_extensions ? info.valid_extensions : ""));
    (*env)->SetObjectArrayElement(env, arr, 3, (*env)->NewStringUTF(env, info.need_fullpath ? "1" : "0"));
    return arr;
}

/** Une entrée par option : "clé \t valeur par défaut \t val1|val2|…" */
JNIEXPORT jobjectArray JNICALL JNI(nativeOptions)(JNIEnv *env, jclass cls) {
    (void)cls;
    jobjectArray arr = (*env)->NewObjectArray(env, option_count, (*env)->FindClass(env, "java/lang/String"), NULL);
    for (int i = 0; i < option_count; i++) {
        const Option *o = &options[i];
        size_t len = strlen(o->key) + (o->default_value ? strlen(o->default_value) : 0) + (o->values ? strlen(o->values) : 0) + 3;
        char *line = malloc(len);
        snprintf(line, len, "%s\t%s\t%s", o->key, o->default_value ? o->default_value : "", o->values ? o->values : "");
        (*env)->SetObjectArrayElement(env, arr, i, (*env)->NewStringUTF(env, line));
        free(line);
    }
    return arr;
}

JNIEXPORT void JNICALL JNI(nativeSetOption)(JNIEnv *env, jclass cls, jstring jkey, jstring jvalue) {
    (void)cls;
    char key[256], value[256];
    copy_jstring(env, jkey, key, sizeof(key));
    copy_jstring(env, jvalue, value, sizeof(value));
    Option *o = add_option(key);
    if (!o) return;
    if (o->chosen && strcmp(o->chosen, value) == 0) return;
    free(o->chosen);
    o->chosen = strdup(value);
    options_dirty = true;
}

static uint8_t *read_file(const char *path, size_t *size) {
    FILE *f = fopen(path, "rb");
    if (!f) return NULL;
    fseek(f, 0, SEEK_END);
    long n = ftell(f);
    fseek(f, 0, SEEK_SET);
    uint8_t *buf = n > 0 ? malloc((size_t)n) : NULL;
    if (buf && fread(buf, 1, (size_t)n, f) != (size_t)n) { free(buf); buf = NULL; }
    fclose(f);
    *size = buf ? (size_t)n : 0;
    return buf;
}

static uint8_t *rom_data = NULL;

/** Charge le jeu. Renvoie { images par seconde, fréquence du son, largeur, hauteur } ou null. */
JNIEXPORT jdoubleArray JNICALL JNI(nativeLoadGame)(JNIEnv *env, jclass cls, jstring jrom) {
    (void)cls;
    if (!core_initialized) return NULL;
    char rom[1024];
    copy_jstring(env, jrom, rom, sizeof(rom));

    struct retro_system_info sys;
    memset(&sys, 0, sizeof(sys));
    core.get_system_info(&sys);

    struct retro_game_info game;
    memset(&game, 0, sizeof(game));
    game.path = rom;
    free(rom_data);
    rom_data = NULL;
    if (!sys.need_fullpath) {
        size_t size = 0;
        rom_data = read_file(rom, &size);
        if (!rom_data) { LOGE("Lecture impossible : %s", rom); return NULL; }
        game.data = rom_data;
        game.size = size;
    }
    if (!vk_requested) gl_bind();
    if (!core.load_game(&game)) { LOGE("Le cœur refuse le jeu"); if (!vk_requested) gl_unbind(); return NULL; }
    game_loaded = true;
    core.set_controller_port_device(0, RETRO_DEVICE_JOYPAD);

    struct retro_system_av_info av;
    memset(&av, 0, sizeof(av));
    core.get_system_av_info(&av);
    if (size_known) hw_setup_framebuffer(av.geometry.base_width, av.geometry.base_height);
    else hw_setup_framebuffer(av.geometry.max_width, av.geometry.max_height);
    if (!vk_requested) gl_unbind();
    if (vk_requested && !reboy_vk_is_active()) return NULL;
    audio_rate = av.timing.sample_rate > 0 ? av.timing.sample_rate : 32768.0;
    current_fps = av.timing.fps > 0 ? av.timing.fps : 60.0;
    resample_pos = 0;
    audio_in_frames = 0;

    jdouble out[4] = {av.timing.fps > 0 ? av.timing.fps : 60.0, audio_rate, av.geometry.base_width, av.geometry.base_height};
    jdoubleArray arr = (*env)->NewDoubleArray(env, 4);
    (*env)->SetDoubleArrayRegion(env, arr, 0, 4, out);
    return arr;
}

/** Fait avancer le jeu d'une image et copie le résultat (ARGB) dans [pixels] (largeur w, hauteur h). */
JNIEXPORT void JNICALL JNI(nativeRunFrame)(JNIEnv *env, jclass cls, jintArray jpixels, jint w, jint h, jboolean copy) {
    (void)cls;
    if (!game_loaded) return;
    kb_flush();
    if (!vk_requested) gl_bind();
    want_image = copy;
    core.run();
    if (copy) hw_collect();
    else images_skipped = true;
    if (!vk_requested) gl_unbind();
    if (!copy || !frame || frame_w == 0) return;
    jint *dst = (*env)->GetPrimitiveArrayCritical(env, jpixels, NULL);
    if (!dst) return;
    unsigned uw = (unsigned)w, uh = (unsigned)h;
    if (frame_w == uw && frame_h == uh) {
        memcpy(dst, frame, (size_t)uw * uh * sizeof(uint32_t));
    } else if (frame_w > uw || frame_h > uh) {
        /* Image plus grande que le tampon (ex. 3DS en résolution 2×/3× changée en cours de partie) : réduction propre. */
        for (unsigned y = 0; y < uh; y++) {
            const uint32_t *src = frame + (size_t)((y * frame_h) / uh) * frame_w;
            uint32_t *row = (uint32_t *)dst + (size_t)y * uw;
            for (unsigned x = 0; x < uw; x++) row[x] = src[(x * frame_w) / uw];
        }
    } else {
        /* Image plus petite ou égale : centrée (RPG Maker VX : 544 × 416 dans 640 × 480) */
        size_t off = (size_t)((uh - frame_h) / 2) * uw + (uw - frame_w) / 2;
        for (unsigned y = 0; y < frame_h; y++) memcpy(dst + off + (size_t)y * uw, frame + (size_t)y * frame_w, frame_w * sizeof(uint32_t));
    }
    (*env)->ReleasePrimitiveArrayCritical(env, jpixels, dst, 0);
}

/* ---- Affichage direct : voir reboy_direct.h ---- */

/** Autorise l'affichage direct ; à donner avant nativeInit. */
JNIEXPORT void JNICALL JNI(nativeSetDirect)(JNIEnv *env, jclass cls, jboolean on) {
    (void)env; (void)cls;
    direct_wanted = on == JNI_TRUE;
    reboy_vk_set_direct(direct_wanted);
}

/** Vrai si le moteur peut montrer ses images sans les relire. */
JNIEXPORT jboolean JNICALL JNI(nativeDirectReady)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return game_loaded && direct_on ? JNI_TRUE : JNI_FALSE;
}

/** Fait avancer le jeu d'une image, envoyée droit à l'écran. Renvoie largeur << 32 | hauteur, 0 si rien de nouveau. */
JNIEXPORT jlong JNICALL JNI(nativeRunDirect)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (!game_loaded || !direct_on) return 0;
    kb_flush();
    if (!vk_requested) gl_bind();
    want_image = direct_frame = true;
    direct_w = direct_h = 0;
    core.run();
    direct_frame = false;
    /* Si la relecture reprend, elle doit partir de la dernière image demandée. */
    images_skipped = true;
    if (!vk_requested) gl_unbind();
    return ((jlong)direct_w << 32) | direct_h;
}

/** Taille (largeur << 32 | hauteur) de la dernière image envoyée à l'écran, 0 s'il n'y en a pas. */
JNIEXPORT jlong JNICALL JNI(nativeDirectSize)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    unsigned w = 0, h = 0;
    return direct_read(NULL, &w, &h) ? ((jlong)w << 32) | h : 0;
}

/** Relit cette image (ARGB) pour une capture ; [pixels] doit avoir exactement sa taille. */
JNIEXPORT jboolean JNICALL JNI(nativeDirectRead)(JNIEnv *env, jclass cls, jintArray jpixels) {
    (void)cls;
    unsigned w = 0, h = 0;
    if (!direct_read(NULL, &w, &h) || (size_t)(*env)->GetArrayLength(env, jpixels) != (size_t)w * h) return JNI_FALSE;
    uint32_t *px = malloc((size_t)w * h * 4);
    if (!px) return JNI_FALSE;
    bool ok = direct_read(px, &w, &h);
    if (ok) {
        for (size_t i = 0; i < (size_t)w * h; i++)
            px[i] = 0xFF000000u | ((px[i] & 0xFFu) << 16) | (px[i] & 0xFF00u) | ((px[i] >> 16) & 0xFFu);
        (*env)->SetIntArrayRegion(env, jpixels, 0, (jsize)(w * h), (const jint *)px);
    }
    free(px);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/** Rend actif sur ce fil le contexte dont celui de l'écran doit partager les textures. */
JNIEXPORT jboolean JNICALL JNI(nativeShareBegin)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return direct_root_enter() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI(nativeShareEnd)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    direct_root_leave();
}

/** Fil de l'écran : texture à dessiner, avec sa taille dans [size] ; 0 s'il n'y en a pas. */
JNIEXPORT jint JNICALL JNI(nativeDirectAcquire)(JNIEnv *env, jclass cls, jintArray size) {
    (void)cls;
    unsigned w = 0, h = 0;
    GLuint tex = direct_acquire(&w, &h);
    if (tex) (*env)->SetIntArrayRegion(env, size, 0, 2, (const jint[]){(jint)w, (jint)h});
    return (jint)tex;
}

/** Fil de l'écran : le dessin de cette texture vient d'être demandé. */
JNIEXPORT void JNICALL JNI(nativeDirectDrawn)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    direct_drawn();
}

/** Son produit depuis le dernier appel, converti en stéréo 48 kHz. */
JNIEXPORT jshortArray JNICALL JNI(nativeDrainAudio)(JNIEnv *env, jclass cls) {
    (void)cls;
    if (audio_in_frames < 2) return NULL;
    double ratio = audio_rate / OUT_RATE;
    size_t max_out = (size_t)((audio_in_frames - resample_pos) / ratio) + 2;
    int16_t *out = malloc(max_out * 2 * sizeof(int16_t));
    if (!out) return NULL;
    size_t n = 0;
    while (resample_pos + 1 < (double)audio_in_frames && n < max_out) {
        size_t i = (size_t)resample_pos;
        double f = resample_pos - (double)i;
        const int16_t *a = audio_in + i * 2, *b = a + 2;
        out[n * 2] = (int16_t)(a[0] + (b[0] - a[0]) * f);
        out[n * 2 + 1] = (int16_t)(a[1] + (b[1] - a[1]) * f);
        n++;
        resample_pos += ratio;
    }
    size_t consumed = (size_t)resample_pos;
    if (consumed > audio_in_frames) consumed = audio_in_frames;
    memmove(audio_in, audio_in + consumed * 2, (audio_in_frames - consumed) * 2 * sizeof(int16_t));
    audio_in_frames -= consumed;
    resample_pos -= (double)consumed;

    jshortArray arr = (*env)->NewShortArray(env, (jsize)(n * 2));
    (*env)->SetShortArrayRegion(env, arr, 0, (jsize)(n * 2), out);
    free(out);
    return arr;
}

/** Images par seconde actuelles (un jeu RPG Maker peut changer Graphics.frame_rate en cours de partie). */
JNIEXPORT jdouble JNICALL JNI(nativeFps)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return current_fps;
}

JNIEXPORT void JNICALL JNI(nativeSetButtons)(JNIEnv *env, jclass cls, jint mask) {
    (void)env; (void)cls;
    buttons = (uint32_t)mask;
}

/** Stick analogique gauche / Circle Pad 3DS, entre -32767 et 32767. */
JNIEXPORT void JNICALL JNI(nativeSetAnalog)(JNIEnv *env, jclass cls, jint x, jint y) {
    (void)env; (void)cls;
    if (x < -32767) x = -32767; else if (x > 32767) x = 32767;
    if (y < -32767) y = -32767; else if (y > 32767) y = 32767;
    analog_lx = (int16_t)x;
    analog_ly = (int16_t)y;
}

JNIEXPORT void JNICALL JNI(nativeSetRightAnalog)(JNIEnv *env, jclass cls, jint x, jint y) {
    (void)env; (void)cls;
    if (x < -32767) x = -32767; else if (x > 32767) x = 32767;
    if (y < -32767) y = -32767; else if (y > 32767) y = 32767;
    analog_rx = (int16_t)x;
    analog_ry = (int16_t)y;
}

/** Capteurs présents dans le téléphone. À donner avant nativeInit : les cœurs le demandent une seule fois. */
JNIEXPORT void JNICALL JNI(nativeSetMotionAvailable)(JNIEnv *env, jclass cls, jboolean jaccel, jboolean jgyro) {
    (void)env; (void)cls;
    has_accel = jaccel == JNI_TRUE;
    has_gyro = jgyro == JNI_TRUE;
}

/** Accélération en g, dans le repère du joueur qui regarde l'écran. */
JNIEXPORT void JNICALL JNI(nativeSetAccelerometer)(JNIEnv *env, jclass cls, jfloat x, jfloat y, jfloat z) {
    (void)env; (void)cls;
    accel[0] = x; accel[1] = y; accel[2] = z;
}

/** Vitesse de rotation en radians par seconde, dans le même repère. */
JNIEXPORT void JNICALL JNI(nativeSetGyroscope)(JNIEnv *env, jclass cls, jfloat x, jfloat y, jfloat z) {
    (void)env; (void)cls;
    gyro[0] = x; gyro[1] = y; gyro[2] = z;
}

/** Vrai si le jeu a lu un capteur depuis le dernier appel. */
JNIEXPORT jboolean JNICALL JNI(nativeTakeMotionUse)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    bool used = motion_read;
    motion_read = false;
    return used ? JNI_TRUE : JNI_FALSE;
}

/** Position du stylet, en pixels de l'image complète du cœur (NDS : 256 × 384, écran du bas en dessous). */
JNIEXPORT void JNICALL JNI(nativeSetTouch)(JNIEnv *env, jclass cls, jint x, jint y, jboolean pressed) {
    (void)env; (void)cls;
    touch_x = x;
    touch_y = y;
    touch_down = pressed ? 1 : 0;
}

/** Enfile une touche clavier libretro (exécutée sur le fil d'émulation avant core.run()). */
JNIEXPORT void JNICALL JNI(nativeSendKey)(JNIEnv *env, jclass cls, jint keycode, jint unicode, jint mods, jboolean down) {
    (void)env; (void)cls;
    pthread_mutex_lock(&kb_mutex);
    int next = (kb_head + 1) % KB_QUEUE_CAP;
    if (next != kb_tail) {
        kb_queue[kb_head].keycode = (unsigned)(keycode >= 0 ? keycode : 0);
        kb_queue[kb_head].unicode = (uint32_t)(unicode >= 0 ? unicode : 0);
        kb_queue[kb_head].mods = (uint16_t)(mods & 0xFFFF);
        kb_queue[kb_head].down = down == JNI_TRUE;
        kb_head = next;
    }
    pthread_mutex_unlock(&kb_mutex);
}

JNIEXPORT jbyteArray JNICALL JNI(nativeGetMemory)(JNIEnv *env, jclass cls, jint type) {
    (void)cls;
    if (!game_loaded) return NULL;
    size_t size = core.get_memory_size((unsigned)type);
    void *data = core.get_memory_data((unsigned)type);
    if (!size || !data) return NULL;
    jbyteArray arr = (*env)->NewByteArray(env, (jsize)size);
    (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, data);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI(nativeSetMemory)(JNIEnv *env, jclass cls, jint type, jbyteArray jdata) {
    (void)cls;
    if (!game_loaded) return JNI_FALSE;
    size_t size = core.get_memory_size((unsigned)type);
    void *data = core.get_memory_data((unsigned)type);
    if (!size || !data) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, jdata);
    (*env)->GetByteArrayRegion(env, jdata, 0, (jsize)((size_t)len < size ? (size_t)len : size), data);
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL JNI(nativeSerialize)(JNIEnv *env, jclass cls) {
    (void)cls;
    if (!game_loaded) return NULL;
    if (!vk_requested) gl_bind();
    size_t size = core.serialize_size();
    if (!vk_requested) gl_unbind();
    if (!size) return NULL;
    void *buf = malloc(size);
    if (!buf) return NULL;
    jbyteArray arr = NULL;
    if (!vk_requested) gl_bind();
    bool ok = core.serialize(buf, size);
    if (!vk_requested) gl_unbind();
    if (ok) {
        arr = (*env)->NewByteArray(env, (jsize)size);
        (*env)->SetByteArrayRegion(env, arr, 0, (jsize)size, buf);
    }
    free(buf);
    return arr;
}

JNIEXPORT jboolean JNICALL JNI(nativeUnserialize)(JNIEnv *env, jclass cls, jbyteArray jdata) {
    (void)cls;
    if (!game_loaded) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, jdata);
    void *buf = malloc((size_t)len);
    if (!buf) return JNI_FALSE;
    (*env)->GetByteArrayRegion(env, jdata, 0, len, buf);
    if (!vk_requested) gl_bind();
    bool ok = core.unserialize(buf, (size_t)len);
    if (!vk_requested) gl_unbind();
    free(buf);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI(nativeReset)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    if (game_loaded) {
        if (!vk_requested) gl_bind();
        core.reset();
        if (!vk_requested) gl_unbind();
    }
}

JNIEXPORT void JNICALL JNI(nativeShutdown)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    shutdown_core();
    free(rom_data);
    rom_data = NULL;
}
