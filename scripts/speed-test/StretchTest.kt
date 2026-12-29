import com.reboy.emulator.TimeStretch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** Vitesse du jeu : le son garde sa hauteur et sa continuité, à la bonne durée. */
fun main() {
    val rate = 48_000
    for (speed in listOf(0.5, 0.9, 1.1, 1.25, 1.5, 2.0)) {
        val stretch = TimeStretch(rate)
        val out = ArrayList<Short>()
        for (frame in 0 until 120) {
            val data = ShortArray(800 * 2) { i -> (sin((frame * 800 + i / 2) * 440.0 * 2 * PI / rate) * 10_000).toInt().toShort() }
            stretch.run(data, speed).forEach { out += it }
        }
        val left = out.filterIndexed { i, _ -> i % 2 == 0 }
        val seconds = left.size.toDouble() / rate
        check(abs(seconds - 2 / speed) < 0.06) { "$speed : $seconds s" }
        val mid = left.subList(left.size / 4, left.size * 3 / 4)
        val note = mid.zipWithNext().count { (a, b) -> a < 0 && b >= 0 } * rate.toDouble() / mid.size
        check(abs(note - 440) < 10) { "$speed : $note Hz" }
        check(mid.chunked(rate / 440 + 1).dropLast(1).all { c -> c.any { it > 7000 } }) { "$speed : trou dans le son" }
        println("vitesse $speed : ${"%.2f".format(seconds)} s, ${"%.0f".format(note)} Hz")
    }
}
