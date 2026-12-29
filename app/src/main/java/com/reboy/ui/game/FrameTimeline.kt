package com.reboy.ui.game

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Mode fluidité : dit quelles images du jeu montrer, et où l'on se trouve entre les deux, à chaque
 * rafraîchissement de l'écran. Toutes les durées sont en nanosecondes.
 *
 * Pour intercaler une image, il faut connaître la suivante : le jeu est donc montré avec un léger retard,
 * d'une image du jeu (environ 20 ms à 60 FPS, 37 ms à 30 FPS), et seulement quand il y a de quoi intercaler.
 *
 * Un jeu à 30 FPS produit deux fois chaque image sur une console à 60 : c'est la cadence, mesurée ici
 * d'après les images qui changent vraiment.
 */
class FrameTimeline<T : Any> {
    private class Entry<T>(val item: T, val time: Double, val span: Double)

    private val queue = ArrayDeque<Entry<T>>()
    private val gaps = IntArray(9) { 1 }
    private var gapIndex = 0
    private var sinceChange = 0
    private var clock = 0.0
    private var period = 0.0
    private var nominal = 0.0

    private var current: Entry<T>? = null
    private var delay = -1.0
    private var lastVsync = 0L

    /** Images de la console entre deux vrais changements (1 = jeu à 60 FPS, 2 = 30 FPS, 3 = 20 FPS). */
    val cadence: Int get() = gaps.sorted()[6]

    /** Une image vient de sortir du moteur. [changed] = false si elle est identique à la précédente. Renvoie l'image abandonnée. */
    fun push(item: T?, changed: Boolean, now: Long, nominalPeriod: Double): T? {
        // Le fil du moteur est irrégulier : on lisse ses heures d'arrivée pour des mouvements réguliers.
        if (nominal != nominalPeriod) {
            nominal = nominalPeriod
            period = nominalPeriod
        }
        val error = now - (clock + period)
        if (abs(error) > 80e6) {
            clock = now.toDouble()
            period = nominal
        } else {
            clock += period + error * 0.12
            period = (period + error * 0.01).coerceIn(nominal * 0.8, nominal * 3)
        }
        sinceChange++
        if (!changed || item == null) return null
        // Une longue pause (texte affiché, menu) ne dit rien sur la cadence du jeu
        if (sinceChange <= 3) {
            gaps[gapIndex] = sinceChange
            gapIndex = (gapIndex + 1) % gaps.size
        }
        queue.addLast(Entry(item, clock, min(sinceChange, cadence) * period))
        sinceChange = 0
        return if (queue.size > MAX_WAITING) queue.removeFirst().item else null
    }

    /**
     * Avance jusqu'à l'instant [vsync] pour un écran à [target] images par seconde. [show] est appelé pour chaque
     * nouvelle image ; son second paramètre dit si des images seront intercalées avant elle.
     * Renvoie la position entre l'image précédente (0) et la dernière montrée (1).
     */
    fun advance(vsync: Long, target: Int, show: (T, Boolean) -> Unit): Float {
        val frame = cadence * period
        val worthIt = nominal > 0 && 1e9 / (cadence * nominal) < target * 0.95
        val wanted = if (worthIt) frame + MARGIN else 0.0
        // Le retard change en douceur : ni saut ni arrêt visible quand la cadence du jeu change.
        val step = (vsync - lastVsync).coerceIn(0L, 50_000_000L) * 0.12
        delay = if (delay < 0) wanted else delay + (wanted - delay).coerceIn(-step, step)
        lastVsync = vsync
        if (delay == 0.0) {
            while (queue.isNotEmpty()) queue.removeFirst().let { current = it; show(it.item, false) }
            return 1f
        }
        val time = vsync - delay
        while (queue.isNotEmpty() && current.let { it == null || time > it.time }) {
            val next = queue.removeFirst()
            current = next
            show(next.item, time <= next.time || queue.isEmpty())
        }
        val now = current ?: return 1f
        return (1 - (now.time - time) / max(now.span, 1.0)).coerceIn(0.0, 1.0).toFloat()
    }

    /** Vide la file (mode coupé, avance rapide) ; renvoie les images en attente, de la plus ancienne à la plus récente. */
    fun drain(): List<T> {
        val left = queue.map { it.item }
        queue.clear()
        current = null
        delay = -1.0
        return left
    }

    private companion object {
        /** Marge pour une image qui sort du moteur un peu en retard. */
        const val MARGIN = 4e6
        const val MAX_WAITING = 6
    }
}
