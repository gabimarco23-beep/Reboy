package com.reboy.remote

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Bundle
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer

/** Taille de la vidéo pour une image de cette taille : jamais au-delà de ce que la liaison supporte, et paire. */
fun videoSize(width: Int, height: Int, lowBandwidth: Boolean): Pair<Int, Int> {
    val maxW = if (lowBandwidth) 960 else 1600
    val maxH = if (lowBandwidth) 540 else 960
    val fit = minOf(maxW.toFloat() / width, maxH.toFloat() / height)
    // Une petite image est doublée : la vidéo ne garde qu'une couleur pour quatre pixels
    val scale = if (fit >= 2f && width * height < 200_000) 2f else minOf(fit, 1f)
    return (width * scale).toInt() / 2 * 2 to (height * scale).toInt() / 2 * 2
}

/**
 * Débit de la vidéo, en bits par seconde. Quand les réponses du PC traînent, des données s'accumulent sur la
 * liaison : mieux vaut une image un peu moins nette qu'une image en retard. Il remonte ensuite doucement.
 */
class VideoBitrate(width: Int, height: Int, lowBandwidth: Boolean) {
    private val max = if (lowBandwidth) 1_000_000 else (width * height * 12).coerceIn(4_000_000, 16_000_000)
    private val min = if (lowBandwidth) 250_000 else 1_500_000
    private var best = Int.MAX_VALUE
    var value = max
        private set

    /** Nouvelle mesure de l'aller-retour. Renvoie true si le débit a changé. */
    fun measured(rttMs: Int): Boolean {
        best = minOf(best, rttMs)
        val next = when {
            rttMs > best + 80 -> value * 7L / 10
            rttMs < best + 30 -> value * 108L / 100
            else -> value.toLong()
        }.coerceIn(min.toLong(), max.toLong()).toInt()
        return (next != value).also { value = next }
    }
}

/**
 * Transforme des images ARGB en vidéo H.264 avec la puce vidéo du téléphone ; la carte graphique les met à la
 * taille et aux couleurs voulues. Tout se passe sur le fil qui l'a créé.
 */
class VideoEncoder(val sourceWidth: Int, val sourceHeight: Int, val width: Int, val height: Int, bitrate: Int, fps: Int) {
    private val codec: MediaCodec
    private var surface: Surface? = null
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private var context = EGL14.EGL_NO_CONTEXT
    private var window = EGL14.EGL_NO_SURFACE
    private val pixels: IntBuffer = ByteBuffer.allocateDirect(sourceWidth * sourceHeight * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
    private val info = MediaCodec.BufferInfo()
    private var header = ByteArray(0)

    /** Images données à la puce et pas encore ressorties. */
    var pending = 0
        private set

    init {
        val format = MediaFormat.createVideoFormat(MIME, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            setInteger(MediaFormat.KEY_PRIORITY, 0) // temps réel
            setInteger(MediaFormat.KEY_LATENCY, 1)
            setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            // Le PC convertit dans l'autre sens avec les mêmes : voir to_rgba dans reboy-pc/src/cast.rs
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT601_NTSC)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
        }
        val name = MediaCodecList(MediaCodecList.REGULAR_CODECS).findEncoderForFormat(format)
        codec = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createEncoderByType(MIME)
        try {
            // Débit constant et profil simple si la puce les connaît, sinon ses propres choix
            val caps = codec.codecInfo.getCapabilitiesForType(MIME)
            if (caps.encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)) {
                format.setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            }
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val s = codec.createInputSurface()
            surface = s
            startGl(s)
            codec.start()
        } catch (e: Exception) {
            release()
            throw e
        }
    }

    private fun startGl(surface: Surface) {
        check(EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) { "EGL" }
        val wanted = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, count, 0) && count[0] > 0) { "configuration EGL" }
        context = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        window = EGL14.eglCreateWindowSurface(display, configs[0], surface, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "contexte EGL" }

        val program = GLES20.glCreateProgram()
        for ((kind, source) in listOf(GLES20.GL_VERTEX_SHADER to VERTEX, GLES20.GL_FRAGMENT_SHADER to FRAGMENT)) {
            val shader = GLES20.glCreateShader(kind)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            GLES20.glAttachShader(program, shader)
        }
        GLES20.glLinkProgram(program)
        val linked = IntArray(1)
        GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, linked, 0)
        check(linked[0] != 0) { GLES20.glGetProgramInfoLog(program) }
        GLES20.glUseProgram(program)
        GLES20.glViewport(0, 0, width, height)

        val texture = IntArray(1)
        GLES20.glGenTextures(1, texture, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture[0])
        val shrunk = width < sourceWidth
        val near = if (width > sourceWidth) GLES20.GL_NEAREST else GLES20.GL_LINEAR
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, if (shrunk) GLES20.GL_LINEAR_MIPMAP_LINEAR else near)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, near)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        val levels = if (shrunk) 32 - Integer.numberOfLeadingZeros(maxOf(sourceWidth, sourceHeight)) else 1
        GLES30.glTexStorage2D(GLES20.GL_TEXTURE_2D, levels, GLES30.GL_RGBA8, sourceWidth, sourceHeight)
    }

    /** Donne une image (ARGB, sourceWidth × sourceHeight) à la puce. */
    fun draw(argb: IntArray) {
        pixels.clear()
        pixels.put(argb, 0, sourceWidth * sourceHeight).flip()
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, sourceWidth, sourceHeight, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        if (width < sourceWidth) GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3)
        EGLExt.eglPresentationTimeANDROID(display, window, System.nanoTime())
        check(EGL14.eglSwapBuffers(display, window)) { "eglSwapBuffers" }
        pending++
    }

    /** Remet à [out] les images prêtes, en attendant au plus [waitMs] que toutes le soient. */
    fun drain(waitMs: Long, out: (data: ByteArray, complete: Boolean) -> Unit) {
        val until = System.nanoTime() + waitMs * 1_000_000
        while (true) {
            val left = if (pending > 0) ((until - System.nanoTime()) / 1000).coerceAtLeast(0) else 0
            val i = codec.dequeueOutputBuffer(info, left)
            if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) continue
            if (i < 0) return
            val data = ByteArray(info.size)
            codec.getOutputBuffer(i)?.apply { position(info.offset); get(data) }
            codec.releaseOutputBuffer(i, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                header = data
                continue
            }
            pending = maxOf(0, pending - 1)
            val complete = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            // L'en-tête accompagne chaque image complète : le PC peut commencer par n'importe laquelle
            if (data.isNotEmpty()) out(if (complete) header + data else data, complete)
        }
    }

    fun requestComplete() = set(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0)

    fun setBitrate(value: Int) = set(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, value)

    private fun set(key: String, value: Int) = codec.setParameters(Bundle().apply { putInt(key, value) })

    fun release() {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (window != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, window)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        window = EGL14.EGL_NO_SURFACE
        context = EGL14.EGL_NO_CONTEXT
        runCatching { codec.stop() }
        codec.release()
        surface?.release()
        surface = null
    }

    private companion object {
        const val MIME = MediaFormat.MIMETYPE_VIDEO_AVC
        const val EGL_RECORDABLE_ANDROID = 0x3142

        // Un triangle plus grand que l'image ; la première ligne des pixels est en haut
        const val VERTEX = """#version 300 es
out vec2 at;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    at = vec2(p.x, 1.0 - p.y);
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
}"""

        // Un entier ARGB est rangé B, G, R, A en mémoire
        const val FRAGMENT = """#version 300 es
precision mediump float;
in highp vec2 at;
uniform sampler2D image;
out vec4 color;
void main() { color = vec4(texture(image, at).bgr, 1.0); }"""
    }
}
