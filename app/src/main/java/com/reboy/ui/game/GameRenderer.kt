package com.reboy.ui.game

import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.util.Log
import com.reboy.core.Platform
import com.reboy.data.VideoFilter
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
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
 *
 * Mode fluidité ([fluidTarget]) : l'écran est redessiné à son propre rythme (voir [FramePacer]) et des images
 * sont intercalées entre celles du jeu ([FrameTimeline] pour le temps, [MotionInterpolator] pour l'image).
 */
class GameRenderer(private val platform: Platform) : GLSurfaceView.Renderer {

    @Volatile var parts: List<ScreenPart> = emptyList()
    @Volatile var filter: VideoFilter = VideoFilter.SHARP
    var view: GLSurfaceView? = null

    /** Version d'OpenGL ES de l'affichage ; le mode fluidité demande la 3. */
    var glVersion = 2

    /** Images par seconde voulues à l'écran ; 0 = chaque image du jeu telle quelle, dès qu'elle arrive. */
    @Volatile var fluidTarget = 0
        set(value) {
            field = value
            if (value == 0) synchronized(lock) { reference = IntArray(0) }
        }

    /** Images réellement dessinées pendant la dernière seconde. */
    @Volatile var drawnFps = 0
        private set

    private class Shot(val width: Int, val height: Int) {
        val pixels: IntBuffer = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    }

    // ---- Partagé entre le fil d'émulation et le fil OpenGL, sous [lock] ----
    private val lock = Any()
    private val timeline = FrameTimeline<Shot>()
    private val spare = ArrayDeque<Shot>()
    /** Dernière image reçue, pour reconnaître celles que le jeu répète. */
    private var reference = IntArray(0)

    @Volatile private var vsync = 0L

    // ---- Fil OpenGL ----
    private class Picture(val texture: Int) { var width = 0; var height = 0 }

    private var previous = Picture(0)
    private var current = Picture(0)
    /** L'image de [current], gardée pour la redessiner si Android recrée l'affichage. */
    private var shown: Shot? = null
    private var motion: MotionInterpolator? = null
    private var motionFound = false
    private val quadArray = FloatArray(16)
    private var viewW = 1
    private var viewH = 1
    private var secondStart = 0L
    private var drawn = 0
    private val programs = mutableMapOf<Pair<VideoFilter, Boolean>, Program>()
    private val quad: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    /** Nouvelle image (ARGB, width × height) d'un moteur à [fps] images par seconde, appelé par le fil d'émulation. */
    fun submit(argb: IntArray, width: Int, height: Int, fps: Double) {
        val count = width * height
        if (count <= 0 || count > argb.size) return
        val fluid = fluidTarget > 0
        val now = System.nanoTime()
        val shot = synchronized(lock) {
            if (fluid) {
                if (reference.size == count && same(argb, reference, count)) {
                    timeline.push(null, false, now, 1e9 / fps)
                    return
                }
                if (reference.size != count) reference = IntArray(count)
                System.arraycopy(argb, 0, reference, 0, count)
            }
            spare.removeAll { it.width != width || it.height != height }
            spare.removeLastOrNull()
        } ?: Shot(width, height)
        shot.pixels.position(0)
        shot.pixels.put(argb, 0, count)
        shot.pixels.position(0)
        synchronized(lock) {
            if (!fluid) spare.addAll(timeline.drain())
            timeline.push(shot, true, now, 1e9 / fps)?.let { spare.add(it) }
        }
        if (!fluid) view?.requestRender()
    }

    private fun same(a: IntArray, b: IntArray, count: Int): Boolean {
        for (i in 0 until count) if (a[i] != b[i]) return false
        return true
    }

    /** L'écran va se rafraîchir à l'instant [time] (mode fluidité). */
    fun onVsync(time: Long) {
        vsync = time
        view?.requestRender()
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        programs.clear() // contexte neuf : les anciens programmes n'existent plus
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 4)
        previous = Picture(newTexture(GLES20.GL_LINEAR))
        current = Picture(newTexture(GLES20.GL_LINEAR))
        motion = null
        motionFound = false
        shown?.let { upload(it) }
        GLES20.glClearColor(0f, 0f, 0f, 1f)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewW = width.coerceAtLeast(1)
        viewH = height.coerceAtLeast(1)
    }

    /** L'image [shot] devient [current], et l'ancienne [previous]. */
    private fun upload(shot: Shot) {
        current = previous.also { previous = current }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, current.texture)
        if (current.width != shot.width || current.height != shot.height) {
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, shot.width, shot.height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, shot.pixels)
            current.width = shot.width
            current.height = shot.height
        } else {
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, shot.width, shot.height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, shot.pixels)
        }
        val old = shown
        shown = shot
        if (old != null && old !== shot) synchronized(lock) { if (spare.size < 8) spare.add(old) }
    }

    /** Met à jour les textures ; renvoie la position entre [previous] (0) et [current] (1). */
    private fun nextPosition(): Float {
        val target = fluidTarget
        // Créé au premier besoin : le mode normal ne compile ni ne réserve rien de plus.
        val engine = if (target > 0 && glVersion >= 3) motion ?: MotionInterpolator(platform).also { motion = it } else null
        if (engine == null || !engine.ready) {
            synchronized(lock) { timeline.drain() }.forEach { upload(it) }
            return 1f
        }
        val arrived = mutableListOf<Pair<Shot, Boolean>>()
        val position = synchronized(lock) { timeline.advance(vsync, target) { shot, between -> arrived += shot to between } }
        for ((shot, between) in arrived) {
            upload(shot)
            motionFound = between && previous.width == current.width && previous.height == current.height
            if (motionFound) engine.findMotion(previous.texture, current.texture, factor())
        }
        return if (motionFound) position else 1f
    }

    /** Résolution interne de la 3DS (1× à 4×) ; 1 pour les autres consoles. */
    private fun factor() = (current.width / platform.frameWidth).coerceAtLeast(1)

    /** Un filtre qui ne compile pas sur ce téléphone retombe sur le rendu lissé simple. */
    private fun program(between: Boolean): Program? =
        programs.getOrPut(filter to between) { Program(fragmentShader(filter, between)) }.takeIf { it.id != 0 }
            ?: programs.getOrPut(VideoFilter.SMOOTH to between) { Program(fragmentShader(VideoFilter.SMOOTH, between)) }.takeIf { it.id != 0 }

    override fun onDrawFrame(gl: GL10?) {
        countFrame()
        val position = nextPosition()
        val engine = motion
        val between = engine != null && position > 0.01f && position < 0.99f && program(true) != null
        if (between) engine!!.prepare(previous.texture, current.texture, factor(), position)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, viewW, viewH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val picture = if (position <= 0.01f) previous else current
        val tw = picture.width
        val th = picture.height
        if (tw == 0 || th == 0) return // rien reçu du jeu pour l'instant
        val program = program(between) ?: return
        GLES20.glUseProgram(program.id)
        if (between) {
            bind(1, previous.texture, program.uPrev)
            bind(2, engine!!.motionTexture, program.uMotion)
            GLES20.glUniform1f(program.uTime, position)
            GLES20.glUniform1f(program.uFactor, factor().toFloat())
        }
        bind(0, picture.texture, program.uTex)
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
    }

    private fun bind(unit: Int, texture: Int, uniform: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(uniform, unit)
    }

    private fun countFrame() {
        drawn++
        val now = System.nanoTime()
        if (now - secondStart >= 1_000_000_000L) {
            drawnFps = if (now - secondStart < 1_500_000_000L) drawn else 0
            drawn = 0
            secondStart = now
        }
    }

    private class Program(fragment: String) {
        val id = link(VERTEX, fragment)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val aUv = GLES20.glGetAttribLocation(id, "aUv")
        val uTex = GLES20.glGetUniformLocation(id, "uTex")
        val uTexSize = GLES20.glGetUniformLocation(id, "uTexSize")
        val uScale = GLES20.glGetUniformLocation(id, "uScale")
        val uBounds = GLES20.glGetUniformLocation(id, "uBounds")
        // Mode fluidité seulement
        val uPrev = GLES20.glGetUniformLocation(id, "uPrev")
        val uMotion = GLES20.glGetUniformLocation(id, "uMotion")
        val uTime = GLES20.glGetUniformLocation(id, "uTime")
        val uFactor = GLES20.glGetUniformLocation(id, "uFactor")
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
         * en mémoire c'est B, G, R, A, d'où le « .bgr ».
         * [uBounds] = écran affiché (en pixels de la console) : on ne lit jamais l'autre écran de la NDS.
         *
         * Chaque filtre fournit deux fonctions, pour pouvoir dessiner entre deux images du jeu :
         * shade(point) = couleur du jeu à cet endroit, finish(couleur, point) = effet fixe de l'écran (grille, balayage).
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
uniform vec4 uBounds;
varying vec2 vUv;
"""

        private const val DIRECT = """
vec3 at(vec2 texel) {
    texel = clamp(texel, uBounds.xy + 0.5, uBounds.zw - 0.5);
    return texture2D(uTex, texel / uTexSize).bgr;
}
vec3 pixelAt(vec2 cell) { return at(cell + 0.5); }
"""

        /** Mode fluidité : [at] lit l'image précédente (uPrev) ou la suivante (uTex) selon « later ». */
        private const val BETWEEN = """
uniform sampler2D uPrev;
uniform sampler2D uMotion;
uniform float uTime;
uniform float uFactor;
bool later;
vec3 at(vec2 texel) {
    texel = clamp(texel, uBounds.xy + 0.5, uBounds.zw - 0.5);
    return later ? texture2D(uTex, texel / uTexSize).bgr : texture2D(uPrev, texel / uTexSize).bgr;
}
vec3 pixelAt(vec2 cell) { return at(cell + 0.5); }
"""

        private const val MAIN_DIRECT = """
void main() {
    vec2 texel = vUv * uTexSize;
    gl_FragColor = vec4(finish(shade(texel), texel), 1.0);
}
"""

        /** Dessine le jeu à l'instant uTime entre les deux images (0 = précédente, 1 = suivante). */
        private const val MAIN_BETWEEN = """
bool inScreen(vec2 p) { return p.x >= uBounds.x && p.y >= uBounds.y && p.x < uBounds.z && p.y < uBounds.w; }
void main() {
    vec2 texel = vUv * uTexSize;
    vec4 m = texture2D(uMotion, vUv);
    vec2 v = (floor(m.rg * 255.0 + 0.5) - 128.0) * uFactor;
    float w = uTime;
    /* Rien ne correspond (changement de scène, décor caché) : l'image la plus proche, sans fantôme. */
    if (m.b > 0.22) { v = vec2(0.0); w = step(0.5, uTime); }
    vec2 pa = texel - uTime * v;
    vec2 pb = pa + v;
    /* Un décor qui entre par le bord n'existe que dans une des deux images. */
    if (!inScreen(pa)) w = 1.0;
    else if (!inScreen(pb)) w = 0.0;
    vec3 col = vec3(0.0);
    if (w < 1.0) { later = false; col += shade(pa) * (1.0 - w); }
    if (w > 0.0) { later = true; col += shade(pb) * w; }
    gl_FragColor = vec4(finish(col, texel), 1.0);
}
"""

        private const val NO_FINISH = """
vec3 finish(vec3 col, vec2 texel) { return col; }
"""

        private const val SHARP = """
vec3 shade(vec2 texel) {
    vec2 base = floor(texel);
    vec2 dist = fract(texel) - 0.5;
    vec2 range = vec2(0.5 - 0.5 / uScale);
    vec2 f = (dist - clamp(dist, -range, range)) * uScale + 0.5;
    return at(base + f);
}
""" + NO_FINISH

        private const val SMOOTH = """
vec3 shade(vec2 texel) { return at(texel); }
""" + NO_FINISH

        /** Anime4K-Lite : affine les contours (Sobel + push de luminance adaptatif) tout en gardant 60 FPS. */
        private const val ANIME4K = """
float luma(vec3 c) { return dot(c, vec3(0.299, 0.587, 0.114)); }
vec3 shade(vec2 t) {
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
    return clamp(col, 0.0, 1.0);
}
""" + NO_FINISH

        /** Contours adoucis : chaque coin d'un pixel prend la couleur de ses voisins quand ils forment une diagonale. */
        private const val HQ = """
bool same(vec3 a, vec3 b) { return dot(abs(a - b), vec3(1.0)) < 0.12; }
vec3 shade(vec2 texel) {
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
    return col;
}
""" + NO_FINISH

        private const val LCD = """
vec3 shade(vec2 texel) { return pixelAt(floor(texel)); }
vec3 finish(vec3 col, vec2 texel) {
    vec2 f = fract(texel);
    float w = clamp(1.2 / uScale, 0.04, 0.5);
    vec2 g = smoothstep(0.0, w, f) * smoothstep(0.0, w, 1.0 - f);
    return min(col * mix(0.55, 1.0, g.x * g.y) * 1.12, 1.0);
}
"""

        private const val CRT = """
vec3 shade(vec2 texel) {
    float baseX = floor(texel.x);
    float dx = fract(texel.x) - 0.5;
    float rx = 0.5 - 0.5 / uScale;
    float fx = (dx - clamp(dx, -rx, rx)) * uScale + 0.5;
    return at(vec2(baseX + fx, floor(texel.y) + 0.5));
}
vec3 finish(vec3 col, vec2 texel) {
    float dy = fract(texel.y) - 0.5;
    float scan = exp(-dy * dy * 10.0);
    col *= mix(1.0, scan, clamp((uScale - 1.5) / 2.0, 0.0, 0.85));
    float m = mod(floor(gl_FragCoord.x), 3.0);
    vec3 mask = m < 1.0 ? vec3(1.0, 0.75, 0.75) : (m < 2.0 ? vec3(0.75, 1.0, 0.75) : vec3(0.75, 0.75, 1.0));
    return min(col * mask * 1.35, 1.0);
}
"""

        private fun filterCode(filter: VideoFilter): String = when (filter) {
            VideoFilter.SHARP -> SHARP
            VideoFilter.SMOOTH -> SMOOTH
            VideoFilter.ANIME4K -> ANIME4K
            VideoFilter.HQ -> HQ
            VideoFilter.LCD -> LCD
            VideoFilter.CRT -> CRT
        }

        /** [between] = dessine entre deux images du jeu (mode fluidité), sinon l'image telle quelle. */
        fun fragmentShader(filter: VideoFilter, between: Boolean = false): String =
            if (between) HEADER + BETWEEN + filterCode(filter) + MAIN_BETWEEN
            else HEADER + DIRECT + filterCode(filter) + MAIN_DIRECT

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

        internal fun link(vertex: String, fragment: String): Int {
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
