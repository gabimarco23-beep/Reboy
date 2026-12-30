package com.reboy.emulator

import android.graphics.Bitmap

/**
 * Fait tourner le moteur sur son propre fil d'exécution, au rythme de la console
 * (≈ 59,7 images par seconde pour GBA / GBC / NDS), pour que l'interface reste fluide.
 *
 * Le rythme est donné par le son quand il y en a (pas de craquements), sinon par une horloge.
 */
class EmulationLoop(
    private val core: EmulatorCore,
    private val frame: FrameBuffer,
    private val audio: AudioOutput?,
    /** Consoles lourdes (3DS) : demande à Android un processeur assez rapide pour tenir la cadence. */
    private val cpuHint: CpuHint? = null,
    /** Appelé à chaque nouvelle image (sur le fil d'émulation). */
    private val onFrame: (IntArray, Int, Int) -> Unit,
) {
    @Volatile var paused = true
    @Volatile var fastForward = false
    @Volatile var fastForwardSpeed = 3
    /** Vitesse du jeu en %, son compris ; à part de l'avance rapide. */
    @Volatile var speed = 100
    /** Images calculées par seconde, vitesse du jeu comprise. */
    val gameFps: Double get() = core.fps.coerceIn(20.0, 120.0) * speed / 100.0
    private val stretch = TimeStretch()
    @Volatile var desiredWidth = frame.width
    @Volatile var desiredHeight = frame.height

    /** Copie du son de chaque image (mode ReBoy Remote : le son part aussi vers le PC). */
    @Volatile var onAudio: ((ShortArray) -> Unit)? = null

    /** Images affichées pendant la dernière seconde. */
    @Volatile var fps = 0
        private set

    @Volatile private var running = false
    private var thread: Thread? = null

    /** Vrai quand l'écran sait prendre l'image sur la carte graphique et que personne n'a besoin des pixels. */
    @Volatile var directWanted: () -> Boolean = { false }
    @Volatile var onDirectFrame: () -> Unit = {}
    @Volatile private var lastDirect = false

    fun start() {
        if (running) return
        running = true
        thread = Thread(::loop, "ReBoy-emulation").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    /** Signale immédiatement l'arrêt sans bloquer le fil de l'interface. */
    fun requestStop() {
        running = false
        paused = true
    }

    /** Arrête le fil et attend qu'il ait fini l'image en cours. */
    fun stop() {
        running = false
        thread?.join(2000)
        thread = null
    }

    /** Copie de l'image actuelle (captures d'écran, aperçus des sauvegardes rapides). */
    fun snapshot(): Bitmap = synchronized(frame) {
        if (lastDirect) core.readDirect(frame)
        Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
    }

    private fun loop() {
        cpuHint?.open()
        try {
            frames()
        } finally {
            cpuHint?.close()
        }
    }

    private fun frames() {
        var next = System.nanoTime()
        var secondStart = next
        var frames = 0
        while (running) {
            if (paused) {
                Thread.sleep(16)
                next = System.nanoTime()
                continue
            }
            val ff = fastForward
            val started = System.nanoTime()
            if (ff) repeat(fastForwardSpeed.coerceIn(2, 10) - 1) { core.runFrameNoCopy(frame) }
            synchronized(frame) {
                lastDirect = core.canRunDirect && directWanted()
                if (lastDirect) {
                    if (core.runFrameDirect()) onDirectFrame()
                    return@synchronized
                }
                val dw = desiredWidth
                val dh = desiredHeight
                if (dw > 0 && dh > 0 && (dw != frame.width || dh != frame.height)) {
                    frame.resize(dw, dh)
                }
                core.runFrame(frame)
                onFrame(frame.pixels, frame.width, frame.height)
            }
            cpuHint?.report(System.nanoTime() - started, (1_000_000_000.0 / gameFps).toLong())
            val pace = speed
            var samples = core.drainAudio()
            if (pace == 100) stretch.clear()
            else if (!ff && samples != null) samples = stretch.run(samples, pace / 100.0)
            if (!ff && samples != null) onAudio?.invoke(samples)
            if (!ff && samples != null && audio != null) audio.writePaced(samples)

            frames++
            val now = System.nanoTime()
            if (now - secondStart >= 1_000_000_000L) {
                fps = frames; frames = 0; secondStart = now
            }
            // Horloge de secours : jamais plus vite que la console (et rattrapage limité si on est en retard).
            // La cadence est relue à chaque image : un jeu RPG Maker peut la changer en cours de partie.
            next += (1_000_000_000.0 / gameFps).toLong()
            val wait = next - System.nanoTime()
            if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
            else if (wait < -100_000_000L) next = System.nanoTime()
        }
    }
}
