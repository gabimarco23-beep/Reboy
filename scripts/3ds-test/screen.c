/* Joue le rôle de GLSurfaceView dans direct.sh : un contexte à part, qui partage les textures. */
#include "reboy_direct.h"
#include <jni.h>

static EGLContext ctx = EGL_NO_CONTEXT;
static EGLSurface surf;
static int frames;
static GLuint last;

JNIEXPORT jintArray JNICALL Java_com_reboy_emulator_LibretroBridge_screenStep(JNIEnv *env, jclass cls) {
    (void)cls;
    if (ctx == EGL_NO_CONTEXT) {
        EGLContext root = direct_root();
        const EGLint attr[] = {EGL_RENDERABLE_TYPE, 0x40, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_NONE};
        const EGLint pb[] = {EGL_WIDTH, 4, EGL_HEIGHT, 4, EGL_NONE};
        EGLConfig cfg;
        EGLint n;
        eglChooseConfig(direct_display(), attr, &cfg, 1, &n);
        surf = eglCreatePbufferSurface(direct_display(), cfg, pb);
        ctx = eglCreateContext(direct_display(), cfg, root, attr);
        eglMakeCurrent(direct_display(), surf, surf, ctx);
    }
    unsigned w = 0, h = 0;
    unsigned char px[2][4] = {{0}};
    GLuint tex = direct_acquire(&w, &h);
    if (tex) {
        if (tex != last) frames++;
        last = tex;
        GLuint fbo;
        glGenFramebuffers(1, &fbo);
        glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0);
        for (int i = 0; i < 2; i++)
            glReadPixels((GLint)w / 2, (GLint)(h * (i ? 3 : 1) / 4), 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px[i]);
        glDeleteFramebuffers(1, &fbo);
        direct_drawn();
        glFlush();
    }
    jint out[5] = {(jint)w, (jint)h, 0, 0, frames};
    for (int i = 0; i < 2; i++) out[2 + i] = (jint)(0xFF000000u | px[i][0] << 16 | px[i][1] << 8 | px[i][2]);
    jintArray arr = (*env)->NewIntArray(env, 5);
    (*env)->SetIntArrayRegion(env, arr, 0, 5, out);
    return arr;
}
