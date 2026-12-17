package com.reboy.files

import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.webkit.MimeTypeMap
import com.reboy.R
import com.reboy.ReBoyApp
import com.reboy.data.SaveManager
import java.io.File
import java.io.FileNotFoundException

/**
 * Montre le dossier de ReBoy (sauvegardes, sauvegardes rapides, captures, « À importer ») dans l'appli
 * « Fichiers » d'Android et dans le sélecteur de fichiers, sous le nom « ReBoy ». Le joueur peut y
 * copier ses sauvegardes venues d'un autre émulateur, récupérer les siennes, ou les envoyer sur Google Drive.
 *
 * Identifiant d'un document : « reboy: » suivi de son chemin relatif au dossier de ReBoy (« reboy: » pour la racine).
 */
class ReBoyDocumentsProvider : DocumentsProvider() {

    private val saves: SaveManager
        get() = (context!!.applicationContext as ReBoyApp).saves

    private val base: File
        get() = saves.root.apply { mkdirs() }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: ROOT_COLUMNS)
        val ctx = context!!
        c.newRow().apply {
            add(Root.COLUMN_ROOT_ID, ROOT_ID)
            add(Root.COLUMN_DOCUMENT_ID, ROOT_DOC)
            add(Root.COLUMN_TITLE, ctx.getString(R.string.app_name))
            add(Root.COLUMN_SUMMARY, ctx.getString(R.string.files_root_summary))
            add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
            add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_CREATE or Root.FLAG_LOCAL_ONLY or Root.FLAG_SUPPORTS_IS_CHILD)
            add(Root.COLUMN_AVAILABLE_BYTES, base.usableSpace)
            add(Root.COLUMN_MIME_TYPES, "*/*")
        }
        return c
    }

    override fun queryDocument(documentId: String?, projection: Array<out String>?): Cursor {
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        addRow(c, documentId ?: ROOT_DOC, fileFor(documentId))
        return c
    }

    override fun queryChildDocuments(parentDocumentId: String?, projection: Array<out String>?, sortOrder: String?): Cursor {
        val c = MatrixCursor(projection ?: DOC_COLUMNS)
        val parent = fileFor(parentDocumentId)
        if (isRoot(parentDocumentId)) saves.ensureFolders()
        parent.listFiles().orEmpty()
            .filter { !it.name.startsWith(".") && !it.name.endsWith(".tmp") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .forEach { addRow(c, idFor(it), it) }
        c.setNotificationUri(context!!.contentResolver, DocumentsContract.buildChildDocumentsUri(AUTHORITY, parentDocumentId))
        return c
    }

    override fun openDocument(documentId: String?, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = fileFor(documentId)
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        return if (mode.contains('w')) {
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            ParcelFileDescriptor.open(file, pfdMode, handler) { notifyChanged(file.parentFile) }
        } else {
            ParcelFileDescriptor.open(file, pfdMode)
        }
    }

    override fun createDocument(parentDocumentId: String?, mimeType: String?, displayName: String): String {
        val parent = fileFor(parentDocumentId)
        val clean = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "fichier" }
        var target = File(parent, clean)
        var n = 1
        while (target.exists()) {
            val stem = clean.substringBeforeLast('.', clean)
            val ext = clean.substringAfterLast('.', "").let { if (it.isEmpty() || it == clean) "" else ".$it" }
            target = File(parent, "$stem ($n)$ext"); n++
        }
        val ok = if (mimeType == Document.MIME_TYPE_DIR) target.mkdirs() else target.createNewFile()
        if (!ok) throw FileNotFoundException("impossible de créer $displayName")
        notifyChanged(parent)
        return idFor(target)
    }

    override fun deleteDocument(documentId: String?) {
        val file = fileFor(documentId)
        if (isRoot(documentId)) throw FileNotFoundException("racine")
        if (!file.deleteRecursively()) throw FileNotFoundException("impossible de supprimer $documentId")
        notifyChanged(file.parentFile)
    }

    override fun renameDocument(documentId: String?, displayName: String): String {
        val file = fileFor(documentId)
        if (isRoot(documentId)) throw FileNotFoundException("racine")
        val clean = displayName.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        val target = File(file.parentFile, clean)
        if (target.exists() || !file.renameTo(target)) throw FileNotFoundException("impossible de renommer $documentId")
        notifyChanged(file.parentFile)
        return idFor(target)
    }

    override fun isChildDocument(parentDocumentId: String?, documentId: String?): Boolean {
        val parent = fileFor(parentDocumentId).canonicalPath
        val child = fileFor(documentId).canonicalPath
        return child.startsWith("$parent/")
    }

    override fun getDocumentType(documentId: String?): String = mimeOf(fileFor(documentId))

    // ---- Outils ----

    private fun isRoot(documentId: String?) = documentId == null || relOf(documentId).isEmpty()

    private fun relOf(documentId: String) = documentId.removePrefix(ROOT_DOC).trim('/')

    private fun fileFor(documentId: String?): File {
        val root = base
        if (isRoot(documentId)) return root
        val f = File(root, relOf(documentId!!))
        val rootPath = root.canonicalPath
        val path = f.canonicalPath
        if (path != rootPath && !path.startsWith("$rootPath/")) throw FileNotFoundException("hors du dossier ReBoy")
        if (!f.exists()) throw FileNotFoundException(documentId)
        return f
    }

    private fun idFor(file: File): String = ROOT_DOC + file.relativeTo(base).invariantSeparatorsPath.let { if (it == ".") "" else it }

    private fun notifyChanged(dir: File?) {
        val ctx = context ?: return
        val id = dir?.let { runCatching { idFor(it) }.getOrNull() } ?: ROOT_DOC
        ctx.contentResolver.notifyChange(DocumentsContract.buildChildDocumentsUri(AUTHORITY, id), null)
    }

    private fun addRow(c: MatrixCursor, id: String, file: File) {
        val isDir = file.isDirectory
        var flags = 0
        if (isDir) flags = flags or Document.FLAG_DIR_SUPPORTS_CREATE
        else flags = flags or Document.FLAG_SUPPORTS_WRITE
        if (!isRoot(id) && !isProtectedFolder(relOf(id))) flags = flags or Document.FLAG_SUPPORTS_DELETE or Document.FLAG_SUPPORTS_RENAME
        c.newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, id)
            add(Document.COLUMN_DISPLAY_NAME, if (isRoot(id)) context!!.getString(R.string.app_name) else file.name)
            add(Document.COLUMN_MIME_TYPE, mimeOf(file))
            add(Document.COLUMN_SIZE, if (isDir) null else file.length())
            add(Document.COLUMN_LAST_MODIFIED, file.lastModified())
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    /** Les dossiers que ReBoy utilise lui-même ne peuvent pas être renommés ni supprimés depuis Fichiers. */
    private fun isProtectedFolder(rel: String) =
        rel in setOf("saves", "states", "screenshots", SaveManager.INBOX) ||
            (rel.count { it == '/' } == 1 && (rel.startsWith("saves/") || rel.startsWith("states/")) && fileFor(ROOT_DOC + rel).isDirectory)

    private fun mimeOf(file: File): String {
        if (file.isDirectory) return Document.MIME_TYPE_DIR
        val ext = file.extension.lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    companion object {
        const val AUTHORITY = "com.reboy.emulator.files"
        const val ROOT_ID = "reboy"
        const val ROOT_DOC = "reboy:"

        private val ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE, Root.COLUMN_SUMMARY,
            Root.COLUMN_ICON, Root.COLUMN_FLAGS, Root.COLUMN_AVAILABLE_BYTES, Root.COLUMN_MIME_TYPES,
        )
        private val DOC_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS,
        )

        fun documentUri(id: String): Uri = DocumentsContract.buildDocumentUri(AUTHORITY, id)

        /** Uri d'un fichier du dossier ReBoy, à partager (Google Drive…) ou à ouvrir. */
        fun uriFor(context: Context, file: File): Uri? {
            val root = (context.applicationContext as ReBoyApp).saves.root
            val rel = runCatching { file.relativeTo(root).invariantSeparatorsPath }.getOrNull() ?: return null
            if (rel.startsWith("..")) return null
            return documentUri(ROOT_DOC + rel)
        }

        /** Ouvre le dossier ReBoy dans l'appli Fichiers d'Android. Renvoie false si aucune appli ne sait le faire. */
        fun openInFilesApp(context: Context): Boolean {
            val rootUri = DocumentsContract.buildRootUri(AUTHORITY, ROOT_ID)
            val attempts = listOf(
                Intent(Intent.ACTION_VIEW).setDataAndType(rootUri, "vnd.android.document/root"),
                Intent(Intent.ACTION_VIEW).setDataAndType(documentUri(ROOT_DOC), Document.MIME_TYPE_DIR),
                Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(DocumentsContract.EXTRA_INITIAL_URI, documentUri(ROOT_DOC)),
            )
            for (intent in attempts) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (runCatching { context.startActivity(intent) }.isSuccess) return true
            }
            return false
        }
    }
}
