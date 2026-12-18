package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.reboy.core.Platform
import com.reboy.util.shortHash
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Fan games RPG Maker (Pokémon Essentials…) : un jeu contient souvent plus de 20 000 petits fichiers.
 * Sur Android, l'analyse dossier par dossier de PhysFS (« Loading path cache... ») peut prendre
 * 3 à 4 minutes à chaque lancement.
 *
 * On emballe donc le jeu UNE SEULE FOIS dans une archive .mkxpz non compressée (mode STORE, sans
 * perte de vitesse CPU) rangée dans le stockage interne rapide de l'appli (files/rpgmaker/).
 * mkxp-z lit alors l'index du ZIP directement en mémoire : le démarrage passe de ~3 min 30 à ~15 s,
 * tout en gardant la compatibilité majuscules/minuscules et sans toucher aux fichiers d'origine.
 */
internal object RpgMakerFiles {
    private const val TAG = "ReBoyRpgm"
    private const val LARGE_FILE_BYTES = 8L * 1024L * 1024L
    private const val CHUNK_SIZE = 64
    private const val IO_THREADS = 8

    /** Avancement de la préparation en cours (octets traités, octets au total), ou null si inactive. */
    val progress = MutableStateFlow<Pair<Long, Long>?>(null)

    private class SourceEntry(
        val relPath: String,
        val size: Long,
        val open: () -> InputStream?,
    )

    private class PreparedEntry(
        val source: SourceEntry,
        val bytes: ByteArray?,
        val crc: Long,
        val size: Long,
    )

    /** Prépare (une seule fois) l'archive .mkxpz de [folder] et renvoie son chemin à donner à mkxp-z. */
    fun prepare(context: Context, folder: Uri): File = synchronized(this) {
        prepareLocked(context, folder)
    }

    private fun shouldSkip(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".exe") ||
            lower.endsWith(".dll") ||
            lower.endsWith(".lnk") ||
            lower.endsWith(".part") ||
            lower == "desktop.ini"
    }

    private fun prepareLocked(context: Context, folder: Uri): File {
        val hash = folder.toString().shortHash()
        // Nettoyage d'une éventuelle ancienne copie décompressée (avant passage en .mkxpz)
        context.getExternalFilesDir("rpgmaker")?.let { oldBase ->
            val oldDir = File(oldBase, hash)
            if (oldDir.isDirectory) runCatching { oldDir.deleteRecursively() }
        }

        val base = File(context.filesDir, "rpgmaker").apply { mkdirs() }
        val pack = File(base, "$hash.mkxpz")
        val marker = File(base, "$hash.mkxpz.ok")
        val tmp = File(base, "$hash.mkxpz.part")

        if (marker.isFile && pack.isFile && pack.length() > 0L) {
            return pack
        }

        val start = System.currentTimeMillis()
        try {
            val entries = mutableListOf<SourceEntry>()
            if (folder.scheme == "file") {
                val root = folder.path?.let(::File)?.takeIf { it.isDirectory }
                    ?: error("dossier du jeu illisible")
                collectFiles(root, "", entries)
            } else {
                collectTree(context, folder, DocumentsContract.getDocumentId(folder), "", entries)
            }

            if (entries.none { it.relPath.equals(Platform.RPGM_MARKER, ignoreCase = true) }) {
                error("Game.ini introuvable dans ce dossier")
            }

            packStoredArchive(entries, tmp)
            if (!tmp.renameTo(pack)) {
                pack.delete()
                check(tmp.renameTo(pack)) { "création de l'archive impossible" }
            }
            marker.writeText(folder.toString())
            Log.i(TAG, "Archive .mkxpz prête : ${entries.size} fichiers (${pack.length() / (1024 * 1024)} Mo) en ${(System.currentTimeMillis() - start) / 1000} s")
            return pack
        } catch (t: Throwable) {
            tmp.delete()
            marker.delete()
            throw t
        } finally {
            progress.value = null
        }
    }

    private fun collectFiles(dir: File, prefix: String, out: MutableList<SourceEntry>) {
        val children = dir.listFiles() ?: return
        children.sortBy { it.name }
        for (child in children) {
            val name = child.name
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                collectFiles(child, rel, out)
            } else if (child.isFile && !shouldSkip(name)) {
                out += SourceEntry(rel, child.length()) { child.inputStream() }
            }
        }
    }

    private fun collectTree(
        context: Context,
        treeUri: Uri,
        docId: String,
        prefix: String,
        out: MutableList<SourceEntry>,
    ) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val dirs = mutableListOf<Pair<String, String>>()
        val cursor = context.contentResolver.query(children, columns, null, null, null)
            ?: error("dossier du jeu illisible")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1)?.replace('/', '_') ?: continue
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    dirs += id to rel
                } else if (!shouldSkip(name)) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    val size = if (c.isNull(3)) -1L else c.getLong(3)
                    out += SourceEntry(rel, size) { context.contentResolver.openInputStream(uri) }
                }
            }
        }
        dirs.forEach { (id, rel) -> collectTree(context, treeUri, id, rel, out) }
    }

    /**
     * Emballe tous les fichiers en mode STORED (zéro compression, zéro coût CPU à la lecture).
     * Les lectures et calculs CRC32 tournent en parallèle par lots bornés pour garder la RAM basse,
     * puis le fil principal écrit séquentiellement l'unique fichier .mkxpz.
     */
    private fun packStoredArchive(entries: List<SourceEntry>, outFile: File) {
        val total = entries.sumOf { it.size.coerceAtLeast(0L) }
        val done = AtomicLong(0L)
        progress.value = 0L to total

        val pool = Executors.newFixedThreadPool(IO_THREADS)
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 1 shl 20)).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                val streamBuf = ByteArray(1 shl 17)
                for (chunk in entries.chunked(CHUNK_SIZE)) {
                    val prepared = pool.invokeAll(
                        chunk.map { entry ->
                            Callable { readAndChecksum(entry) }
                        },
                    ).map { it.get() }

                    for (item in prepared) {
                        val ze = ZipEntry(item.source.relPath).apply {
                            method = ZipEntry.STORED
                            size = item.size
                            compressedSize = item.size
                            crc = item.crc
                        }
                        zip.putNextEntry(ze)
                        if (item.bytes != null) {
                            zip.write(item.bytes)
                        } else {
                            item.source.open()?.use { input ->
                                while (true) {
                                    val n = input.read(streamBuf)
                                    if (n <= 0) break
                                    zip.write(streamBuf, 0, n)
                                }
                            } ?: error("fichier illisible : ${item.source.relPath}")
                        }
                        zip.closeEntry()
                        progress.value = done.addAndGet(item.size) to total
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun readAndChecksum(entry: SourceEntry): PreparedEntry {
        val crc = CRC32()
        if (entry.size in 0L..LARGE_FILE_BYTES) {
            val bytes = entry.open()?.use { it.readBytes() }
                ?: error("fichier illisible : ${entry.relPath}")
            crc.update(bytes)
            return PreparedEntry(entry, bytes, crc.value, bytes.size.toLong())
        }
        val buf = ByteArray(1 shl 17)
        var size = 0L
        entry.open()?.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
                size += n
            }
        } ?: error("fichier illisible : ${entry.relPath}")
        return PreparedEntry(entry, null, crc.value, size)
    }
}
