package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.reboy.core.Platform
import com.reboy.util.shortHash
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Fan games RPG Maker (Pokémon Essentials…) : le jeu est un dossier entier (Game.ini, Data/, Graphics/,
 * Audio/, Fonts/…). Le moteur mkxp-z lit de vrais fichiers, alors que la bibliothèque Android ne donne
 * qu'un accès « document » : on recopie donc le dossier une fois dans le stockage de l'appli
 * (Android/data/com.reboy.emulator/files/rpgmaker/). Les parties suivantes démarrent tout de suite.
 */
internal object RpgMakerFiles {
    private const val TAG = "ReBoyRpgm"
    private const val DONE_MARKER = ".reboy-copie-ok"

    /** Avancement de la copie en cours (octets copiés, octets au total), ou null s'il n'y en a pas. */
    val progress = MutableStateFlow<Pair<Long, Long>?>(null)

    private class Entry(val uri: Uri, val out: File, val size: Long)

    /** Copie (ou reprend la copie de) [folder] et renvoie le Game.ini à donner au moteur. */
    fun prepare(context: Context, folder: Uri): File = synchronized(this) {
        // Un seul à la fois : si l'écran de jeu relance le chargement (changement de profil…), la
        // première copie peut encore tourner, et deux copies dans le même dossier s'effacent des fichiers.
        prepareLocked(context, folder)
    }

    private fun findGameIni(dir: File): File? =
        dir.listFiles()?.firstOrNull { it.isFile && it.name.equals(Platform.RPGM_MARKER, ignoreCase = true) }

    private fun prepareLocked(context: Context, folder: Uri): File {
        // Dossier local lu directement (file://) : pas besoin de recopier le jeu
        if (folder.scheme == "file") {
            val dir = folder.path?.let(::File)?.takeIf { it.isDirectory } ?: error("dossier du jeu illisible")
            return findGameIni(dir) ?: error("Game.ini introuvable dans ce dossier")
        }
        val base = context.getExternalFilesDir("rpgmaker") ?: File(context.filesDir, "rpgmaker")
        val target = File(base, folder.toString().shortHash()).apply { mkdirs() }
        val marker = File(target, DONE_MARKER)
        // Le marqueur ne suffit pas : une copie abîmée (sans Game.ini) est reprise
        if (!marker.exists() || findGameIni(target) == null) {
            val start = System.currentTimeMillis()
            try {
                val files = mutableListOf<Entry>()
                listTree(context, folder, DocumentsContract.getDocumentId(folder), target, files)
                copyAll(context, files)
                marker.writeText(folder.toString())
                Log.i(TAG, "Jeu copié : ${files.size} fichiers en ${(System.currentTimeMillis() - start) / 1000} s")
            } finally {
                progress.value = null
            }
        }
        return findGameIni(target) ?: run {
            marker.delete()
            error("Game.ini introuvable dans ce dossier")
        }
    }

    /** Liste tous les fichiers du jeu (une requête par dossier, sans ouvrir les fichiers). */
    private fun listTree(context: Context, treeUri: Uri, docId: String, dest: File, out: MutableList<Entry>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        dest.mkdirs()
        val dirs = mutableListOf<Pair<String, File>>()
        val cursor = context.contentResolver.query(children, columns, null, null, null) ?: error("dossier du jeu illisible")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id: String = c.getString(0) ?: continue
                val name: String = c.getString(1)?.replace('/', '_') ?: continue
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    dirs += id to File(dest, name)
                    continue
                }
                // Inutile sur Android : l'exécutable Windows et ses bibliothèques
                val lower = name.lowercase()
                if (lower.endsWith(".exe") || lower.endsWith(".dll")) continue
                out += Entry(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), File(dest, name), if (c.isNull(3)) -1L else c.getLong(3))
            }
        }
        dirs.forEach { (id, dir) -> listTree(context, treeUri, id, dir, out) }
    }

    /**
     * Copie en parallèle : les jeux RPG Maker contiennent des milliers de petites images et de sons,
     * et l'accès « document » d'Android est lent fichier par fichier. Un fichier déjà présent avec
     * la bonne taille n'est pas recopié (reprise après coupure).
     */
    private fun copyAll(context: Context, files: List<Entry>) {
        val total = files.sumOf { it.size.coerceAtLeast(0) }
        val done = AtomicLong(0)
        progress.value = 0L to total
        val pool = Executors.newFixedThreadPool(8)
        try {
            val tasks = files.map { e ->
                pool.submit(Runnable {
                    if (!(e.out.exists() && e.size >= 0 && e.out.length() == e.size)) {
                        val tmp = File(e.out.parentFile, "${e.out.name}.part")
                        context.contentResolver.openInputStream(e.uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it, 1 shl 17) }
                        } ?: error("fichier illisible : ${e.out.name}")
                        if (!tmp.renameTo(e.out)) {
                            // Sur Android, renameTo n'écrase pas toujours : on remplace l'ancien fichier
                            e.out.delete()
                            check(tmp.renameTo(e.out)) { "copie impossible : ${e.out.name}" }
                        }
                    }
                    progress.value = done.addAndGet(e.size.coerceAtLeast(0)) to total
                })
            }
            tasks.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}
