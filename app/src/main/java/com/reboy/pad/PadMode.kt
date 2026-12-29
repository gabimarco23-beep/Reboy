package com.reboy.pad

import android.app.Application
import android.graphics.BitmapFactory
import android.net.wifi.WifiManager
import android.util.Log
import com.reboy.core.EmuButton
import com.reboy.emulator.AudioOutput
import com.reboy.remote.ReBoyCast
import com.reboy.sync.SyncManager
import com.reboy.sync.SyncProtocol
import com.reboy.sync.SyncRefused
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Où en est la liaison avec le PC. */
data class PadState(
    val phase: Phase = Phase.SEARCHING,
    val status: PadStatus = PadStatus(),
    /** Aller-retour en millisecondes ; -1 = pas encore mesuré. */
    val delayMs: Int = -1,
    /** Ce que montre l'image reçue, et sa forme (largeur / hauteur) ; null = pas encore d'image. */
    val view: PadScreen.View? = null,
    val aspect: Float = 4f / 3f,
) {
    enum class Phase { SEARCHING, CONNECTED, NOT_FOUND, FORGOTTEN }
}

/**
 * Mode ReboyRemote : ReBoy PC fait tourner les jeux, le téléphone est la manette avec, au choix, tout l'écran
 * du jeu et le son (comme la manette de la Wii U), ou seulement l'écran tactile du bas (NDS, 3DS) ou du GamePad (Wii U). Utilise le PC associé dans Paramètres > Sauvegardes (voir [SyncManager]).
 */
class PadMode(private val app: Application, private val sync: SyncManager) {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _state = MutableStateFlow(PadState())
    val state: StateFlow<PadState> = _state.asStateFlow()

    @Volatile private var link: PadLink? = null

    @Volatile private var here = true

    /** Dernière image reçue : à lire dans [withScreen]. */
    private var screen: PadScreen? = null
    private val screenLock = Any()
    val screenVersion = AtomicLong()

    fun start() {
        ReBoyCast.stop()
        _state.value = PadState()
        _active.value = true
    }

    fun stop() { _active.value = false }

    /** Tout le jeu sur le téléphone (vrai), ou sur l'écran du PC. */
    fun playHere(on: Boolean) {
        here = on
        link?.playHere(on)
        // L'image d'avant n'est plus valable ; la suivante remettra sa forme
        synchronized(screenLock) { screen = null }
        _state.update { it.copy(view = null) }
    }

    /** Garde la liaison ouverte et la reprend si elle se coupe, jusqu'à l'annulation. */
    suspend fun keepConnected() {
        // Sans cela, Android met le Wi-Fi en veille entre deux paquets : 50 à 100 ms de retard sur les touches
        val wifi = app.getSystemService(WifiManager::class.java)?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ReBoy:manette")
        try {
            wifi?.acquire()
            while (true) {
                try {
                    playOnce()
                    _state.value = PadState()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.i(TAG, "Liaison : $e")
                    val forgotten = e is SyncRefused && e.status == SyncProtocol.UNKNOWN_DEVICE
                    _state.value = PadState(if (forgotten) PadState.Phase.FORGOTTEN else PadState.Phase.NOT_FOUND)
                }
                delay(1_000)
            }
        } finally {
            if (wifi?.isHeld == true) wifi.release()
        }
    }

    /** Joue le son reçu : l'écriture dans [AudioOutput] attend la place, ce qui donne le rythme. */
    private fun startSound(sound: SoundBuffer, open: () -> Boolean) = Thread({
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
        val output = AudioOutput()
        val chunk = ShortArray(48_000 / 200 * 2) // 5 ms
        try {
            while (open()) {
                sound.pull(chunk)
                output.writePaced(chunk)
            }
        } finally {
            output.release()
        }
    }, "ReBoy-son-PC").start()

    private fun readJpeg(data: ByteArray, at: Int): PadScreen? {
        val b = BitmapFactory.decodeByteArray(data, at, data.size - at) ?: return null
        val pixels = IntArray(b.width * b.height)
        b.getPixels(pixels, 0, b.width, 0, 0, b.width, b.height)
        return PadScreen(b.width, b.height, pixels).also { b.recycle() }
    }

    private suspend fun playOnce() = coroutineScope {
        val sound = SoundBuffer()
        // Une fois la liaison fermée, le fil du son s'arrête aussi
        val open = AtomicBoolean(true)
        var soundOn = false
        val pad = withContext(Dispatchers.IO) {
            PadLink(
                sync.connectPad(),
                onStatus = { s -> _state.update { it.copy(phase = PadState.Phase.CONNECTED, status = s) } },
                onScreen = { s ->
                    synchronized(screenLock) {
                        val copy = screen?.takeIf { it.width == s.width && it.height == s.height && it.view == s.view }
                            ?: PadScreen(s.width, s.height, IntArray(s.pixels.size), s.view).also { screen = it }
                        s.pixels.copyInto(copy.pixels)
                    }
                    val aspect = s.width.toFloat() / s.height
                    val shown = _state.value
                    if (shown.view != s.view || shown.aspect != aspect) _state.update { it.copy(view = s.view, aspect = aspect) }
                    screenVersion.incrementAndGet()
                },
                onDelay = { ms -> _state.update { it.copy(delayMs = if (it.delayMs < 0) ms else (it.delayMs * 3 + ms) / 4) } },
                onSound = { s ->
                    sound.push(s)
                    if (!soundOn) {
                        soundOn = true
                        startSound(sound, open::get)
                    }
                },
                readJpeg = ::readJpeg,
            )
        }
        link = pad
        pad.playHere(here)
        try {
            async(Dispatchers.IO) { pad.run() }.await()
        } finally {
            link = null
            open.set(false)
            pad.close()
        }
    }

    fun <T> withScreen(block: (PadScreen?) -> T): T = synchronized(screenLock) { block(screen) }

    fun button(b: EmuButton, pressed: Boolean) { link?.button(b.libretroId, pressed) }

    fun leftStick(x: Float, y: Float) { link?.leftStick(x, y) }

    fun rightStick(x: Float, y: Float) { link?.rightStick(x, y) }

    /** Texte tapé ici : « \b » efface, « \n » valide. */
    fun type(text: String) { link?.type(text) }

    fun touch(x: Float, y: Float, down: Boolean) { link?.touch(x, y, down) }

    fun openMenu() { link?.openMenu() }

    fun toggleFastForward() { link?.toggleFastForward() }

    /** Wii U : passe de la télé au GamePad, ou l'inverse. */
    fun switchScreen() { link?.switchScreen() }

    private val EmuButton.libretroId: Int
        get() = when (this) {
            EmuButton.B -> 0
            EmuButton.Y -> 1
            EmuButton.SELECT -> 2
            EmuButton.START -> 3
            EmuButton.UP -> 4
            EmuButton.DOWN -> 5
            EmuButton.LEFT -> 6
            EmuButton.RIGHT -> 7
            EmuButton.A -> 8
            EmuButton.X -> 9
            EmuButton.L -> 10
            EmuButton.R -> 11
            EmuButton.ZL -> 12
            EmuButton.ZR -> 13
            EmuButton.L3 -> 14
            EmuButton.R3 -> 15
            // La N64 n'a pas les boutons X, Y, ZR ni R3 : le PC y lit les boutons C (N64_PHONE dans input.rs)
            EmuButton.C_UP -> 9
            EmuButton.C_LEFT -> 1
            EmuButton.C_DOWN -> 13
            EmuButton.C_RIGHT -> 15
        }

    private companion object {
        const val TAG = "ReBoyManette"
    }
}
