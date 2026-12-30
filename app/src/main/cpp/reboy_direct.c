/* ReBoy : affichage direct des images de la carte graphique. Voir reboy_direct.h. */
#include "reboy_direct.h"

#include <pthread.h>
#include <stdio.h>
#include <string.h>

#ifdef __ANDROID__
#include <android/log.h>
#define DLOGI(...) __android_log_print(ANDROID_LOG_INFO, "ReBoyCore", __VA_ARGS__)
#else
#define DLOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

/* ---- Contexte racine ---- */

static pthread_once_t root_once = PTHREAD_ONCE_INIT;
static pthread_mutex_t root_mutex = PTHREAD_MUTEX_INITIALIZER;
static EGLDisplay root_dpy = EGL_NO_DISPLAY;
static EGLContext root_ctx = EGL_NO_CONTEXT;
static EGLSurface root_surf = EGL_NO_SURFACE;

static void root_create(void) {
    EGLDisplay dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (dpy == EGL_NO_DISPLAY || !eglInitialize(dpy, NULL, NULL)) return;
    root_dpy = dpy;
    const EGLint cfg_attr[] = {
        EGL_RENDERABLE_TYPE, 0x40 /* EGL_OPENGL_ES3_BIT_KHR */, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE,
    };
    EGLConfig cfg;
    EGLint n = 0;
    if (!eglChooseConfig(dpy, cfg_attr, &cfg, 1, &n) || n < 1) return;
    const EGLint pb_attr[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    root_surf = eglCreatePbufferSurface(dpy, cfg, pb_attr);
    if (root_surf == EGL_NO_SURFACE) return;
    const EGLint ctx_attr[] = {EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE};
    root_ctx = eglCreateContext(dpy, cfg, EGL_NO_CONTEXT, ctx_attr);
    if (root_ctx == EGL_NO_CONTEXT) DLOGI("Affichage direct impossible : pas de contexte racine");
}

EGLContext direct_root(void) {
    pthread_once(&root_once, root_create);
    return root_ctx;
}

EGLDisplay direct_display(void) { return root_dpy; }

bool direct_root_enter(void) {
    if (direct_root() == EGL_NO_CONTEXT) return false;
    pthread_mutex_lock(&root_mutex);
    if (eglMakeCurrent(root_dpy, root_surf, root_surf, root_ctx)) return true;
    pthread_mutex_unlock(&root_mutex);
    return false;
}

void direct_root_leave(void) {
    eglMakeCurrent(root_dpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    pthread_mutex_unlock(&root_mutex);
}

/* ---- Images ---- */

typedef enum {
    FREE,
    WRITING,  /* le moteur dessine dedans */
    PENDING,  /* prête, pas encore montrée */
    HELD,     /* un autre fil attend la fin de son dessin */
    SHOWN,    /* à l'écran */
    DRAINING, /* remplacée, mais l'écran n'a peut-être pas fini de la lire */
} State;

typedef struct {
    State state;
    uint64_t seq;
    GLuint tex;
    unsigned w, h;         /* image */
    unsigned tex_w, tex_h; /* texture (OpenGL) */
    GLsync ready, drawn;
    bool (*wait)(int slot);
} Slot;

static pthread_mutex_t mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t unheld = PTHREAD_COND_INITIALIZER;
static Slot slots[DIRECT_SLOTS];
static uint64_t next_seq = 1;
static int shown = -1;

int direct_take(void) {
    int best = -1;
    pthread_mutex_lock(&mutex);
    for (int i = 0; i < DIRECT_SLOTS && best < 0; i++)
        if (slots[i].state == FREE) best = i;
    /* L'écran est en retard : la plus ancienne image jamais montrée laisse sa place. */
    if (best < 0)
        for (int i = 0; i < DIRECT_SLOTS; i++)
            if (slots[i].state == PENDING && (best < 0 || slots[i].seq < slots[best].seq)) best = i;
    if (best >= 0) slots[best].state = WRITING;
    pthread_mutex_unlock(&mutex);
    return best;
}

GLuint direct_texture(int slot) { return slots[slot].tex; }
void direct_set_texture(int slot, GLuint tex) { slots[slot].tex = tex; }

void direct_publish(int slot, unsigned w, unsigned h, GLsync ready, bool (*wait)(int slot)) {
    pthread_mutex_lock(&mutex);
    Slot *s = &slots[slot];
    s->w = w;
    s->h = h;
    s->ready = ready;
    s->wait = wait;
    s->seq = next_seq++;
    s->state = PENDING;
    pthread_mutex_unlock(&mutex);
}

void direct_cancel(int slot) {
    pthread_mutex_lock(&mutex);
    slots[slot].state = FREE;
    pthread_mutex_unlock(&mutex);
}

bool direct_blit(GLuint fbo, unsigned w, unsigned h, bool flip_y) {
    int i = direct_take();
    if (i < 0) return true; /* l'écran a de l'avance à rattraper : cette image est sautée */
    Slot *s = &slots[i];
    if (s->ready) { glDeleteSync(s->ready); s->ready = NULL; }

    /* Le moteur garde sa propre idée de l'état OpenGL : tout est remis comme avant. */
    GLint old_tex, old_read, old_draw;
    GLboolean scissor = glIsEnabled(GL_SCISSOR_TEST);
    glGetIntegerv(GL_TEXTURE_BINDING_2D, &old_tex);
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &old_read);
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &old_draw);

    if (!s->tex) glGenTextures(1, &s->tex);
    if (s->tex_w != w || s->tex_h != h) {
        GLint old_pbo;
        glGetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &old_pbo);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        glBindTexture(GL_TEXTURE_2D, s->tex);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, (GLsizei)w, (GLsizei)h, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glBindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)old_pbo);
        s->tex_w = w;
        s->tex_h = h;
    }
    /* Une image hors écran n'est pas partagée entre contextes : elle ne vit que le temps de la copie. */
    GLuint dst;
    glGenFramebuffers(1, &dst);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, dst);
    glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, s->tex, 0);
    bool ok = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
    if (ok) {
        glDisable(GL_SCISSOR_TEST);
        GLint iw = (GLint)w, ih = (GLint)h;
        glBlitFramebuffer(0, 0, iw, ih, 0, flip_y ? ih : 0, iw, flip_y ? 0 : ih, GL_COLOR_BUFFER_BIT, GL_NEAREST);
    }
    if (scissor) glEnable(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, (GLuint)old_read);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, (GLuint)old_draw);
    glDeleteFramebuffers(1, &dst);
    glBindTexture(GL_TEXTURE_2D, (GLuint)old_tex);
    if (!ok) {
        direct_cancel(i);
        return false;
    }
    GLsync ready = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    glFlush();
    direct_publish(i, w, h, ready, NULL);
    return true;
}

/* Attend que l'image soit dessinée. En OpenGL c'est la carte graphique qui attend, pas ce fil. */
static bool wait_ready(int i) {
    Slot *s = &slots[i];
    if (s->wait) return s->wait(i);
    if (s->ready) glWaitSync(s->ready, 0, GL_TIMEOUT_IGNORED);
    return true;
}

static int newest_pending(void) {
    int best = -1;
    for (int i = 0; i < DIRECT_SLOTS; i++)
        if (slots[i].state == PENDING && (best < 0 || slots[i].seq > slots[best].seq)) best = i;
    return best;
}

GLuint direct_acquire(unsigned *w, unsigned *h) {
    pthread_mutex_lock(&mutex);
    for (int i = 0; i < DIRECT_SLOTS; i++) {
        Slot *s = &slots[i];
        if (s->state != DRAINING) continue;
        if (s->drawn) {
            if (glClientWaitSync(s->drawn, 0, 0) == GL_TIMEOUT_EXPIRED) continue;
            glDeleteSync(s->drawn);
            s->drawn = NULL;
        }
        s->state = FREE;
    }
    int i = newest_pending();
    if (i >= 0) {
        slots[i].state = HELD;
        pthread_mutex_unlock(&mutex);
        bool ok = wait_ready(i);
        pthread_mutex_lock(&mutex);
        if (ok) {
            if (shown >= 0) slots[shown].state = DRAINING;
            shown = i;
            slots[i].state = SHOWN;
            /* Les images plus anciennes ne seront jamais montrées. */
            for (int k = 0; k < DIRECT_SLOTS; k++)
                if (slots[k].state == PENDING && slots[k].seq < slots[i].seq) slots[k].state = FREE;
        } else {
            slots[i].state = PENDING;
        }
        pthread_cond_broadcast(&unheld);
    }
    GLuint tex = 0;
    if (shown >= 0) {
        tex = slots[shown].tex;
        *w = slots[shown].w;
        *h = slots[shown].h;
    }
    pthread_mutex_unlock(&mutex);
    return tex;
}

void direct_drawn(void) {
    pthread_mutex_lock(&mutex);
    if (shown >= 0) {
        if (slots[shown].drawn) glDeleteSync(slots[shown].drawn);
        slots[shown].drawn = glFenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
    }
    pthread_mutex_unlock(&mutex);
}

bool direct_read(void *out, unsigned *w, unsigned *h) {
    pthread_mutex_lock(&mutex);
    int i = newest_pending();
    if (i < 0) i = shown;
    if (i < 0) {
        pthread_mutex_unlock(&mutex);
        return false;
    }
    *w = slots[i].w;
    *h = slots[i].h;
    if (!out) {
        pthread_mutex_unlock(&mutex);
        return true;
    }
    State was = slots[i].state;
    /* L'image affichée reste à l'écran : seule une image en attente a besoin d'être réservée. */
    if (was == PENDING) slots[i].state = HELD;
    pthread_mutex_unlock(&mutex);

    bool ok = false;
    if (direct_root_enter()) {
        if (wait_ready(i)) {
            GLuint fbo;
            glGenFramebuffers(1, &fbo);
            glBindFramebuffer(GL_FRAMEBUFFER, fbo);
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, slots[i].tex, 0);
            glPixelStorei(GL_PACK_ALIGNMENT, 4);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) {
                glReadPixels(0, 0, (GLsizei)*w, (GLsizei)*h, GL_RGBA, GL_UNSIGNED_BYTE, out);
                ok = glGetError() == GL_NO_ERROR;
            }
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glDeleteFramebuffers(1, &fbo);
        }
        direct_root_leave();
    }
    pthread_mutex_lock(&mutex);
    if (was == PENDING) slots[i].state = PENDING;
    pthread_cond_broadcast(&unheld);
    pthread_mutex_unlock(&mutex);
    return ok;
}

void direct_clear(void) {
    pthread_mutex_lock(&mutex);
    for (int i = 0; i < DIRECT_SLOTS; i++)
        while (slots[i].state == HELD) pthread_cond_wait(&unheld, &mutex);
    for (int i = 0; i < DIRECT_SLOTS; i++) {
        if (slots[i].ready) glDeleteSync(slots[i].ready);
        if (slots[i].drawn) glDeleteSync(slots[i].drawn);
        if (slots[i].tex) glDeleteTextures(1, &slots[i].tex);
    }
    memset(slots, 0, sizeof(slots));
    shown = -1;
    pthread_mutex_unlock(&mutex);
}
