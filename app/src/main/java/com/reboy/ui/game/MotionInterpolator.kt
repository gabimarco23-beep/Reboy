package com.reboy.ui.game

import android.opengl.GLES20
import android.opengl.GLES30
import com.reboy.core.Platform
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Fait tourner les [MotionShaders] sur la carte graphique du téléphone (OpenGL ES 3) : trouve ce qui a bougé
 * entre deux images du jeu, puis prépare la carte des mouvements pour l'instant à dessiner.
 * Toutes les méthodes s'appellent sur le fil OpenGL ; un contexte neuf demande un nouvel objet.
 */
class MotionInterpolator(private val platform: Platform) {
    private val search = Pass(MotionShaders.SEARCH)
    private val agree = Pass(MotionShaders.AGREE)
    private val pick = Pass(MotionShaders.PICK)

    /** false si ce téléphone n'accepte pas les shaders : le jeu s'affiche alors normalement. */
    val ready = search.id != 0 && agree.id != 0 && pick.id != 0

    private val blocksW = (platform.frameWidth + MotionShaders.BLOCK - 1) / MotionShaders.BLOCK
    private val blocksH = (platform.frameHeight + MotionShaders.BLOCK - 1) / MotionShaders.BLOCK
    private val mapW = platform.frameWidth * MotionShaders.MAP_SCALE
    private val mapH = platform.frameHeight * MotionShaders.MAP_SCALE

    private var field = target(blocksW, blocksH)
    private var nextField = target(blocksW, blocksH)
    private val rough = target(blocksW, blocksH)
    private val map = target(mapW, mapH)

    /** Texture à donner au filtre graphique (uMotion). */
    val motionTexture get() = map.texture

    private val quad: FloatBuffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f, 1f, 1f, 1f, -1f, -1f, 1f, -1f)); position(0) }

    /** Écrans de la console (gauche, haut, droite, bas), en pixels de la console. */
    private val screens: IntArray = platform.run {
        val half = frameHeight / 2
        when (this) {
            Platform.NDS -> intArrayOf(0, 0, frameWidth, half, 0, half, frameWidth, frameHeight)
            // L'écran du bas de la 3DS (320) est centré sous celui du haut (400)
            Platform.N3DS -> intArrayOf(0, 0, frameWidth, half, 40, half, 360, frameHeight)
            else -> intArrayOf(0, 0, frameWidth, frameHeight, 0, 0, frameWidth, frameHeight)
        }
    }

    /** Cherche les mouvements entre deux images (une fois par nouvelle image du jeu). */
    fun findMotion(previous: Int, current: Int, factor: Int) {
        run(search, rough, blocksW, blocksH, previous, current, field.texture, factor)
        run(agree, nextField, blocksW, blocksH, previous, current, rough.texture, factor)
        field = nextField.also { nextField = field }
    }

    /** Prépare [motionTexture] pour l'instant [time], de 0 (image précédente) à 1 (image suivante). */
    fun prepare(previous: Int, current: Int, factor: Int, time: Float) {
        run(pick, map, mapW, mapH, previous, current, field.texture, factor, time)
    }

    private fun run(pass: Pass, out: Target, w: Int, h: Int, previous: Int, current: Int, vectors: Int, factor: Int, time: Float = 0f) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, out.framebuffer)
        GLES20.glViewport(0, 0, w, h)
        GLES20.glUseProgram(pass.id)
        bind(0, previous, pass.uPrev)
        bind(1, current, pass.uCur)
        bind(2, vectors, pass.uVectors)
        GLES20.glUniform1i(pass.uFactor, factor)
        GLES20.glUniform4iv(pass.uScreens, 2, screens, 0)
        if (pass.uTime >= 0) GLES20.glUniform1f(pass.uTime, time)
        GLES20.glVertexAttribPointer(pass.aPos, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glEnableVertexAttribArray(pass.aPos)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(pass.aPos)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    private fun bind(unit: Int, texture: Int, uniform: Int) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
        GLES20.glUniform1i(uniform, unit)
    }

    private class Target(val texture: Int, val framebuffer: Int)

    private fun target(w: Int, h: Int): Target {
        val texture = newTexture(GLES20.GL_NEAREST)
        // (128, 128) = aucun mouvement
        val still = ByteBuffer.allocateDirect(w * h * 4).apply { while (hasRemaining()) put(128.toByte()); position(0) }
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, still)
        val ids = IntArray(1)
        GLES20.glGenFramebuffers(1, ids, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, ids[0])
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        return Target(texture, ids[0])
    }

    private class Pass(fragment: String) {
        val id = GameRenderer.link(MotionShaders.VERTEX, fragment)
        val aPos = GLES20.glGetAttribLocation(id, "aPos")
        val uPrev = GLES20.glGetUniformLocation(id, "uPrev")
        val uCur = GLES20.glGetUniformLocation(id, "uCur")
        /** Mouvements lus en entrée : ceux de l'image d'avant, ou ceux trouvés à l'étape précédente. */
        val uVectors = GLES20.glGetUniformLocation(id, "uPrior").takeIf { it >= 0 } ?: GLES20.glGetUniformLocation(id, "uField")
        val uFactor = GLES20.glGetUniformLocation(id, "uFactor")
        val uScreens = GLES20.glGetUniformLocation(id, "uScreens")
        val uTime = GLES20.glGetUniformLocation(id, "uTime")
    }
}

/** Texture vide, liée, sans répétition au bord. */
internal fun newTexture(filter: Int): Int {
    val ids = IntArray(1)
    GLES20.glGenTextures(1, ids, 0)
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    return ids[0]
}
