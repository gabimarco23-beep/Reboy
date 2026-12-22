package com.reboy.sync

import org.json.JSONObject
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Le PC a répondu non : [status] vaut une des constantes de [SyncProtocol]. */
class SyncRefused(val status: Int) : IOException("refus $status")

/** PC trouvé sur le réseau. */
data class FoundPc(val id: String, val name: String, val host: String, val port: Int)

/** PC associé : [key] est le secret partagé, créé pendant l'association. */
data class PairedPc(val id: String, val name: String, val key: String, val host: String, val port: Int)

/**
 * Langage commun avec ReBoy PC (reboy-pc/src/sync.rs), décrit dans docs/sync-protocol.md.
 * Sans rien d'Android, pour être testé contre le vrai programme du PC.
 */
object SyncProtocol {
    const val PORT = 47702
    const val NOT_PAIRING = 1
    const val WRONG_CODE = 2
    const val UNKNOWN_DEVICE = 3

    private val MAGIC = "RBS1".toByteArray()
    private val ASK = "RBSY?".toByteArray()
    private val ANSWER = "RBSY!".toByteArray()
    private val random = SecureRandom()

    fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)

    // ---------- Recherche ----------

    /** Cherche les PC où ReBoy est ouvert. S'arrête dès que [wanted] répond. Bloquant. */
    fun discover(timeoutMs: Int = 1200, wanted: String? = null): List<FoundPc> {
        val found = linkedMapOf<String, FoundPc>()
        val networks = runCatching { NetworkInterface.getNetworkInterfaces().toList() }.getOrDefault(emptyList())
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
            .flatMap { it.interfaceAddresses }
            .filter { it.address is Inet4Address }
            .mapNotNull { it.broadcast }
        val targets = (networks + InetAddress.getByName("255.255.255.255")).distinct()
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 150
            val buf = ByteArray(300)
            repeat(2) {
                for (t in targets) runCatching { socket.send(DatagramPacket(ASK, ASK.size, t, PORT)) }
                val until = System.nanoTime() + timeoutMs / 2 * 1_000_000L
                while (System.nanoTime() < until) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: IOException) {
                        break
                    }
                    val d = packet.data.copyOf(packet.length)
                    val at = ANSWER.size
                    if (d.size < at + 18 || !d.copyOf(at).contentEquals(ANSWER)) continue
                    val port = (d[at].toInt() and 0xff) or ((d[at + 1].toInt() and 0xff) shl 8)
                    val id = d.copyOfRange(at + 2, at + 18).hex()
                    val host = packet.address.hostAddress ?: continue
                    found[id] = FoundPc(id, String(d, at + 18, d.size - at - 18, Charsets.UTF_8).ifBlank { "PC" }, host, port)
                    if (id == wanted) return found.values.toList()
                }
            }
        }
        return found.values.toList()
    }

    // ---------- Association ----------

    /** Associe ce téléphone avec le code affiché par le PC. Bloquant. */
    fun pair(host: String, port: Int, phoneId: String, phoneName: String, code: String): PairedPc =
        open(host, port, 4000).use { s ->
            val input = DataInputStream(s.getInputStream())
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            val name = cutUtf8(phoneName, 60)
            val hello = (pair.public as ECPublicKey).encode() + phoneId.unhex() + byteArrayOf(name.size.toByte()) + name
            s.getOutputStream().write(MAGIC + byteArrayOf(1) + hello)

            input.readStatus()
            val theirPublic = input.bytes(65)
            val pcId = input.bytes(16)
            val nameSize = input.readUnsignedByte()
            val pcName = input.bytes(nameSize)

            val transcript = sha256(hello + theirPublic + pcId + byteArrayOf(nameSize.toByte()) + pcName)
            val shared = KeyAgreement.getInstance("ECDH").run {
                init(pair.private)
                doPhase(decodePublic(theirPublic, pair.public as ECPublicKey), true)
                generateSecret()
            }
            val secret = mac(shared, "reboy-pair".toByteArray(), transcript)
            s.getOutputStream().write(mac(secret, "phone".toByteArray(), code.toByteArray()))
            input.readStatus()
            // Le PC prouve à son tour qu'il connaît le code
            if (!MessageDigest.isEqual(input.bytes(32), mac(secret, "pc".toByteArray(), code.toByteArray()))) throw SyncRefused(WRONG_CODE)
            PairedPc(pcId.hex(), String(pcName, Charsets.UTF_8), mac(secret, "key".toByteArray()).hex(), host, port)
        }

    // ---------- Échange ----------

    /** Échange de sauvegardes. */
    fun connect(pc: PairedPc, phoneId: String, timeoutMs: Int = 800) = SyncChannel(open(pc, phoneId, 2, timeoutMs))

    /** Mode ReboyRemote : le téléphone devient la manette du PC. */
    fun connectPad(pc: PairedPc, phoneId: String, timeoutMs: Int = 800): SecureLink = open(pc, phoneId, 3, timeoutMs)

    /** Ouvre une liaison chiffrée avec le PC associé. Bloquant. */
    private fun open(pc: PairedPc, phoneId: String, type: Byte, timeoutMs: Int): SecureLink {
        val s = open(pc.host, pc.port, timeoutMs)
        try {
            val mine = randomBytes(16)
            s.getOutputStream().write(MAGIC + byteArrayOf(type) + phoneId.unhex() + mine)
            val input = DataInputStream(s.getInputStream())
            input.readStatus()
            val theirs = input.bytes(16)
            val key = pc.key.unhex()
            return SecureLink(s, input, send = mac(key, "c2s".toByteArray(), mine, theirs), receive = mac(key, "s2c".toByteArray(), mine, theirs))
        } catch (e: Throwable) {
            s.close()
            throw e
        }
    }

    private fun open(host: String, port: Int, timeoutMs: Int) = Socket().apply {
        try {
            tcpNoDelay = true
            connect(InetSocketAddress(host, port), timeoutMs)
            soTimeout = 10_000
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    private fun DataInputStream.readStatus() {
        val status = readUnsignedByte()
        if (status != 0) throw SyncRefused(status)
    }

    private fun ECPublicKey.encode(): ByteArray = byteArrayOf(4) + w.affineX.fixed32() + w.affineY.fixed32()

    private fun BigInteger.fixed32(): ByteArray {
        val b = toByteArray()
        return ByteArray(32).also { out -> for (i in 0 until minOf(32, b.size)) out[31 - i] = b[b.size - 1 - i] }
    }

    private fun decodePublic(b: ByteArray, like: ECPublicKey): ECPublicKey {
        if (b[0].toInt() != 4) throw IOException("clé")
        val point = ECPoint(BigInteger(1, b.copyOfRange(1, 33)), BigInteger(1, b.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(point, like.params)) as ECPublicKey
    }

    /** Coupe sans casser un caractère. */
    private fun cutUtf8(s: String, max: Int): ByteArray {
        var t = s
        while (t.toByteArray().size > max) t = t.dropLast(if (t.last().isLowSurrogate()) 2 else 1)
        return t.toByteArray()
    }
}

/**
 * Liaison chiffrée (AES-256-GCM) : chaque message est numéroté, donc ni modifiable ni rejouable.
 * Un fil peut envoyer pendant qu'un autre reçoit.
 */
class SecureLink(private val socket: Socket, private val input: DataInputStream, send: ByteArray, receive: ByteArray) : Closeable {
    private val sendKey = SecretKeySpec(send, "AES")
    private val receiveKey = SecretKeySpec(receive, "AES")
    private var sent = 0L
    private var received = 0L

    @Synchronized
    fun send(message: ByteArray) {
        val data = cipher(Cipher.ENCRYPT_MODE, sendKey, sent++).doFinal(message)
        socket.getOutputStream().write(le32(data.size) + data)
    }

    fun receive(): ByteArray {
        val size = input.bytes(4).le32()
        if (size !in 16..MAX_FRAME) throw IOException("taille")
        return try {
            cipher(Cipher.DECRYPT_MODE, receiveKey, received++).doFinal(input.bytes(size))
        } catch (e: java.security.GeneralSecurityException) {
            throw IOException("message altéré", e)
        }
    }

    fun setTimeout(ms: Int) { socket.soTimeout = ms }

    private fun cipher(mode: Int, key: SecretKeySpec, count: Long): Cipher {
        val nonce = ByteArray(12)
        for (i in 0 until 8) nonce[i] = (count ushr (8 * i)).toByte()
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(128, nonce)) }
    }

    override fun close() = socket.close()

    private companion object {
        const val MAX_FRAME = 16 * 1024 * 1024 + 64 * 1024
    }
}

/** Demandes de synchronisation : un en-tête JSON et, si besoin, le contenu d'une sauvegarde. */
class SyncChannel(private val link: SecureLink) : Closeable by link {
    /** Réponse du PC : l'en-tête et, pour « get », le contenu de la sauvegarde. */
    class Answer(val head: JSONObject, val body: ByteArray) {
        val error: String? get() = head.optString("error").ifEmpty { null }
    }

    fun ask(head: JSONObject, body: ByteArray = ByteArray(0)): Answer {
        val h = head.toString().toByteArray()
        link.send(le32(h.size) + h + body)
        val plain = link.receive()
        if (plain.size < 4) throw IOException("message")
        val n = plain.le32()
        if (n < 0 || n > plain.size - 4) throw IOException("message")
        return Answer(JSONObject(String(plain, 4, n, Charsets.UTF_8)), plain.copyOfRange(4 + n, plain.size))
    }
}

internal fun DataInputStream.bytes(n: Int) = ByteArray(n).also(::readFully)
internal fun le32(n: Int) = ByteArray(4) { (n ushr (8 * it)).toByte() }
internal fun ByteArray.le32() = (0 until 4).fold(0) { acc, i -> acc or ((this[i].toInt() and 0xff) shl (8 * i)) }
internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun String.unhex() = ByteArray(length / 2) { substring(it * 2, it * 2 + 2).toInt(16).toByte() }
internal fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)
internal fun mac(key: ByteArray, vararg parts: ByteArray): ByteArray =
    Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); parts.forEach(::update); doFinal() }
