package com.reboy.data

import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Pilote GPU Vulkan custom (format AdrenoTools, ex. Mesa Turnip `.zip`). */
data class GpuDriverInfo(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val libraryName: String,
    val dir: File,
) {
    val label: String
        get() = if (version.isNotBlank() && !name.contains(version, ignoreCase = true)) "$name ($version)" else name
}

/**
 * Gestionnaire de pilotes Vulkan custom stockés dans `filesDir/gpu_drivers/<id>/`.
 * Obligatoire dans le stockage interne de l'appli : Android interdit `dlopen()` depuis `/sdcard`.
 */
object GpuDriverManager {
    private const val TAG = "ReBoyDriver"
    private const val DIR_NAME = "gpu_drivers"
    private const val META_FILE = "meta.json"

    private fun root(context: Context): File = File(context.filesDir, DIR_NAME).apply { mkdirs() }

    fun list(context: Context): List<GpuDriverInfo> =
        root(context).listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull(::readInfo)
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()

    fun find(context: Context, id: String?): GpuDriverInfo? {
        if (id.isNullOrBlank()) return null
        val dir = File(root(context), sanitizeId(id))
        return if (dir.isDirectory) readInfo(dir) else null
    }

    fun delete(context: Context, id: String?): Boolean {
        if (id.isNullOrBlank()) return false
        val dir = File(root(context), sanitizeId(id))
        return dir.exists() && dir.deleteRecursively()
    }

    /** Importe un fichier `.zip` AdrenoTools depuis un [File] ou un [Uri] `content://` / `file://`. */
    fun importZip(context: Context, file: File): Result<GpuDriverInfo> =
        runCatching { file.inputStream().use { importStream(context, file.nameWithoutExtension, it) } }

    fun importZip(context: Context, uri: Uri): Result<GpuDriverInfo> = runCatching {
        if (uri.scheme == "file") {
            val f = uri.path?.let(::File)?.takeIf { it.isFile } ?: error("fichier introuvable")
            f.inputStream().use { importStream(context, f.nameWithoutExtension, it) }
        } else {
            val fallback = uri.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.') ?: "driver"
            context.contentResolver.openInputStream(uri)?.use { importStream(context, fallback, it) }
                ?: error("impossible d'ouvrir l'archive")
        }
    }

    private fun importStream(context: Context, fallbackName: String, input: InputStream): GpuDriverInfo {
        val tmp = File(root(context), ".tmp_${System.currentTimeMillis()}").apply { mkdirs() }
        try {
            var metaJson: String? = null
            val soFiles = mutableListOf<String>()

            ZipInputStream(input.buffered()).use { zip ->
                val buf = ByteArray(1 shl 15)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val rawName = entry.name.replace('\\', '/')
                    if (entry.isDirectory || rawName.contains("..") || rawName.startsWith("/")) {
                        zip.closeEntry()
                        continue
                    }
                    val base = rawName.substringAfterLast('/')
                    if (base.isBlank()) {
                        zip.closeEntry()
                        continue
                    }
                    val outFile = File(tmp, base)
                    outFile.outputStream().use { out ->
                        while (true) {
                            val n = zip.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                        }
                    }
                    when {
                        base.equals(META_FILE, ignoreCase = true) -> metaJson = outFile.readText()
                        base.endsWith(".so", ignoreCase = true) -> {
                            outFile.setReadable(true, false)
                            outFile.setExecutable(true, false)
                            soFiles += base
                        }
                    }
                    zip.closeEntry()
                }
            }

            if (soFiles.isEmpty()) error("aucune bibliothèque .so dans l'archive")
            val meta = metaJson?.let { runCatching { JSONObject(it) }.getOrNull() }
            val libraryName = meta?.optString("libraryName")?.takeIf { it.isNotBlank() && File(tmp, it).isFile }
                ?: soFiles.firstOrNull { it.startsWith("vulkan.", ignoreCase = true) }
                ?: soFiles.first()
            val name = meta?.optString("name")?.takeIf { it.isNotBlank() } ?: fallbackName
            val version = meta?.optString("driverVersion").orEmpty()
            val author = meta?.optString("author").orEmpty()

            // Écrit un meta.json normalisé pour une lecture rapide au démarrage
            val cleanMeta = JSONObject().apply {
                put("name", name)
                put("driverVersion", version)
                put("author", author)
                put("libraryName", libraryName)
            }
            File(tmp, META_FILE).writeText(cleanMeta.toString())

            val id = sanitizeId("${name}_$version").ifBlank { "driver_${System.currentTimeMillis()}" }
            val dest = File(root(context), id)
            dest.deleteRecursively()
            check(tmp.renameTo(dest)) { "impossible d'enregistrer le pilote" }
            Log.i(TAG, "Pilote importé : $name ($version) -> ${dest.name}/$libraryName")
            return GpuDriverInfo(id, name, version, author, libraryName, dest)
        } catch (t: Throwable) {
            tmp.deleteRecursively()
            throw t
        }
    }

    private fun readInfo(dir: File): GpuDriverInfo? {
        val metaFile = File(dir, META_FILE)
        val meta = if (metaFile.isFile) runCatching { JSONObject(metaFile.readText()) }.getOrNull() else null
        val libName = meta?.optString("libraryName")?.takeIf { it.isNotBlank() }
            ?: dir.listFiles()?.firstOrNull { it.isFile && it.name.endsWith(".so", ignoreCase = true) }?.name
            ?: return null
        if (!File(dir, libName).isFile) return null
        return GpuDriverInfo(
            id = dir.name,
            name = meta?.optString("name")?.ifBlank { dir.name } ?: dir.name,
            version = meta?.optString("driverVersion").orEmpty(),
            author = meta?.optString("author").orEmpty(),
            libraryName = libName,
            dir = dir,
        )
    }

    private fun sanitizeId(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9._-]+"), "_").trim('_').take(64)
}
