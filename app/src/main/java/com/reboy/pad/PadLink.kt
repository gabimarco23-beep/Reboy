package com.reboy.pad

import com.reboy.sync.SecureLink
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.zip.Inflater
import kotlin.math.roundToInt

/** Ce que le PC affiche en ce moment. */
data class PadStatus(
    /** « gba », « gbc », « nds », « rpgm », « 3ds », « wiiu », ou null hors d'un jeu. */
    val platform: String? = null,
    val menuOpen: Boolean = false,
    val fastForward: Boolean = false,
    val title: String = "",
    /** Ce PC sait envoyer tout le jeu, avec le son. */
    val canPlayHere: Boolean = false,
    /** Ce PC comprend les sticks et le texte. */
    val fullControls: Boolean = false,
    /** Le jeu attend un texte : c'est le moment de montrer le clavier. */
    val wantsText: Boolean = false,
)

/** Image reçue du PC, une couleur ARGB par pixel. */
class PadScreen(val width: Int, val height: Int, val pixels: IntArray, val view: View = View.BOTTOM) {
    enum class View {
        /** Écran du bas de la NDS ou de la 3DS, ou celui du GamePad de la Wii U. */
        BOTTOM,
        /** Tout l'écran du jeu. */
        GAME,
        /** La fenêtre de ReBoy PC : choix d'un jeu, menus. */
        WINDOW,
    }
}

/**
 * Mode ReboyRemote, côté téléphone (voir reboy-pc/src/pad.rs) : envoie les touches, reçoit l'écran du bas,
 * ou tout le jeu avec le son ([playHere]).
 * Sans rien d'Android, pour être testé contre le vrai programme du PC.
 */
class PadLink(
    private val link: SecureLink,
    private val onStatus: (PadStatus) -> Unit,
    /** L'image n'est valable que pendant l'appel. */
    private val onScreen: (PadScreen) -> Unit,
    /** Temps d'aller-retour, en millisecondes. */
    private val onDelay: (Int) -> Unit = {},
    /** Son du jeu : stéréo entrelacé, 48 kHz. */
    private val onSound: (ShortArray) -> Unit = {},
    /** Lit le JPEG placé dans le tableau à partir de la position donnée ; couleurs ARGB, ou null s'il est abîmé. */
    private val readJpeg: (ByteArray, Int) -> PadScreen? = { _, _ -> null },
) {
    // L'envoi a son propre fil : une touche ne bloque jamais l'interface
    private val outbox = LinkedBlockingQueue<ByteArray>()
    @Volatile private var open = true
    private var mask = 0
    private val sticks = ByteArray(4)
    @Volatile private var fullControls = false
    private var rgb = ByteArray(0)
    private var spare = ByteArray(0)
    private var screen: PadScreen? = null
    @Volatile private var wanted = false
    @Volatile private var able = false
    private var asked = false

    /** Tient la liaison jusqu'à ce qu'elle se coupe ou que [close] soit appelé. Bloquant. */
    fun run() {
        link.setTimeout(4_000)
        val sender = Thread({ sendAll() }, "ReBoy-manette").apply { priority = Thread.MAX_PRIORITY; start() }
        try {
            while (open) receive(link.receive())
        } catch (e: IOException) {
            if (open) throw e
        } finally {
            close()
            sender.interrupt()
        }
    }

    fun close() {
        open = false
        runCatching { link.close() }
    }

    /** [bit] = numéro libretro du bouton. */
    @Synchronized
    fun button(bit: Int, pressed: Boolean) {
        val next = if (pressed) mask or (1 shl bit) else mask and (1 shl bit).inv()
        if (next == mask) return
        mask = next
        outbox += byteArrayOf(BUTTONS, mask.toByte(), (mask shr 8).toByte())
    }

    /** De -1 à 1, y vers le bas. */
    fun leftStick(x: Float, y: Float) = stick(0, x, y)

    fun rightStick(x: Float, y: Float) = stick(2, x, y)

    @Synchronized
    private fun stick(at: Int, x: Float, y: Float) {
        val nx = (x * 127).roundToInt().coerceIn(-127, 127).toByte()
        val ny = (y * 127).roundToInt().coerceIn(-127, 127).toByte()
        // Un PC pas à jour coupe la liaison quand il reçoit un message inconnu
        if (!fullControls || sticks[at] == nx && sticks[at + 1] == ny) return
        sticks[at] = nx
        sticks[at + 1] = ny
        outbox += byteArrayOf(STICKS) + sticks
    }

    /** Texte pour le PC : ses champs, ou le jeu s'il en attend. « \b » efface, « \n » valide. */
    fun type(text: String) {
        if (fullControls) text.chunked(500).forEach { outbox += byteArrayOf(TEXT) + it.toByteArray() }
    }

    /** Position sur l'écran du bas, de 0 à 1. */
    fun touch(x: Float, y: Float, down: Boolean) {
        val px = (x * 65536).toInt().coerceIn(0, 65535)
        val py = (y * 65536).toInt().coerceIn(0, 65535)
        outbox += byteArrayOf(TOUCH, if (down) 1 else 0, px.toByte(), (px shr 8).toByte(), py.toByte(), (py shr 8).toByte())
    }

    fun openMenu() { outbox += byteArrayOf(COMMAND, 1) }

    fun toggleFastForward() { outbox += byteArrayOf(COMMAND, 2) }

    /** Wii U : passe de la télé au GamePad, ou l'inverse. */
    fun switchScreen() { if (fullControls) outbox += byteArrayOf(COMMAND, 3) }

    /** Demande tout le jeu ici (vrai), ou seulement l'écran du bas (NDS, 3DS). Sans effet sur un PC pas à jour. */
    @Synchronized
    fun playHere(on: Boolean) {
        wanted = on
        if (able && asked != on) {
            asked = on
            outbox += byteArrayOf(MODE, if (on) 1 else 0)
        }
    }

    private fun sendAll() {
        try {
            var nextPing = 0L
            while (open) {
                val now = System.nanoTime() / 1_000_000
                if (now >= nextPing) {
                    nextPing = now + 1_000
                    link.send(byteArrayOf(PING) + ByteArray(4) { (now shr (8 * it)).toByte() })
                }
                outbox.poll(nextPing - now, TimeUnit.MILLISECONDS)?.let(link::send)
            }
        } catch (_: InterruptedException) {
        } catch (_: IOException) {
            runCatching { link.close() }
        }
    }

    private fun receive(m: ByteArray) {
        when (m.firstOrNull()) {
            STATUS -> {
                val s = PadStatus(
                    platform = listOf(null, "gba", "gbc", "nds", "rpgm", "3ds", "wiiu", "n64").getOrNull(m[1].toInt()),
                    menuOpen = m[2].toInt() and 1 != 0,
                    fastForward = m[2].toInt() and 2 != 0,
                    title = String(m, 3, m.size - 3, Charsets.UTF_8),
                    canPlayHere = m[2].toInt() and 4 != 0,
                    fullControls = m[2].toInt() and 8 != 0,
                    wantsText = m[2].toInt() and 16 != 0,
                )
                able = s.canPlayHere
                fullControls = s.fullControls
                playHere(wanted)
                onStatus(s)
            }
            SOUND -> onSound(ShortArray((m.size - 1) / 2) { ((m[1 + 2 * it].toInt() and 0xff) or (m[2 + 2 * it].toInt() shl 8)).toShort() })
            SCREEN -> {
                // Accusé tout de suite : le PC peut préparer l'image suivante pendant que celle-ci se dessine
                outbox += byteArrayOf(ACK)
                onScreen(decode(m))
            }
            PONG -> {
                val now = (System.nanoTime() / 1_000_000).toInt()
                val then = (0 until 4).fold(0) { acc, i -> acc or ((m[1 + i].toInt() and 0xff) shl (8 * i)) }
                onDelay(now - then)
            }
            else -> throw IOException("message inconnu")
        }
    }

    private fun decode(m: ByteArray): PadScreen {
        val flags = m[1].toInt()
        val view = if (flags and GAME != 0) PadScreen.View.GAME else if (flags and WINDOW != 0) PadScreen.View.WINDOW else PadScreen.View.BOTTOM
        fun u16(i: Int) = (m[i].toInt() and 0xff) or ((m[i + 1].toInt() and 0xff) shl 8)
        val w = u16(2)
        val h = u16(4)
        if (w !in 1..1024 || h !in 1..1024) throw IOException("taille d'image")
        if (flags and JPEG != 0) {
            val s = readJpeg(m, 6)?.takeIf { it.width == w && it.height == h } ?: throw IOException("image abîmée")
            return PadScreen(w, h, s.pixels, view)
        }
        val data = spare.takeIf { it.size == w * h * 3 } ?: ByteArray(w * h * 3)
        val inflater = Inflater()
        try {
            inflater.setInput(m, 6, m.size - 6)
            var n = 0
            while (n < data.size) {
                val k = inflater.inflate(data, n, data.size - n)
                if (k <= 0) throw IOException("image coupée")
                n += k
            }
        } catch (e: java.util.zip.DataFormatException) {
            throw IOException("image abîmée", e)
        } finally {
            inflater.end()
        }
        if (flags and DELTA != 0) {
            if (rgb.size != data.size) throw IOException("image de départ absente")
            for (i in data.indices) data[i] = (data[i].toInt() xor rgb[i].toInt()).toByte()
        }
        spare = rgb
        rgb = data
        val out = screen?.takeIf { it.width == w && it.height == h && it.view == view } ?: PadScreen(w, h, IntArray(w * h), view).also { screen = it }
        var j = 0
        for (i in out.pixels.indices) {
            out.pixels[i] = (0xff shl 24) or ((data[j].toInt() and 0xff) shl 16) or ((data[j + 1].toInt() and 0xff) shl 8) or (data[j + 2].toInt() and 0xff)
            j += 3
        }
        return out
    }

    private companion object {
        const val BUTTONS: Byte = 1
        const val TOUCH: Byte = 2
        const val ACK: Byte = 3
        const val COMMAND: Byte = 4
        const val PING: Byte = 5
        const val MODE: Byte = 6
        const val STICKS: Byte = 7
        const val TEXT: Byte = 8
        const val STATUS: Byte = 1
        const val SCREEN: Byte = 2
        const val PONG: Byte = 3
        const val SOUND: Byte = 4
        const val DELTA = 1
        const val GAME = 2
        const val WINDOW = 4
        const val JPEG = 8
    }
}
