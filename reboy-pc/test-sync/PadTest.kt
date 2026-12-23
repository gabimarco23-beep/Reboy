// Le mode ReboyRemote : la manette de l'appli Android joue à un vrai jeu NDS sur ReBoy PC. Lancé par scripts/pad-test.sh.
import com.reboy.pad.PadLink
import com.reboy.pad.PadScreen
import com.reboy.pad.SoundBuffer
import com.reboy.pad.PadStatus
import com.reboy.sync.SyncProtocol
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

const val PHONE = "00112233445566778899aabbccddeeff"
const val A = 8

fun expect(what: String, seconds: Int = 10, ok: () -> Boolean) {
    val until = System.nanoTime() + seconds * 1_000_000_000L
    while (!ok()) {
        if (System.nanoTime() > until) { println("✗ $what"); kotlin.system.exitProcess(1) }
        Thread.sleep(10)
    }
    println("✓ $what")
}

fun readJpeg(data: ByteArray, at: Int): PadScreen {
    val b = javax.imageio.ImageIO.read(java.io.ByteArrayInputStream(data, at, data.size - at))
    return PadScreen(b.width, b.height, IntArray(b.width * b.height).also { b.getRGB(0, 0, b.width, b.height, it, 0, b.width) })
}

/** Le PC et le téléphone n'ont pas exactement la même horloge : aucun trou, et un retard qui reste petit. */
fun testSound() {
    for (perPush in listOf(796, 800, 804)) {
        val sound = SoundBuffer()
        val out = ShortArray(800 * 2)
        var holes = 0
        repeat(3_000) { n ->
            sound.push(ShortArray(perPush * 2) { 1000 })
            sound.pull(out)
            if (n > 10) holes += out.count { it.toInt() == 0 }
        }
        expect("son sans trou, $perPush échantillons pour 800") { holes == 0 }
    }
}

/** args : code d'association, dossier où écrire l'image reçue, facteur attendu (1 ou 2). */
fun main(args: Array<String>) {
    testSound()
    val pc = SyncProtocol.pair("127.0.0.1", SyncProtocol.PORT, PHONE, "Téléphone de test", args[0])
    var status = PadStatus()
    var delay = -1
    val frames = AtomicInteger()
    var size = 0 to 0
    var last = IntArray(0)
    var view = PadScreen.View.BOTTOM
    val sound = AtomicInteger()
    fun connect() = PadLink(
        SyncProtocol.connectPad(pc, PHONE), { status = it },
        { synchronized(frames) { size = it.width to it.height; last = it.pixels.copyOf(); view = it.view }; frames.incrementAndGet() }, { delay = it },
        { sound.addAndGet(it.size / 2) }, ::readJpeg,
    )
    // Couleur au point (x, y), de 0 à 1
    fun at(x: Float, y: Float) = synchronized(frames) {
        if (last.isEmpty()) 0 else last[(y * size.second).toInt() * size.first + (x * size.first).toInt()] and 0xffffff
    }

    val pad = connect()
    val run = thread { runCatching { pad.run() } }
    expect("le PC annonce le jeu ouvert") { status.platform == "nds" && status.title == "Test NDS" }
    expect("l'écran du bas arrive", 20) { frames.get() > 0 }
    val k = args[2].toInt()
    expect("à la bonne définition") { size == 256 * k to 192 * k }
    expect("le délai est mesuré") { delay in 0..500 }
    println("  aller-retour : $delay ms")

    val before = at(0.75f, 0.25f)
    pad.touch(0.75f, 0.25f, true)
    expect("toucher l'écran du téléphone dessine dans le jeu") { at(0.75f, 0.25f) != before }
    pad.touch(0f, 0f, false)

    pad.openMenu()
    expect("le bouton menu ouvre le menu du PC") { status.menuOpen }
    pad.button(0, true); pad.button(0, false)
    expect("B referme le menu") { !status.menuOpen }
    pad.toggleFastForward()
    expect("avance rapide") { status.fastForward }
    pad.toggleFastForward()
    expect("vitesse normale") { !status.fastForward }

    expect("aucun son avant de l'avoir demandé") { sound.get() == 0 }

    // Tout le jeu sur le téléphone, comme la manette de la Wii U
    fun save(name: String) = synchronized(frames) {
        val img = java.awt.image.BufferedImage(size.first, size.second, java.awt.image.BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, size.first, size.second, last, 0, size.first)
        javax.imageio.ImageIO.write(img, "png", File(args[1].replace(".png", "-$name.png")))
    }
    expect("le PC sait envoyer tout le jeu") { status.canPlayHere }
    pad.playHere(true)
    expect("les deux écrans arrivent") { view == PadScreen.View.GAME && size == 256 * k to 384 * k }
    expect("l'écran du haut est à sa place") { at(0.14f, 0.42f).let { (it shr 16) > 150 && (it and 0xff) < 100 } }
    save("jeu")
    val s0 = sound.get()
    Thread.sleep(2_000)
    val rate = (sound.get() - s0) / 2
    println("  son : $rate échantillons par seconde")
    // En 4×, une machine de test sans carte graphique fait tourner le jeu au ralenti, et son son avec
    expect("le son arrive") { if (k == 1) rate in 40_000..60_000 else sound.get() > s0 }
    pad.openMenu()
    expect("le menu du PC s'affiche sur le téléphone") { view == PadScreen.View.WINDOW && status.menuOpen && size.first == 1024 }
    Thread.sleep(500)
    save("menu")
    // Toucher « Reprendre » avec le doigt
    val (tx, ty) = args[3].split(',').map { it.toFloat() }
    pad.touch(tx, ty, true)
    pad.touch(0f, 0f, false)
    expect("toucher un bouton du menu le presse") { !status.menuOpen }
    expect("et le jeu revient") { view == PadScreen.View.GAME }
    pad.playHere(false)
    expect("retour à l'écran du bas seul") { view == PadScreen.View.BOTTOM && size == 256 * k to 192 * k }

    // Un autre branchement prend la place, sans bloquer
    val n = frames.get()
    val second = connect()
    thread { runCatching { second.run() } }
    run.join(5_000)
    expect("une nouvelle connexion remplace l'ancienne") { !run.isAlive }
    expect("et reçoit l'écran") { frames.get() > n }
    // Appui sur A, puis coupure brutale : le script vérifie que le PC continue
    second.button(A, true)
    Thread.sleep(300)
    val img = java.awt.image.BufferedImage(size.first, size.second, java.awt.image.BufferedImage.TYPE_INT_RGB)
    synchronized(frames) { img.setRGB(0, 0, size.first, size.second, last, 0, size.first) }
    javax.imageio.ImageIO.write(img, "png", File(args[1]))
    second.close()
    println("Tout est bon.")
    kotlin.system.exitProcess(0)
}
