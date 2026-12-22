package com.reboy.pad

import android.app.Application
import android.net.wifi.WifiManager
import android.util.Log
import com.reboy.core.EmuButton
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
import java.util.concurrent.atomic.AtomicLong

/** Où en est la liaison avec le PC. */
data class PadState(
    val phase: Phase = Phase.SEARCHING,
    val status: PadStatus = PadStatus(),
    /** Aller-retour en millisecondes ; -1 = pas encore mesuré. */
    val delayMs: Int = -1,
) {
    enum class Phase { SEARCHING, CONNECTED, NOT_FOUND, FORGOTTEN }
}

/**
 * Mode ReboyRemote : ReBoy PC fait tourner les jeux, le téléphone est la manette et, pour la NDS,
 * l'écran tactile du bas. Utilise le PC associé dans Paramètres > Sauvegardes (voir [SyncManager]).
 */
class PadMode(private val app: Application, private val sync: SyncManager) {
    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _state = MutableStateFlow(PadState())
    val state: StateFlow<PadState> = _state.asStateFlow()

    @Volatile private var link: PadLink? = null

    /** Dernière image de l'écran du bas : à lire dans [withScreen]. */
    private var screen: PadScreen? = null
    private val screenLock = Any()
    val screenVersion = AtomicLong()

    fun start() {
        ReBoyCast.stop()
        _state.value = PadState()
        _active.value = true
    }

    fun stop() { _active.value = false }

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

    private suspend fun playOnce() = coroutineScope {
        val pad = withContext(Dispatchers.IO) {
            PadLink(
                sync.connectPad(),
                onStatus = { s -> _state.update { it.copy(phase = PadState.Phase.CONNECTED, status = s) } },
                onScreen = { s ->
                    synchronized(screenLock) {
                        val copy = screen?.takeIf { it.width == s.width && it.height == s.height }
                            ?: PadScreen(s.width, s.height, IntArray(s.pixels.size)).also { screen = it }
                        s.pixels.copyInto(copy.pixels)
                    }
                    screenVersion.incrementAndGet()
                },
                onDelay = { ms -> _state.update { it.copy(delayMs = if (it.delayMs < 0) ms else (it.delayMs * 3 + ms) / 4) } },
            )
        }
        link = pad
        try {
            async(Dispatchers.IO) { pad.run() }.await()
        } finally {
            link = null
            pad.close()
        }
    }

    fun <T> withScreen(block: (PadScreen?) -> T): T = synchronized(screenLock) { block(screen) }

    fun button(b: EmuButton, pressed: Boolean) { link?.button(b.libretroId, pressed) }

    fun touch(x: Float, y: Float, down: Boolean) { link?.touch(x, y, down) }

    fun openMenu() { link?.openMenu() }

    fun toggleFastForward() { link?.toggleFastForward() }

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
        }

    private companion object {
        const val TAG = "ReBoyManette"
    }
}
