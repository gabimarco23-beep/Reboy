package com.reboy.remote

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ArrayBlockingQueue
import java.util.zip.Deflater

/**
 * Mode ReBoy Remote : le jeu continue de tourner sur le téléphone, mais son image et son son partent
 * vers le logiciel ReBoy Remote du PC. Pour la NDS, seul l'écran du haut part : l'écran tactile
 * reste sur le téléphone.
 *
 * Deux fils par connexion : l'envoi (image, son, ping) et la réception (pong, touches du clavier du PC).
 * L'envoi garde toujours la dernière image seulement : si la liaison est lente (Bluetooth), on saute
 * des images au lieu de prendre du retard.
 *
 * Un jeu en haute définition, ou n'importe quelle image en Bluetooth, part en vidéo H.264 ([VideoEncoder]) ;
 * le reste part en pixels exacts.
 */
class RemoteSession(
    /** Contenu annoncé au PC : 0 GBA, 1 GBC, 2 NDS, 3 interface de ReBoy (diffusion complète)… Voir remoteKind. */
    private val kind: Int,
    /** Taille de l'image envoyée. */
    val width: Int,
    val height: Int,
    private val gameTitle: String,
    /** Touches que le clavier du PC peut actionner. */
    private val buttons: List<EmuButton>,
    /** Touche du clavier du PC appuyée / relâchée (appelé sur le fil de réception). */
    private val onPcButton: (EmuButton, Boolean) -> Unit,
    /** Stick poussé avec le clavier du PC (N64), de -1 à 1. */
    private val onPcStick: (Float, Float) -> Unit = { _, _ -> },
) {
    /** En jeu : tout l'écran (GBA, GBC) ou l'écran du haut (NDS, l'écran tactile reste sur le téléphone). */
    constructor(platform: Platform, gameTitle: String, onPcStick: (Float, Float) -> Unit, onPcButton: (EmuButton, Boolean) -> Unit) : this(
        kind = platform.remoteKind,
        width = platform.frameWidth,
        height = if (platform.isDualScreen) platform.frameHeight / 2 else platform.frameHeight,
        gameTitle = gameTitle,
        buttons = platform.buttons,
        onPcButton = onPcButton,
        onPcStick = onPcStick,
    )

    sealed interface State {
        data object Off : State
        data class Connecting(val target: RemoteTarget) : State
        data class Connected(val target: RemoteTarget, val pcName: String, val rttMs: Int = -1, val fps: Int = 0) : State
        data class Failed(val target: RemoteTarget, val message: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    val isConnected get() = _state.value is State.Connected

    /** Ce que contient [pending], annoncé au PC par un message SESSION à chaque changement. */
    private data class Format(val kind: Int, val width: Int, val height: Int, val title: String, val video: Boolean = false)

    /** Le PC est ReBoy PC : couleurs complètes, et image du jeu seule pendant la diffusion. */
    @Volatile var fullColor = false
        private set

    @Volatile private var playsVideo = false
    @Volatile private var encoderFailed = false

    /** Un jeu peut partir dans la définition du téléphone, avec [submitGame]. Sinon, à celle de la console. */
    val highDefinition get() = playsVideo && !encoderFailed

    private val lock = Object()
    private var pending = IntArray(width * height)
    private var format = Format(kind, width, height, gameTitle)
    private var hasFrame = false
    private val audioQueue = ArrayBlockingQueue<ShortArray>(48)
    @Volatile private var needKeyframe = true
    @Volatile private var connection: Connection? = null
    @Volatile private var generation = 0

    private class Connection(val socket: Closeable, val input: InputStream, val output: OutputStream, val lowBandwidth: Boolean)

    /** Se connecte au PC (bloquant : à appeler hors du fil de l'interface). Remplace la connexion en cours. */
    @SuppressLint("MissingPermission") // BLUETOOTH_CONNECT est demandée par l'écran avant d'arriver ici
    fun connect(context: Context, target: RemoteTarget) {
        disconnect(sendEnd = true)
        val gen = ++generation
        _state.value = State.Connecting(target)
        val conn = runCatching {
            when (target) {
                is RemoteTarget.Network -> tcp(target.host, target.port, lowBandwidth = false)
                RemoteTarget.UsbAdb -> tcp("127.0.0.1", RemoteProtocol.TCP_PORT, lowBandwidth = false)
                is RemoteTarget.Bluetooth -> {
                    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
                        ?: error("pas de Bluetooth sur ce téléphone")
                    check(adapter.isEnabled) { context.getString(R.string.remote_bt_off) }
                    val device = adapter.getRemoteDevice(target.address)
                    fun open(): BluetoothSocket {
                        val socket = device.createRfcommSocketToServiceRecord(RemoteProtocol.BT_SERVICE_UUID)
                        try {
                            socket.connect()
                        } catch (e: IOException) {
                            runCatching { socket.close() }
                            throw e
                        }
                        return socket
                    }
                    // La première tentative réveille souvent le PC sans aboutir. Le message d'Android
                    // (« read failed, socket might closed ») ne dit pas quoi faire : le nôtre, si.
                    val socket = runCatching { open() }.recoverCatching { Thread.sleep(500); open() }.getOrElse {
                        Log.i(TAG, "Bluetooth : ${it.message}")
                        error(context.getString(R.string.remote_bt_unreachable))
                    }
                    Connection(socket, socket.inputStream, BufferedOutputStream(socket.outputStream, 1 shl 15), lowBandwidth = true)
                }
            }
        }.getOrElse {
            if (gen == generation) _state.value = State.Failed(target, it.message ?: it.javaClass.simpleName)
            return
        }
        val pcName = runCatching { handshake(conn) }.getOrElse {
            runCatching { conn.socket.close() }
            if (gen == generation) _state.value = State.Failed(target, it.message ?: "le PC ne répond pas")
            return
        }
        if (gen != generation) { runCatching { conn.socket.close() }; return }
        connection = conn
        needKeyframe = true
        fullColor = false
        playsVideo = false
        encoderFailed = false
        audioQueue.clear()
        synchronized(lock) { hasFrame = false }
        _state.value = State.Connected(target, pcName)
        Thread({ sendLoop(conn, gen) }, "ReBoy-remote-send").apply { priority = Thread.MAX_PRIORITY - 1 }.start()
        Thread({ receiveLoop(conn, gen) }, "ReBoy-remote-recv").start()
    }

    private fun tcp(host: String, port: Int, lowBandwidth: Boolean): Connection {
        val socket = Socket()
        socket.tcpNoDelay = true
        // Peu d'attente possible entre le téléphone et le PC : une liaison lente saute des images, sans retard
        socket.sendBufferSize = 256 * 1024
        socket.connect(InetSocketAddress(host, port), 3000)
        socket.soTimeout = 0
        return Connection(socket, socket.getInputStream(), BufferedOutputStream(socket.getOutputStream(), 1 shl 16), lowBandwidth)
    }

    private fun handshake(conn: Connection): String {
        conn.output.write(RemoteProtocol.MAGIC)
        conn.output.write(RemoteProtocol.VERSION)
        conn.output.flush()
        val input = DataInputStream(conn.input)
        val head = ByteArray(6)
        input.readFully(head)
        check(head.copyOf(4).contentEquals(RemoteProtocol.MAGIC)) { "ce n'est pas ReBoy Remote" }
        check(head[4].toInt() == RemoteProtocol.VERSION) { "version différente : mets ReBoy Remote à jour sur le PC" }
        val name = ByteArray(head[5].toInt() and 0xff)
        input.readFully(name)
        return String(name, Charsets.UTF_8).ifBlank { "PC" }
    }

    /**
     * Arrête le mode Remote (l'image revient sur le téléphone). Ne bloque pas : le message de fin
     * et la fermeture se font sur un autre fil (Android interdit le réseau sur le fil de l'interface).
     */
    fun disconnect(sendEnd: Boolean = true) {
        generation++
        val conn = connection
        connection = null
        synchronized(lock) { lock.notifyAll() }
        if (_state.value !is State.Off) _state.value = State.Off
        if (conn == null) return
        releasePcButtons()
        Thread({
            if (sendEnd) runCatching {
                synchronized(conn.output) {
                    writeMessage(conn.output, RemoteProtocol.MSG_END, ByteArray(0))
                    conn.output.flush()
                }
            }
            runCatching { conn.socket.close() }
        }, "ReBoy-remote-close").start()
    }

    // ---- Appelé par la boucle d'émulation ----

    /** Un PC est connecté : sinon, inutile de préparer des images pour lui. */
    val connected get() = connection != null

    /** Nouvelle image complète de la console (ARGB). On ne garde que la dernière. */
    fun submitFrame(argb: IntArray) = submit(Format(kind, width, height, gameTitle)) {
        System.arraycopy(argb, 0, it, 0, width * height) // NDS : l'écran du haut = première moitié
    }

    /**
     * Image d'un jeu, à la place de l'interface pendant la diffusion. À la définition d'origine de la console, le PC
     * l'agrandit avec ses filtres ; plus grande ([video], si [highDefinition]), elle garde le rendu du téléphone.
     */
    fun submitGame(platform: Platform, title: String, argb: IntArray, w: Int, h: Int, video: Boolean = false) =
        submit(Format(platform.remoteKind, w, h, title, video)) { System.arraycopy(argb, 0, it, 0, w * h) }

    /** Variante sans copie intermédiaire : [fill] écrit l'image (ARGB, width × height) directement. */
    fun submitFrame(fill: (IntArray) -> Unit) = submit(Format(kind, width, height, gameTitle), fill)

    private fun submit(f: Format, fill: (IntArray) -> Unit) {
        if (connection == null) return
        synchronized(lock) {
            if (pending.size != f.width * f.height) pending = IntArray(f.width * f.height)
            format = f
            fill(pending)
            hasFrame = true
            lock.notify()
        }
    }

    fun submitAudio(samples: ShortArray) {
        if (connection == null) return
        if (!audioQueue.offer(samples)) {
            audioQueue.poll()
            audioQueue.offer(samples)
        }
        synchronized(lock) { lock.notify() }
    }

    // ---- Envoi ----

    private fun sendLoop(conn: Connection, gen: Int) {
        val deflater = Deflater(1)
        var shown = Format(kind, width, height, gameTitle)
        var rgb24 = false
        var work = IntArray(0)
        var cur = ByteArray(0)
        var prev = ByteArray(0)
        var delta = ByteArray(0)
        var packed = ByteArray(64 * 1024)
        var encoder: VideoEncoder? = null
        var bitrate: VideoBitrate? = null
        val startedAt = System.nanoTime()
        var videoAt = 0L
        var completeAt = 0L
        var seq = 0
        var lastPing = 0L
        val videos = ArrayList<Pair<ByteArray, Boolean>>()
        var frames = 0
        var second = System.nanoTime()
        try {
            writeMessage(conn.output, RemoteProtocol.MSG_SESSION, sessionPayload(shown, conn.lowBandwidth))
            conn.output.flush()
            while (gen == generation) {
                var frameReady: Boolean
                var next = shown
                synchronized(lock) {
                    // En Bluetooth, 30 images par seconde suffisent à remplir la liaison ; et une première image en
                    // pixels la bloquerait des secondes : on laisse au PC le temps de dire qu'il lit la vidéo
                    val t = System.nanoTime()
                    val early = conn.lowBandwidth && (if (playsVideo) t - videoAt < 30_000_000L else t - startedAt < 700_000_000L)
                    val coming = (encoder?.pending ?: 0) > 0
                    if ((!hasFrame || early) && audioQueue.isEmpty()) lock.wait(if (coming || early) 4 else 100)
                    frameReady = hasFrame && !early
                    if (frameReady) {
                        next = format
                        if (work.size != pending.size) work = IntArray(pending.size)
                        System.arraycopy(pending, 0, work, 0, work.size)
                        hasFrame = false
                    }
                }
                if (gen != generation) break
                synchronized(conn.output) {
                    // Le son d'abord : un trou dans le son s'entend plus qu'une image en retard
                    while (true) {
                        val chunk = audioQueue.poll() ?: break
                        writeMessage(conn.output, RemoteProtocol.MSG_AUDIO, audioBytes(chunk, conn.lowBandwidth))
                    }
                    val now = System.nanoTime()
                    if (now - lastPing > 500_000_000L) {
                        lastPing = now
                        val st = _state.value as? State.Connected
                        val rttUs = if (st != null && st.rttMs >= 0) st.rttMs * 1000 else 0
                        val p = ByteArray(12)
                        putLong(p, 0, now)
                        putInt(p, 8, rttUs)
                        writeMessage(conn.output, RemoteProtocol.MSG_PING, p)
                        if (st != null && st.rttMs >= 0 && bitrate?.measured(st.rttMs) == true) encoder?.setBitrate(bitrate!!.value)
                    }
                    if (frameReady && highDefinition && (next.video || conn.lowBandwidth)) {
                        try {
                            var e = encoder?.takeIf { it.sourceWidth == next.width && it.sourceHeight == next.height }
                            if (e == null) {
                                encoder?.release()
                                encoder = null
                                val (w, h) = videoSize(next.width, next.height, conn.lowBandwidth)
                                val b = VideoBitrate(w, h, conn.lowBandwidth)
                                e = VideoEncoder(next.width, next.height, w, h, b.value, if (conn.lowBandwidth) 30 else 60)
                                encoder = e
                                bitrate = b
                            }
                            val wire = next.copy(width = e.width, height = e.height, video = true)
                            if (wire != shown) {
                                writeMessage(conn.output, RemoteProtocol.MSG_SESSION, sessionPayload(wire, conn.lowBandwidth))
                                shown = wire
                                needKeyframe = true
                            }
                            // Pas plus de deux images complètes par seconde : elles pèsent lourd
                            val now2 = System.nanoTime()
                            if (needKeyframe && now2 - completeAt > 500_000_000L) {
                                needKeyframe = false
                                completeAt = now2
                                e.requestComplete()
                            }
                            videoAt = now2
                            e.draw(work)
                        } catch (e: Exception) {
                            // Puce vidéo refusée ou perdue : la diffusion continue en pixels
                            Log.w(TAG, "vidéo impossible", e)
                            encoderFailed = true
                            encoder?.release()
                            encoder = null
                        }
                    } else if (frameReady && !next.video) {
                        encoder?.release()
                        encoder = null
                        // Seuls les jeux ont peu de pixels : l'interface reste en RGB565, comme le Bluetooth
                        val colors = fullColor && next.kind != KIND_INTERFACE && !conn.lowBandwidth
                        if (next != shown || colors != rgb24 || cur.isEmpty()) {
                            if (next != shown) writeMessage(conn.output, RemoteProtocol.MSG_SESSION, sessionPayload(next, conn.lowBandwidth))
                            shown = next
                            rgb24 = colors
                            val size = work.size * if (colors) 3 else 2
                            if (cur.size != size) {
                                cur = ByteArray(size)
                                prev = ByteArray(size)
                                delta = ByteArray(size)
                            }
                            needKeyframe = true
                        }
                        if (colors) {
                            for (i in work.indices) {
                                val c = work[i]
                                cur[3 * i] = (c shr 16).toByte()
                                cur[3 * i + 1] = (c shr 8).toByte()
                                cur[3 * i + 2] = c.toByte()
                            }
                        } else {
                            for (i in work.indices) {
                                val c = work[i]
                                val v = ((c shr 8) and 0xF800) or ((c shr 5) and 0x07E0) or ((c shr 3) and 0x001F)
                                cur[2 * i] = v.toByte()
                                cur[2 * i + 1] = (v shr 8).toByte()
                            }
                        }
                        val key = needKeyframe || seq % 300 == 0
                        val input = if (key) cur else {
                            for (i in cur.indices) delta[i] = (cur[i].toInt() xor prev[i].toInt()).toByte()
                            delta
                        }
                        needKeyframe = false
                        System.arraycopy(cur, 0, prev, 0, cur.size)
                        deflater.reset()
                        deflater.setInput(input)
                        deflater.finish()
                        var n = 5
                        while (!deflater.finished()) {
                            if (n == packed.size) packed = packed.copyOf(packed.size * 2)
                            n += deflater.deflate(packed, n, packed.size - n)
                        }
                        packed[0] = ((if (key) RemoteProtocol.VIDEO_KEYFRAME else 0) or (if (colors) RemoteProtocol.VIDEO_RGB24 else 0)).toByte()
                        putInt(packed, 1, seq++)
                        writeMessage(conn.output, RemoteProtocol.MSG_VIDEO, packed, n)
                        frames++
                    }
                    encoder?.takeIf { it.pending > 0 }?.let { e ->
                        try {
                            e.drain(if (frameReady) 8 else 0) { data, complete -> videos += data to complete }
                        } catch (x: IllegalStateException) {
                            Log.w(TAG, "vidéo interrompue", x)
                            encoderFailed = true
                            e.release()
                            encoder = null
                        }
                        for ((data, complete) in videos) {
                            val head = ByteArray(5)
                            head[0] = (RemoteProtocol.VIDEO_H264 or if (complete) RemoteProtocol.VIDEO_KEYFRAME else 0).toByte()
                            putInt(head, 1, seq++)
                            writeMessage(conn.output, RemoteProtocol.MSG_VIDEO, head + data)
                            frames++
                        }
                        videos.clear()
                    }
                    conn.output.flush()
                }
                val now = System.nanoTime()
                if (now - second >= 1_000_000_000L) {
                    val fps = frames
                    frames = 0
                    second = now
                    _state.compareAndSetConnected(gen) { it.copy(fps = fps) }
                }
            }
        } catch (e: Exception) {
            Log.i(TAG, "envoi arrêté : ${e.message}")
            lost(conn, gen, e)
        } finally {
            deflater.end()
            encoder?.release()
        }
    }

    private fun sessionPayload(f: Format, lowBandwidth: Boolean): ByteArray {
        val title = f.title.toByteArray(Charsets.UTF_8).let { if (it.size > 1000) it.copyOf(1000) else it }
        val p = ByteArray(12 + title.size)
        p[0] = f.kind.toByte()
        putShort(p, 1, f.width)
        putShort(p, 3, f.height)
        putInt(p, 5, if (lowBandwidth) 24_000 else 48_000)
        p[9] = if (lowBandwidth) 1 else 2
        putShort(p, 10, title.size)
        System.arraycopy(title, 0, p, 12, title.size)
        return p
    }

    /** Stéréo 48 kHz ; en Bluetooth, mono 24 kHz (4 fois moins de données). */
    private fun audioBytes(s: ShortArray, lowBandwidth: Boolean): ByteArray {
        if (!lowBandwidth) {
            val out = ByteArray(s.size * 2)
            for (i in s.indices) {
                out[2 * i] = s[i].toInt().toByte()
                out[2 * i + 1] = (s[i].toInt() shr 8).toByte()
            }
            return out
        }
        val frames = s.size / 4
        val out = ByteArray(frames * 2)
        for (i in 0 until frames) {
            val v = (s[4 * i] + s[4 * i + 1] + s[4 * i + 2] + s[4 * i + 3]) / 4
            out[2 * i] = v.toByte()
            out[2 * i + 1] = (v shr 8).toByte()
        }
        return out
    }

    // ---- Réception ----

    private fun receiveLoop(conn: Connection, gen: Int) {
        val input = DataInputStream(conn.input)
        var mask = 0
        try {
            while (gen == generation) {
                val kind = input.readUnsignedByte()
                val len = Integer.reverseBytes(input.readInt())
                if (len < 0 || len > 1 shl 20) error("message invalide")
                val payload = ByteArray(len)
                input.readFully(payload)
                when (kind) {
                    RemoteProtocol.MSG_PONG -> if (len >= 8) {
                        val rttMs = ((System.nanoTime() - getLong(payload, 0)) / 1_000_000L).toInt()
                        _state.compareAndSetConnected(gen) { it.copy(rttMs = rttMs) }
                    }
                    RemoteProtocol.MSG_BUTTONS -> if (len >= 2) {
                        // Deux octets, ou quatre pour la N64
                        val m = payload.take(4).foldIndexed(0) { i, all, b -> all or ((b.toInt() and 0xff) shl (8 * i)) }
                        val changed = m xor mask
                        mask = m
                        if (changed ushr PC_STICK != 0) {
                            fun on(i: Int) = m ushr (PC_STICK + i) and 1
                            val x = (on(3) - on(2)).toFloat()
                            val y = (on(1) - on(0)).toFloat()
                            val k = if (x != 0f && y != 0f) 0.7071f else 1f
                            onPcStick(x * k, y * k)
                        }
                        EmuButton.entries.forEachIndexed { i, b ->
                            if (changed and (1 shl i) != 0 && b in buttons) onPcButton(b, m and (1 shl i) != 0)
                        }
                    }
                    RemoteProtocol.MSG_KEYFRAME -> needKeyframe = true
                    RemoteProtocol.MSG_FULL_COLOR -> fullColor = true
                    RemoteProtocol.MSG_PLAYS_H264 -> playsVideo = true
                }
            }
        } catch (e: Exception) {
            lost(conn, gen, e)
        }
    }

    private fun lost(conn: Connection, gen: Int, e: Exception) {
        if (gen != generation) return
        generation++
        connection = null
        runCatching { conn.socket.close() }
        val target = (_state.value as? State.Connected)?.target
        _state.value = if (target != null) State.Failed(target, "connexion perdue") else State.Off
        Log.i(TAG, "connexion perdue : ${e.message}")
        releasePcButtons()
    }

    private fun releasePcButtons() {
        buttons.forEach { onPcButton(it, false) }
        onPcStick(0f, 0f)
    }

    fun release() = disconnect(sendEnd = true)

    private inline fun MutableStateFlow<State>.compareAndSetConnected(gen: Int, f: (State.Connected) -> State.Connected) {
        while (gen == generation) {
            val cur = value as? State.Connected ?: return
            if (compareAndSet(cur, f(cur))) return
        }
    }

    private companion object {
        const val TAG = "ReBoyRemote"
        const val KIND_INTERFACE = 3

        /** Dans BUTTONS, premier des quatre bits du stick : haut, bas, gauche, droite. */
        const val PC_STICK = 20

        val Platform.remoteKind: Int
            get() = when (this) { Platform.GBA -> 0; Platform.GBC -> 1; Platform.NDS, Platform.N3DS -> 2; Platform.RPGM -> 4; Platform.WIIU -> 6; Platform.N64 -> 7 }

        fun writeMessage(out: OutputStream, kind: Int, payload: ByteArray, length: Int = payload.size) {
            val head = ByteArray(5)
            head[0] = kind.toByte()
            putInt(head, 1, length)
            out.write(head)
            out.write(payload, 0, length)
        }

        fun putShort(b: ByteArray, at: Int, v: Int) {
            b[at] = v.toByte(); b[at + 1] = (v shr 8).toByte()
        }

        fun putInt(b: ByteArray, at: Int, v: Int) {
            for (i in 0 until 4) b[at + i] = (v shr (8 * i)).toByte()
        }

        fun putLong(b: ByteArray, at: Int, v: Long) {
            for (i in 0 until 8) b[at + i] = (v shr (8 * i)).toByte()
        }

        fun getLong(b: ByteArray, at: Int): Long {
            var v = 0L
            for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xff)
            return v
        }
    }
}
