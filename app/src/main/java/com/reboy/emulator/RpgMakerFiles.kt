package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.reboy.core.Platform
import com.reboy.util.shortHash
import java.io.File

/**
 * Fan games RPG Maker (Pokémon Essentials…) : le jeu est un dossier entier (Game.ini, Data/, Graphics/,
 * Audio/, Fonts/…). Le moteur mkxp-z lit de vrais fichiers, alors que la bibliothèque Android ne donne
 * qu'un accès « document » : on recopie donc le dossier une fois dans le stockage de l'appli
 * (Android/data/com.reboy.emulator/files/rpgmaker/). Les parties suivantes démarrent tout de suite.
 */
internal object RpgMakerFiles {
    private const val TAG = "ReBoyRpgm"
    private const val DONE_MARKER = ".reboy-copie-ok"

    /** Copie (ou reprend la copie de) [folder] et renvoie le Game.ini à donner au moteur. */
    fun prepare(context: Context, folder: Uri): File {
        val base = context.getExternalFilesDir("rpgmaker") ?: File(context.filesDir, "rpgmaker")
        val target = File(base, folder.toString().shortHash()).apply { mkdirs() }
        val marker = File(target, DONE_MARKER)
        if (!marker.exists()) {
            val start = System.currentTimeMillis()
            val rootId = DocumentsContract.getDocumentId(folder)
            val copied = copyTree(context, folder, rootId, target)
            marker.writeText(folder.toString())
            Log.i(TAG, "Jeu copié : $copied fichiers en ${(System.currentTimeMillis() - start) / 1000} s")
        }
        return target.listFiles()?.firstOrNull { it.isFile && it.name.equals(Platform.RPGM_MARKER, ignoreCase = true) }
            ?: error("Game.ini introuvable dans ce dossier")
    }

    /** Copie récursive ; un fichier déjà présent avec la bonne taille n'est pas recopié (reprise après coupure). */
    private fun copyTree(context: Context, treeUri: Uri, docId: String, dest: File): Int {
        val resolver = context.contentResolver
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        data class Entry(val id: String, val name: String, val isDir: Boolean, val size: Long)
        val entries = mutableListOf<Entry>()
        val cursor = resolver.query(children, columns, null, null, null) ?: error("dossier du jeu illisible")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id: String = c.getString(0) ?: continue
                val name: String = c.getString(1)?.replace('/', '_') ?: continue
                entries += Entry(id, name, c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR, if (c.isNull(3)) -1L else c.getLong(3))
            }
        }

        var count = 0
        dest.mkdirs()
        for (e in entries) {
            val out = File(dest, e.name)
            if (e.isDir) {
                count += copyTree(context, treeUri, e.id, out)
                continue
            }
            // Inutile sur Android : l'exécutable Windows et ses bibliothèques
            val lower = e.name.lowercase()
            if (lower.endsWith(".exe") || lower.endsWith(".dll")) continue
            if (out.exists() && e.size >= 0 && out.length() == e.size) continue
            val tmp = File(dest, "${e.name}.part")
            resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(treeUri, e.id))?.use { input ->
                tmp.outputStream().use { input.copyTo(it, 1 shl 17) }
            } ?: error("fichier illisible : ${e.name}")
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            count++
        }
        return count
    }
}
