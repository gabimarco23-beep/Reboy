package com.reboy.ui.game

import android.os.Handler
import android.os.HandlerThread
import android.view.Choreographer
import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Mode fluidité : demande une image à chaque rafraîchissement de l'écran, ou moins souvent si le joueur a
 * choisi moins que ce que l'écran affiche. Sur son propre fil, pour rester régulier quand l'interface travaille.
 */
class FramePacer(private val onVsync: (Long) -> Unit) {
    private val thread = HandlerThread("ReBoy-fluidite", android.os.Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val handler = Handler(thread.looper)

    // Utilisés seulement sur le fil du pacer
    private var target = 0
    private var posted = false
    private var next = 0L

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(vsync: Long) {
            posted = false
            if (target <= 0) return
            val interval = 1_000_000_000L / target
            if (vsync >= next - 2_000_000L) {
                next = if (vsync - next > interval) vsync + interval else next + interval
                onVsync(vsync)
            }
            post()
        }
    }

    private fun post() {
        if (posted) return
        posted = true
        Choreographer.getInstance().postFrameCallback(callback)
    }

    /** [fps] = 0 : arrêté. */
    fun setTarget(fps: Int) {
        handler.post {
            target = fps
            next = 0L
            if (fps > 0) post()
        }
    }

    fun release() {
        handler.post { target = 0 }
        thread.quitSafely()
    }
}

/** Fréquence la plus haute de l'écran, à sa définition actuelle (120 Hz sur beaucoup de téléphones récents). */
fun Display.maxRefreshRate(): Int = sameSizeModes().maxOf { it.refreshRate }.roundToInt()

/**
 * Le réglage de l'écran qui convient à [fps] images par seconde : un multiple si possible
 * (60 Hz pour 30 FPS), sinon juste au-dessus, sinon le plus rapide.
 */
fun Display.modeFor(fps: Int): Display.Mode {
    val modes = sameSizeModes().sortedBy { it.refreshRate }
    val enough = modes.filter { it.refreshRate > fps - 1 }
    return enough.firstOrNull { abs(it.refreshRate / fps - (it.refreshRate / fps).roundToInt()) < 0.02f }
        ?: enough.firstOrNull() ?: modes.last()
}

private fun Display.sameSizeModes(): List<Display.Mode> = supportedModes
    .filter { it.physicalWidth == mode.physicalWidth && it.physicalHeight == mode.physicalHeight }
    .ifEmpty { listOf(mode) }
