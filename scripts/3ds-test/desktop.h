/* Essais sur ordinateur : le moteur y parle OpenGL et non OpenGL ES. Inclus avant tout par direct.sh. */
#include <EGL/egl.h>
#include <string.h>
static inline EGLBoolean desk_choose(EGLDisplay d, const EGLint *a, EGLConfig *c, EGLint n, EGLint *got) {
    EGLint attr[64];
    int i = 0;
    for (; a[i] != EGL_NONE; i += 2) {
        attr[i] = a[i];
        attr[i + 1] = a[i] == EGL_RENDERABLE_TYPE ? EGL_OPENGL_BIT : a[i + 1];
    }
    attr[i] = EGL_NONE;
    return eglChooseConfig(d, attr, c, n, got);
}
static inline EGLContext desk_context(EGLDisplay d, EGLConfig c, EGLContext share, const EGLint *a) {
    const EGLint attr[] = {EGL_CONTEXT_MAJOR_VERSION, 4, EGL_CONTEXT_MINOR_VERSION, 5, EGL_NONE};
    (void)a;
    eglBindAPI(EGL_OPENGL_API);
    return eglCreateContext(d, c, share, attr);
}
static inline EGLBoolean desk_current(EGLDisplay d, EGLSurface s, EGLSurface r, EGLContext c) {
    eglBindAPI(EGL_OPENGL_API);
    return eglMakeCurrent(d, s, r, c);
}
static inline EGLContext desk_get(void) {
    eglBindAPI(EGL_OPENGL_API);
    return eglGetCurrentContext();
}
#define eglChooseConfig desk_choose
#define eglCreateContext desk_context
#define eglMakeCurrent desk_current
#define eglGetCurrentContext desk_get
