// Vérifie le rythme du mode fluidité (FrameTimeline.kt) : un objet qui avance à vitesse constante dans le
// jeu doit avancer du même pas à chaque rafraîchissement de l'écran, même si le moteur est irrégulier.
//   voir scripts/fluidity-test/timeline.sh
import com.reboy.ui.game.FrameTimeline
import java.util.Random
import kotlin.math.abs
import kotlin.system.exitProcess

fun simulate(consoleFps: Double, repeat: (Int) -> Boolean, hz: Int, target: Int, jitterMs: Double, slow: Double = 1.0): Triple<Double, Double, Double> {
    val random = Random(1)
    val line = FrameTimeline<Double>()
    val period = 1e9 / consoleFps
    val start = 5_000_000_000.0
    var frame = 0
    var shown = 0.0
    var previous = 0.0
    var before = Double.NaN
    val steps = mutableListOf<Double>()
    val late = mutableListOf<Double>()
    for (v in 0 until hz * 6) {
        val vsync = (start + v * 1e9 / hz).toLong()
        while (true) { // les images du moteur arrivées avant ce rafraîchissement
            val at = start + frame * period * slow + abs(random.nextGaussian()) * jitterMs * 1e6 / 2
            if (at > vsync) break
            line.push(frame.toDouble(), !repeat(frame), at.toLong(), period)
            frame++
        }
        val t = line.advance(vsync, target) { item, _ -> previous = shown; shown = item }
        val position = previous + (shown - previous) * t
        if (v > hz * 2) { steps += position - before; late += (vsync - start) / (period * slow) - position }
        before = position
    }
    val mean = steps.average()
    return Triple(mean, steps.maxOf { abs(it - mean) }, late.average() * period * slow / 1e6)
}

fun main() {
    var failed = false
    fun check(name: String, expected: Double, tolerance: Double, maxLate: Double, r: Triple<Double, Double, Double>) {
        val ok = abs(r.first - expected) < 0.02 * expected && r.second <= tolerance && r.third <= maxLate
        if (!ok) failed = true
        println("%s %s : pas moyen %.3f (attendu %.3f), écart max %.3f, retard %.1f ms".format(if (ok) "OK   " else "ÉCHEC", name, r.first, expected, r.second, r.third))
    }
    val gba = 59.7275
    check("jeu 60 FPS, écran 120 Hz", gba / 120, 0.1, 24.0, simulate(gba, { false }, 120, 120, 2.0))
    check("jeu 30 FPS, écran 120 Hz", gba / 120, 0.1, 42.0, simulate(gba, { it % 2 == 1 }, 120, 120, 2.0))
    check("jeu 20 FPS, écran 120 Hz", gba / 120, 0.1, 58.0, simulate(gba, { it % 3 != 0 }, 120, 120, 2.0))
    check("jeu 60 FPS, écran 90 Hz", gba / 90, 0.12, 24.0, simulate(gba, { false }, 90, 90, 2.0))
    check("jeu 30 FPS, écran 60 Hz", gba / 60, 0.15, 42.0, simulate(gba, { it % 2 == 1 }, 60, 60, 2.0))
    check("RPG Maker 40 FPS, écran 120 Hz", 40.0 / 120, 0.08, 34.0, simulate(40.0, { false }, 120, 120, 2.0))
    check("moteur ralenti à 45 FPS, écran 120 Hz", 45.0 / 120, 0.1, 30.0, simulate(60.0, { false }, 120, 120, 2.0, 60.0 / 45))
    // Vitesse du jeu : la cadence annoncée la comprend
    check("jeu 60 FPS à 150 %, écran 120 Hz", gba * 1.5 / 120, 0.12, 24.0, simulate(gba * 1.5, { false }, 120, 120, 2.0))
    check("jeu 30 FPS à 200 %, écran 120 Hz", gba * 2 / 120, 0.15, 24.0, simulate(gba * 2, { it % 2 == 1 }, 120, 120, 2.0))
    check("jeu 60 FPS à 50 %, écran 120 Hz", gba * 0.5 / 120, 0.1, 42.0, simulate(gba * 0.5, { false }, 120, 120, 2.0))
    // Rien à intercaler : l'image du jeu tout de suite, sans retard ajouté
    check("jeu 60 FPS, écran 60 Hz", gba / 60, 1.01, 20.0, simulate(gba, { false }, 60, 60, 2.0))
    if (failed) exitProcess(1)
}
