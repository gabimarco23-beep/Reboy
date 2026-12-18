package com.reboy.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/**
 * Lit le Title ID 3DS (8 chiffres hexa en minuscules, ex. `00164800` pour Pokémon Sun)
 * directement dans l'en-tête d'un fichier `.3ds` / `.cci` / `.cxi` / `.cia`.
 *
 * Azahar stocke la sauvegarde de chaque jeu dans :
 * `sdmc/Nintendo 3DS/0000...0000/0000...0000/title/00040000/<titleId>/data/00000001/main`
 */
object N3dsTitleId {
    private val cache = ConcurrentHashMap<String, String>()

    fun read(context: Context, uri: Uri): String? {
        val key = uri.toString()
        cache[key]?.let { return it }
        val file = if (uri.scheme == "file") uri.path?.let(::File)?.takeIf { it.isFile } else null
        val id = if (file != null) {
            runCatching { readFromFile(file) }.getOrNull()
        } else {
            runCatching { readFromStream(context, uri) }.getOrNull()
        }
        if (id != null) cache[key] = id
        return id
    }

    private fun readFromFile(file: File): String? = RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < 0x120) return null
        val buf = ByteArray(0x200)
        raf.seek(0)
        val n = raf.read(buf)
        if (n < 0x120) return null
        parseHeader(buf, n)?.let { return it }

        // Fichier .cia : l'en-tête TMD contient le Title ID en big-endian
        val ext = file.extension.lowercase()
        if (ext == "cia" && n >= 0x20) {
            val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            val headerSize = bb.getInt(0x00).toLong() and 0xFFFFFFFFL
            val certSize = bb.getInt(0x08).toLong() and 0xFFFFFFFFL
            val ticketSize = bb.getInt(0x0C).toLong() and 0xFFFFFFFFL
            val tmdSize = bb.getInt(0x10).toLong() and 0xFFFFFFFFL
            fun align64(v: Long) = (v + 63L) and 63L.inv()
            val tmdOffset = align64(headerSize) + align64(certSize) + align64(ticketSize)
            if (tmdSize >= 0x194 && tmdOffset + 0x194 <= raf.length()) {
                val tidBytes = ByteArray(8)
                raf.seek(tmdOffset + 0x18C)
                raf.readFully(tidBytes)
                val fullId = ByteBuffer.wrap(tidBytes).order(ByteOrder.BIG_ENDIAN).long
                return formatLowId(fullId)
            }
        }
        null
    }

    private fun readFromStream(context: Context, uri: Uri): String? =
        context.contentResolver.openInputStream(uri)?.use { input ->
            val buf = ByteArray(0x200)
            var total = 0
            while (total < buf.size) {
                val r = input.read(buf, total, buf.size - total)
                if (r <= 0) break
                total += r
            }
            if (total < 0x120) null else parseHeader(buf, total)
        }

    private fun parseHeader(buf: ByteArray, len: Int): String? {
        if (len < 0x120) return null
        val magic = String(buf, 0x100, 4, Charsets.US_ASCII)
        val bb = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
        return when (magic) {
            // .3ds / .cci : Media ID à 0x108 (uint64 little-endian)
            "NCSD" -> formatLowId(bb.getLong(0x108))
            // .cxi : Program ID à 0x118 (uint64 little-endian)
            "NCCH" -> formatLowId(bb.getLong(0x118))
            else -> null
        }
    }

    private fun formatLowId(fullTitleId: Long): String? {
        val low = (fullTitleId and 0xFFFFFFFFL).toInt()
        if (low == 0) return null
        return "%08x".format(low)
    }

    /** En-tête minimal `00000001.metadata` (16 octets) attendu par Azahar pour reconnaître une archive de sauvegarde. */
    fun ensureMetadata(titleDir: File) {
        val meta = File(titleDir.parentFile, "00000001.metadata")
        if (!meta.exists()) {
            runCatching {
                meta.parentFile?.mkdirs()
                meta.writeBytes(
                    byteArrayOf(
                        0x00, 0x00, 0x04, 0x00,
                        0x01, 0x00, 0x00, 0x00,
                        0x01, 0x00, 0x00, 0x00,
                        0x01, 0x00, 0x00, 0x00,
                    ),
                )
            }
        }
    }
}
