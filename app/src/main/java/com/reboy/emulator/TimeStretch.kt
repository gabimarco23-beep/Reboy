package com.reboy.emulator

import kotlin.math.sqrt

/**
 * Accélère ou ralentit le son sans changer sa hauteur, pour la vitesse du jeu.
 * Le son est découpé en petits morceaux remis bout à bout, chacun choisi là où il prolonge
 * le mieux le précédent (WSOLA). Même calcul que `stretch.rs` sur le PC.
 */
class TimeStretch(rate: Int = 48_000) {
    /** Morceaux de 12 ms, cherchés à 8 ms près. */
    private val half = rate * 12 / 1000
    private val search = rate * 8 / 1000
    private val step = (half / 96).coerceAtLeast(1)

    /** Stéréo entrelacée, comme tout ce qui suit ; [count] = nombre d'échantillons par voie. */
    private var input = ShortArray(rate / 2)
    private var count = 0
    private var pos = 0.0

    /** Ce qui suit naturellement le dernier morceau : le prochain s'y fond. */
    private val tail = ShortArray(half * 2)

    fun clear() {
        count = 0
        pos = 0.0
        tail.fill(0)
    }

    /** [speed] : 1,5 = une fois et demie plus vite. */
    fun run(data: ShortArray, speed: Double): ShortArray {
        if (speed <= 0.0) return data
        if ((count * 2 + data.size) > input.size) input = input.copyOf((count * 2 + data.size) * 2)
        data.copyInto(input, count * 2)
        count += data.size / 2
        var pieces = 0
        var p = pos
        while (p.toInt() + search + half * 2 <= count) { pieces++; p += half * speed }
        val out = ShortArray(pieces * half * 2)
        for (n in 0 until pieces) {
            val start = best(pos.toInt())
            for (i in 0 until half) {
                val t = i.toFloat() / half
                for (c in 0..1) {
                    out[(n * half + i) * 2 + c] = (tail[i * 2 + c] * (1 - t) + input[(start + i) * 2 + c] * t).toInt().toShort()
                }
            }
            input.copyInto(tail, 0, (start + half) * 2, (start + half * 2) * 2)
            pos += half * speed
        }
        val done = (pos.toInt() - search).coerceIn(0, count)
        input.copyInto(input, 0, done * 2, count * 2)
        count -= done
        pos -= done
        return out
    }

    /** Le début, autour de [at], dont le son ressemble le plus à la suite du morceau précédent. */
    private fun best(at: Int): Int {
        var best = at
        var bestScore = score(at)
        for (start in (at - search).coerceAtLeast(0)..at + search step step) {
            val s = score(start)
            if (s > bestScore) { best = start; bestScore = s }
        }
        return best
    }

    private fun score(start: Int): Float {
        var dot = 0f
        var energy = 1f
        for (i in 0 until half step step) {
            val a = (tail[i * 2] + tail[i * 2 + 1]).toFloat()
            val b = (input[(start + i) * 2] + input[(start + i) * 2 + 1]).toFloat()
            dot += a * b
            energy += b * b
        }
        return dot / sqrt(energy)
    }
}
