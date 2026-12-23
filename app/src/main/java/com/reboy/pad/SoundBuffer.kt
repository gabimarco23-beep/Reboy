package com.reboy.pad

/**
 * Réserve de son reçu du PC, stéréo entrelacé. Le réseau livre par à-coups et les deux horloges ne vont pas
 * exactement à la même vitesse : la lecture accélère ou ralentit très légèrement (± 1 %) pour garder la même réserve.
 */
class SoundBuffer(rate: Int = 48_000) {
    private val target = rate * TARGET_MS / 1000
    private val ring = ShortArray(rate * MAX_MS / 1000 * 2)
    private val capacity = ring.size / 2
    private var head = 0L // prochaine image à lire
    private var tail = 0L
    private var fraction = 0.0
    private var primed = false

    @Synchronized
    fun push(samples: ShortArray) {
        for (i in 0 until samples.size / 2) {
            val at = (tail++ % capacity).toInt() * 2
            ring[at] = samples[2 * i]
            ring[at + 1] = samples[2 * i + 1]
        }
        // Trop de retard : on saute à la réserve voulue
        if (tail - head > capacity) head = tail - target
        if (tail - head >= target) primed = true
    }

    /** Remplit [out] ; du silence quand la réserve est vide, jusqu'à ce qu'elle soit refaite. */
    @Synchronized
    fun pull(out: ShortArray) {
        val fill = (tail - head).toDouble()
        val step = 1 + ((fill - target) / target * 0.01).coerceIn(-0.01, 0.01)
        for (i in 0 until out.size / 2) {
            if (primed && tail - head < 2) primed = false
            if (!primed) {
                out[2 * i] = 0
                out[2 * i + 1] = 0
                continue
            }
            for (c in 0..1) {
                val a = ring[(head % capacity).toInt() * 2 + c]
                val b = ring[((head + 1) % capacity).toInt() * 2 + c]
                out[2 * i + c] = (a + (b - a) * fraction).toInt().toShort()
            }
            fraction += step
            head += fraction.toLong()
            fraction -= fraction.toLong()
        }
    }

    private companion object {
        const val TARGET_MS = 60
        const val MAX_MS = 200
    }
}
