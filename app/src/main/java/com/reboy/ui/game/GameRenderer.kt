package com.reboy.ui.game

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import com.reboy.data.VideoFilter
import com.reboy.emulator.LibretroBridge
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.opengles.GL10

/**
 * Affiche l'image de la console avec OpenGL ES 2 et applique les filtres graphiques (shaders) :
 *
 * - Net : pixels nets et réguliers à toutes les tailles (« sharp bilinear »)
 * - Lissé : interpolation bilinéaire classique
 * - Lissage HQ : adoucit les contours en escalier, dans l'esprit de xBR / Scale2x
 * - Écran LCD : grille fine entre les pixels, comme l'écran d'origine
 * - Télé CRT : lignes de balayage et masque de phosphores
 *
 * L'image arrive du fil d'émulation via [submit] ; le dessin se fait sur le fil OpenGL.
 */
class GameRenderer(initialWidth: Int, initialHeight: Int) : GLSurfaceView.Renderer {

    @Volatile var parts: List<ScreenPart> = emptyList()
    @Volatile var filter: VideoFilter = VideoFilter.SHARP
    var view: GLSurfaceView? = null

    /** Vrai si cet écran partage ses textures avec le moteur (affichage direct). */
    @Volatile var shared = false
        private set
    /** L'image à montrer est sur la carte graphique, et non dans [pixels]. */
    @Volatile private var direct = false
    private val directSize = IntArray(2)

    private val lock = Any()
    @Volatile private var texWidth = initialWidth
    @Volatile private var texHeight = initialHeight
    private var pixels: IntBuffer = ByteBuffer.allocateDirect(initialWidth * initialHeight * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    private var dirty = false
    private var resizeNeeded = false
    private val quadArray = FloatArray(16)

    private var texture = 0
    private var viewW = 1
    private var viewH = 1
    private val programs = mutableMapOf<VideoFilter, Program>()
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** Nouvelle image (ARGB, width × height), appelé par le fil d'émulation. */
    fun submit(argb: IntArray, width: Int = texWidth, height: Int = texHeight) {
        val count = width * height
        if (count <= 0 || count > argb.size) return
        synchronized(lock) {
            if (width != texWidth || height != texHeight) {
                texWidth = width
                texHeight = height
                pixels = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
                resizeNeeded = true
            }
            pixels.position(0)
            pixels.put(argb, 0, count)
            pixels.position(0)
            dirty = true
        }
        direct = false
        view?.requestRender()
    }

    /** Nouvelle image déjà sur la carte graphique, appelé par le fil d'émulation. */
    fun submitDirect() {
        direct = true
        view?.requestRender()
    }

    /** À poser sur la vue avant son moteur de rendu : son contexte partagera ses textures avec celui du moteur. */
    val contextFactory = object : GLSurfaceView.EGLContextFactory {
        override fun createContext(egl: EGL10, display: EGLDisplay, config: EGLConfig): EGLContext {
            val attrs = intArrayOf(0x3098 /* EGL_CONTEXT_CLIENT_VERSION */, 3, EGL10.EGL_NONE)
            shared = false
            if (LibretroBridge.available && LibretroBridge.nativeShareBegin()) {
                val context = try {
                    egl.eglCreateContext(display, config, egl.eglGetCurrentContext(), attrs)
                } finally {
                    LibretroBridge.nativeShareEnd()
                }
                if (context != null && context != EGL10.EGL_NO_CONTEXT) {
                    shared = true
                    return context
                }
                Log.w(TAG, "Pas de partage des textures : l'image sera relue")
            }
            return egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT, attrs)
        }

        override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
            shared = false
            egl.eglDestroyContext(display, context)
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        programs.clear() // contexte neuf : les anciens programmes n'existent plus
        val ids = IntArray(1)
        GLES20.glGenTextures(1, ids, 0)
        texture = ids[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        synchronized(lock) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, texWidth, texHeight, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        }
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewW, viewH)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val directTexture = if (direct && shared) LibretroBridge.nativeDirectAcquire(directSize) else 0
        if (direct && directTexture == 0) return
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, if (directTexture != 0) directTexture else texture)
        var tw: Int
        var th: Int
        if (directTexture != 0) {
            tw = directSize[0]
            th = directSize[1]
        } else synchronized(lock) {
            tw = texWidth
            th = texHeight
            if (dirty) {
                if (resizeNeeded) {
                    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, tw, th, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                    resizeNeeded = false
                } else {
                    GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, tw, th, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                }
                dirty = false
            }
        }
        // Si un filtre ne compile pas sur ce téléphone, on retombe sur le rendu lissé simple.
        val program = programs.getOrPut(filter) { Program(fragmentShader(filter)) }.takeIf { it.id != 0 }
            ?: programs.getOrPut(VideoFilter.SMOOTH) { Program(fragmentShader(VideoFilter.SMOOTH)) }.takeIf { it.id != 0 }
            ?: return
        GLES20.glUseProgram(program.id)
        GLES20.glUniform1i(program.uTex, 0)
        GLES20.glUniform1f(program.uRgba, if (directTexture != 0) 1f else 0f)
        GLES20.glUniform2f(program.uTexSize, tw.toFloat(), th.toFloat())

        for (p in parts) {
            // Zone à l'écran (pixels) → coordonnées OpenGL (-1..1, y vers le haut)
            val x0 = p.dst.left / viewW * 2f - 1f
            val x1 = p.dst.right / viewW * 2f - 1f
            val y0 = 1f - p.dst.top / viewH * 2f
            val y1 = 1f - p.dst.bottom / viewH * 2f
            val u0 = p.src.left / tw
            val u1 = p.src.right / tw
            val v0 = p.src.top / th
            val v1 = p.src.bottom / th
            quadArray[0] = x0; quadArray[1] = y0; quadArray[2] = u0; quadArray[3] = v0
            quadArray[4] = x1; quadArray[5] = y0; quadArray[6] = u1; quadArray[7] = v0
            quadArray[8] = x0; quadArray[9] = y1; quadArray[10] = u0; quadArray[11] = v1
            quadArray[12] = x1; quadArray[13] = y1; quadArray[14] = u1; quadArray[15] = v1
            quad.position(0)
            quad.put(quadArray)
            quad.position(0)
            GLES20.glVertexAttribPointer(program.aPos, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(program.aPos)
            quad.position(2)
            GLES20.glVertexAttribPointer(program.aUv, 2, GLES20.GL_FLOAT, false, 16, quad)
            GLES20.glEnableVertexAttribArray(program.aUv)
            GLES20.glUniform1f(program.uScale, p.pixelScale.coerceAtLeast(1f))
            GLES20.glUniform4f(program.uBounds, p.src.left, p.src.top, p.src.right, p.src.bottom)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
        if (directTexture != 0) LibretroBridge.nativeDirectDrawn()
    }

    private class Program(fragment: String) {
        val id = link(VERTEX, fragment)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val aUv = GLES20.glGetAttribLocation(id, "aUv")
        val uTex = GLES20.glGetUniformLocation(id, "uTex")
        val uRgba = GLES20.glGetUniformLocation(id, "uRgba")
        val uTexSize = GLES20.glGetUniformLocation(id, "uTexSize")
        val uScale = GLES20.glGetUniformLocation(id, "uScale")
        val uBounds = GLES20.glGetUniformLocation(id, "uBounds")
    }

    companion object {
        private const val TAG = "ReBoyGL"

        private const val VERTEX = """
attribute vec2 aPos;
attribute vec2 aUv;
varying vec2 vUv;
void main() {
    vUv = aUv;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

        /**
         * Commun à tous les filtres. La texture contient des entiers ARGB envoyés tels quels :
         * en mémoire c'est B, G, R, A, d'où le « .bgr ». Les images directes sont déjà en R, G, B ([uRgba] = 1).
         * [uBounds] = écran affiché (en pixels de la console) : on ne lit jamais l'autre écran de la NDS.
         */
        private const val HEADER = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTex;
uniform vec2 uTexSize;
uniform float uScale;
uniform float uRgba;
uniform vec4 uBounds;
varying vec2 vUv;
vec3 at(vec2 texel) {
    texel = clamp(texel, uBounds.xy + 0.5, uBounds.zw - 0.5);
    vec3 c = texture2D(uTex, texel / uTexSize).rgb;
    return mix(c.bgr, c, uRgba);
}
vec3 pixelAt(vec2 cell) { return at(cell + 0.5); }
"""

        private const val SHARP = """
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 base = floor(texel);
    vec2 dist = fract(texel) - 0.5;
    vec2 range = vec2(0.5 - 0.5 / uScale);
    vec2 f = (dist - clamp(dist, -range, range)) * uScale + 0.5;
    gl_FragColor = vec4(at(base + f), 1.0);
}
"""

        private const val SMOOTH = """
void main() {
    gl_FragColor = vec4(at(vUv * uTexSize), 1.0);
}
"""

        /** Anime4K-Lite : affine les contours (Sobel + push de luminance adaptatif) tout en gardant 60 FPS. */
        private const val ANIME4K = """
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
void main() {
    vec2 t = vUv * uTexSize;
    vec3 c  = at(t);
    vec3 n  = at(t + vec2(0.0, -0.75));
    vec3 s  = at(t + vec2(0.0,  0.75));
    vec3 e  = at(t + vec2( 0.75, 0.0));
    vec3 w  = at(t + vec2(-0.75, 0.0));
    vec3 nw = at(t + vec2(-0.75, -0.75));
    vec3 ne = at(t + vec2( 0.75, -0.75));
    vec3 sw = at(t + vec2(-0.75,  0.75));
    vec3 se = at(t + vec2( 0.75,  0.75));

    float lc = luma(c);
    float ln = luma(n), ls = luma(s), le = luma(e), lw = luma(w);
    float gx = abs((luma(ne) + 2.0 * le + luma(se)) - (luma(nw) + 2.0 * lw + luma(sw)));
    float gy = abs((luma(sw) + 2.0 * ls + luma(se)) - (luma(nw) + 2.0 * ln + luma(ne)));
    float edge = clamp(sqrt(gx * gx + gy * gy) * 2.0, 0.0, 1.0);

    vec3 blur = (n + s + e + w + 0.5 * (nw + ne + sw + se)) / 6.0;
    vec3 minC = min(c, min(min(n, s), min(e, w)));
    vec3 maxC = max(c, max(max(n, s), max(e, w)));
    vec3 sharpened = clamp(c + (c - blur) * mix(0.45, 1.35, edge), minC, maxC);

    // Affinage des traits sombres (style Anime4K)
    float lMin = min(lc, min(min(ln, ls), min(le, lw)));
    float lMax = max(lc, max(max(ln, ls), max(le, lw)));
    float thin = clamp((lMax - lMin) * 0.55 * edge, 0.0, 0.22);
    vec3 col = mix(sharpened, sharpened * (1.0 - thin), step(lc, (lMin + lMax) * 0.5));
    gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""

        /** Contours adoucis : chaque coin d'un pixel prend la couleur de ses voisins quand ils forment une diagonale. */
        private const val HQ = """
bool same(vec3 a, vec3 b) { return dot(abs(a - b), vec3(1.0)) < 0.12; }
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 cell = floor(texel);
    vec2 f = fract(texel);
    vec3 P = pixelAt(cell);
    vec3 A = pixelAt(cell + vec2(0.0, -1.0));
    vec3 B = pixelAt(cell + vec2(1.0, 0.0));
    vec3 C = pixelAt(cell + vec2(-1.0, 0.0));
    vec3 D = pixelAt(cell + vec2(0.0, 1.0));
    float aa = 0.5 / uScale + 0.02;
    vec3 col = P;
    if (same(C, A) && !same(C, D) && !same(A, B)) col = mix(col, A, smoothstep(0.5 + aa, 0.5 - aa, f.x + f.y));
    if (same(A, B) && !same(A, C) && !same(B, D)) col = mix(col, B, smoothstep(0.5 + aa, 0.5 - aa, (1.0 - f.x) + f.y));
    if (same(D, C) && !same(D, B) && !same(C, A)) col = mix(col, C, smoothstep(0.5 + aa, 0.5 - aa, f.x + (1.0 - f.y)));
    if (same(B, D) && !same(B, A) && !same(D, C)) col = mix(col, D, smoothstep(0.5 + aa, 0.5 - aa, (1.0 - f.x) + (1.0 - f.y)));
    gl_FragColor = vec4(col, 1.0);
}
"""

        private const val LCD = """
void main() {
    vec2 texel = vUv * uTexSize;
    vec2 cell = floor(texel);
    vec2 f = fract(texel);
    vec3 col = pixelAt(cell);
    float w = clamp(1.2 / uScale, 0.04, 0.5);
    vec2 g = smoothstep(0.0, w, f) * smoothstep(0.0, w, 1.0 - f);
    col *= mix(0.55, 1.0, g.x * g.y);
    gl_FragColor = vec4(min(col * 1.12, 1.0), 1.0);
}
"""

        private const val CRT = """
void main() {
    vec2 texel = vUv * uTexSize;
    float baseX = floor(texel.x);
    float dx = fract(texel.x) - 0.5;
    float rx = 0.5 - 0.5 / uScale;
    float fx = (dx - clamp(dx, -rx, rx)) * uScale + 0.5;
    float row = floor(texel.y);
    vec3 col = at(vec2(baseX + fx, row + 0.5));
    float dy = fract(texel.y) - 0.5;
    float scan = exp(-dy * dy * 10.0);
    col *= mix(1.0, scan, clamp((uScale - 1.5) / 2.0, 0.0, 0.85));
    float m = mod(floor(gl_FragCoord.x), 3.0);
    vec3 mask = m < 1.0 ? vec3(1.0, 0.75, 0.75) : (m < 2.0 ? vec3(0.75, 1.0, 0.75) : vec3(0.75, 0.75, 1.0));
    col *= mask * 1.35;
    gl_FragColor = vec4(min(col, 1.0), 1.0);
}
"""

        fun fragmentShader(filter: VideoFilter): String = HEADER + when (filter) {
            VideoFilter.SHARP -> SHARP
            VideoFilter.SMOOTH -> SMOOTH
            VideoFilter.ANIME4K -> ANIME4K
            VideoFilter.HQ -> HQ
            VideoFilter.LCD -> LCD
            VideoFilter.CRT -> CRT
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                Log.e(TAG, "Shader : " + GLES20.glGetShaderInfoLog(shader))
                GLES20.glDeleteShader(shader)
                return 0
            }
            return shader
        }

        private fun link(vertex: String, fragment: String): Int {
            val vs = compile(GLES20.GL_VERTEX_SHADER, vertex)
            val fs = compile(GLES20.GL_FRAGMENT_SHADER, fragment)
            if (vs == 0 || fs == 0) return 0
            val program = GLES20.glCreateProgram()
            GLES20.glAttachShader(program, vs)
            GLES20.glAttachShader(program, fs)
            GLES20.glLinkProgram(program)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0)
            if (ok[0] == 0) {
                Log.e(TAG, "Programme : " + GLES20.glGetProgramInfoLog(program))
                return 0
            }
            return program
        }
    }
}
