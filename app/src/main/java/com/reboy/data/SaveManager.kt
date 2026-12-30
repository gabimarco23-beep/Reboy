package com.reboy.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.core.Profile
import com.reboy.util.safeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Sauvegardes physiques sur le téléphone, dans le dossier « ReBoy » à la racine du stockage interne
 * quand le joueur a donné l'accès aux fichiers : ce dossier reste en place si ReBoy est désinstallé,
 * et toute appli de fichiers le voit. Sans cet accès, elles restent dans le dossier privé de l'appli
 * (Android/data/com.reboy.emulator/files), effacé à la désinstallation. Dans les deux cas, le dossier
 * apparaît aussi dans l'appli « Fichiers » d'Android sous le nom « ReBoy »
 * (voir [com.reboy.files.ReBoyDocumentsProvider]). Contenu :
 *
 * - saves/<console>/« Nom du jeu - Profil.sav » : la sauvegarde du jeu (celle de la cartouche)
 * - states/<console>/« Nom du jeu - Profil.stateN » : les sauvegardes rapides + leur aperçu .png
 * - screenshots/ : les captures d'écran
 * - « À importer » : un dossier libre où le joueur dépose les sauvegardes venues d'un autre émulateur
 *
 * L'export et l'import passent par le sélecteur de fichiers d'Android, qui propose aussi
 * Google Drive quand l'appli Drive est installée : le joueur choisit où il veut.
 */
class SaveManager(context: Context) {
    private val appContext = context.applicationContext

    /** Dossier privé de l'appli : effacé quand ReBoy est désinstallé. */
    private val privateRoot: File
        get() = appContext.getExternalFilesDir(null) ?: appContext.filesDir

    /** Dossier public « Stockage interne/ReBoy » : gardé même si ReBoy est désinstallé. */
    val publicRoot: File
        get() = File(Environment.getExternalStorageDirectory(), PUBLIC_FOLDER)

    /** true quand le joueur a donné à ReBoy l'accès aux fichiers du téléphone. */
    val hasPublicAccess: Boolean
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            appContext.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }

    /** true quand les sauvegardes sont dans le dossier public (gardées après une désinstallation). */
    val usesPublicFolder: Boolean
        get() = hasPublicAccess && (publicRoot.isDirectory || publicRoot.mkdirs())

    /** Dossier où tout est rangé en ce moment. */
    val root: File
        get() = if (usesPublicFolder) publicRoot else privateRoot

    /**
     * Après l'accès aux fichiers : déplace ce qui est encore dans le dossier privé vers « ReBoy ».
     * Un fichier déjà présent des deux côtés garde la version la plus récente ; l'autre devient « .bak ».
     * Renvoie le nombre de fichiers déplacés.
     */
    suspend fun migrateToPublic(): Int = withContext(Dispatchers.IO) {
        if (!usesPublicFolder) return@withContext 0
        val from = privateRoot
        val to = publicRoot
        if (from.canonicalPath == to.canonicalPath || !from.isDirectory) return@withContext 0
        var moved = 0
        from.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.toList().forEach { src ->
            val rel = src.relativeTo(from).path
            val dst = File(to, rel)
            runCatching {
                dst.parentFile?.mkdirs()
                if (dst.exists()) {
                    if (src.lastModified() > dst.lastModified()) {
                        dst.copyTo(File(dst.path + ".bak"), overwrite = true)
                        src.copyTo(dst, overwrite = true)
                    } else {
                        src.copyTo(File(dst.path + ".bak"), overwrite = true)
                    }
                } else {
                    src.copyTo(dst)
                }
                dst.setLastModified(src.lastModified())
                src.delete()
                moved++
            }
        }
        // Dossiers vides laissés derrière
        from.walkBottomUp().filter { it.isDirectory && it != from }.forEach { it.delete() }
        ensureFolders()
        moved
    }

    /** Dossier libre où déposer des sauvegardes venues d'un autre émulateur. */
    val inboxDir: File
        get() = File(root, INBOX).apply { mkdirs() }

    /** Crée l'arborescence pour qu'elle soit déjà visible dans l'appli Fichiers. */
    fun ensureFolders() {
        inboxDir
        Platform.onPhone.forEach { p ->
            File(root, "saves/${p.id}").mkdirs()
            File(root, "states/${p.id}").mkdirs()
        }
        File(root, "screenshots").mkdirs()
    }

    private fun baseName(game: Game, profile: Profile) = "${game.title} - ${profile.name}".safeFileName()

    private fun dir(name: String, game: Game) = File(root, "$name/${game.platform.id}").apply { mkdirs() }

    /** Dossier racine des sauvegardes d'une console (ex. `saves/3ds` où Azahar place `Azahar/sdmc/`). */
    fun platformSavesDir(platform: Platform): File = File(root, "saves/${platform.id}").apply { mkdirs() }

    /** Racine `sdmc` d'Azahar dans le dossier de sauvegardes ReBoy. */
    fun n3dsSdmcRoot(): File = File(platformSavesDir(Platform.N3DS), N3DS_SDMC_REL)

    /** Dossier de données de sauvegarde Azahar (`sdmc/.../title/00040000/<titleId>/data/00000001`). */
    fun n3dsTitleDataDir(game: Game): File? {
        if (game.platform != Platform.N3DS) return null
        val titleId = N3dsTitleId.read(appContext, game.uri) ?: return null
        return File(n3dsSdmcRoot(), "Nintendo 3DS/$N3DS_ID0/$N3DS_ID0/title/00040000/$titleId/data/00000001")
    }

    /** Fichier `.sav` classique (ou hérité) à côté des sauvegardes de la console. */
    fun legacySaveFile(game: Game, profile: Profile): File = File(dir("saves", game), "${baseName(game, profile)}.sav")

    /**
     * Pour les jeux 3DS, Azahar lit et écrit directement dans `sdmc/.../title/00040000/<titleId>/data/00000001/main`
     * (ou les fichiers `.dat`/`.bin`/`.sav` du même dossier pour les jeux multi-fichiers comme Ocarina of Time 3D).
     */
    fun saveFile(game: Game, profile: Profile): File {
        if (game.platform == Platform.N3DS) {
            val dataDir = n3dsTitleDataDir(game)
            if (dataDir != null) {
                val mainFile = File(dataDir, "main")
                if (mainFile.exists()) return mainFile
                val existing = dataDir.listFiles()
                    ?.filter { it.isFile && !it.name.endsWith(".bak") && !it.name.endsWith(".tmp") }
                    ?.maxByOrNull { it.lastModified() }
                if (existing != null) return existing
                return mainFile
            }
        }
        return legacySaveFile(game, profile)
    }

    /**
     * Si un joueur avait déjà importé un fichier `.sav` hérité (`saves/3ds/Jeu - Profil.sav`)
     * avant la gestion native `sdmc/title/.../main`, on le copie automatiquement au bon endroit
     * pour qu'Azahar l'exploite immédiatement (l'ancien fichier est renommé en `.migrated`).
     */
    fun migrateLegacyN3dsSave(game: Game, profile: Profile): Boolean {
        if (game.platform != Platform.N3DS) return false
        val legacy = legacySaveFile(game, profile)
        if (!legacy.isFile || legacy.length() == 0L) return false
        val dataDir = n3dsTitleDataDir(game) ?: return false
        val target = File(dataDir, "main")
        return runCatching {
            dataDir.mkdirs()
            // Si `main` existe déjà et est plus récent, on ne l'écrase pas.
            if (target.isFile && target.lastModified() >= legacy.lastModified()) return@runCatching false
            if (target.isFile) target.copyTo(File(target.path + ".bak"), overwrite = true)
            val tmp = File(target.path + ".tmp")
            legacy.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(target)) { legacy.copyTo(target, overwrite = true); tmp.delete() }
            N3dsTitleId.ensureMetadata(dataDir)
            legacy.renameTo(File(legacy.path + ".migrated"))
            android.util.Log.i("ReBoySave", "Sauvegarde 3DS migrée : ${legacy.name} -> ${target.path}")
            true
        }.onFailure {
            android.util.Log.e("ReBoySave", "Échec migration 3DS ${legacy.name} : ${it.message}")
        }.getOrDefault(false)
    }

    /**
     * Importe un dossier `sdmc` Azahar complet (ou son dossier parent contenant `sdmc/`),
     * en fusionnant `title/` et `extdata/` dans `saves/3ds/Azahar/sdmc/`.
     * Les fichiers existants sont sauvegardés en `.bak`. Renvoie le nombre de fichiers copiés.
     */
    suspend fun importN3dsSdmcFolder(sourceDir: File): Int = withContext(Dispatchers.IO) {
        val sdmcSrc = when {
            File(sourceDir, "Nintendo 3DS").isDirectory -> sourceDir
            File(sourceDir, "sdmc/Nintendo 3DS").isDirectory -> File(sourceDir, "sdmc")
            else -> return@withContext -1
        }
        val dstRoot = n3dsSdmcRoot()
        var count = 0
        runCatching {
            sdmcSrc.walkTopDown()
                .filter { it.isFile && !it.name.endsWith(".tmp") && !it.name.endsWith(".bak") }
                .forEach { src ->
                    val rel = src.relativeTo(sdmcSrc).path
                    val dst = File(dstRoot, rel)
                    dst.parentFile?.mkdirs()
                    if (dst.exists() && dst.length() != src.length()) {
                        dst.copyTo(File(dst.path + ".bak"), overwrite = true)
                    }
                    src.copyTo(dst, overwrite = true)
                    dst.setLastModified(src.lastModified())
                    count++
                }
        }.getOrElse { return@withContext -1 }
        count
    }

    fun stateFile(game: Game, profile: Profile, slot: Int): File =
        File(dir("states", game), "${baseName(game, profile)}.state$slot")

    fun stateThumbnail(game: Game, profile: Profile, slot: Int): File =
        File(dir("states", game), "${baseName(game, profile)}.state$slot.png")

    fun screenshotDir(): File = File(root, "screenshots").apply { mkdirs() }

    /** Nom proposé au joueur quand il exporte. */
    fun exportName(game: Game, profile: Profile): String {
        if (game.platform == Platform.N3DS) {
            val f = saveFile(game, profile)
            if (f.name == "main") return "main"
            return f.name
        }
        return "${baseName(game, profile)}.sav"
    }

    suspend fun writeThumbnail(file: File, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        runCatching { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /** Copie la sauvegarde vers l'endroit choisi (fichier sur le téléphone, Google Drive…). */
    suspend fun export(game: Game, profile: Profile, target: Uri): Boolean = withContext(Dispatchers.IO) {
        val source = saveFile(game, profile)
        if (!source.exists()) return@withContext false
        runCatching {
            appContext.contentResolver.openOutputStream(target, "w")?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } != null
        }.getOrDefault(false)
    }

    /** Résultat d'un import, pour afficher le bon message au joueur. */
    enum class ImportResult { OK, CONVERTED, EMPTY, TOO_BIG, NOT_A_SAVE, NOT_N64, FAILED }

    /**
     * Remplace la sauvegarde du jeu pour ce profil par un fichier choisi par le joueur
     * (venu d'un autre émulateur, du téléphone ou de Google Drive). L'ancienne est gardée en « .bak ».
     *
     * Formats acceptés : la sauvegarde brute de la cartouche, qu'utilisent mGBA, VBA, My Boy!, SameBoy,
     * melonDS, DraStic, RetroArch (.srm)… Le pied de page ajouté par DeSmuME (.dsv) est retiré.
     */
    suspend fun import(game: Game, profile: Profile, source: Uri): ImportResult = withContext(Dispatchers.IO) {
        val name = displayName(source).orEmpty()
        if (name.substringAfterLast('.', "").lowercase() in STATE_EXTENSIONS) return@withContext ImportResult.NOT_A_SAVE
        val size = fileSize(source)
        if (size > MAX_SAVE_SIZE) return@withContext ImportResult.TOO_BIG
        val bytes = runCatching {
            appContext.contentResolver.openInputStream(source)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(1 shl 16)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_SAVE_SIZE) return@withContext ImportResult.TOO_BIG
                    out.write(buffer, 0, n)
                }
                out.toByteArray()
            }
        }.getOrNull() ?: return@withContext ImportResult.FAILED
        if (bytes.isEmpty()) return@withContext ImportResult.EMPTY

        // Les autres fichiers (.sra, .fla, .mpk) ne sont qu'un morceau de la sauvegarde, qui irait au mauvais endroit
        if (game.platform == Platform.N64 && bytes.size != N64_SAVE_SIZE && bytes.size > N64_EEPROM_SIZE) return@withContext ImportResult.NOT_N64

        val (data, converted) = SaveFormats.toRaw(bytes)
        val target = saveFile(game, profile)
        runCatching {
            target.parentFile?.mkdirs()
            if (target.exists()) target.copyTo(File(target.path + ".bak"), overwrite = true)
            val tmp = File(target.path + ".tmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(target)) { target.writeBytes(data); tmp.delete() }
            if (game.platform == Platform.N3DS) {
                n3dsTitleDataDir(game)?.let { N3dsTitleId.ensureMetadata(it) }
            }
            if (converted) ImportResult.CONVERTED else ImportResult.OK
        }.getOrDefault(ImportResult.FAILED)
    }

    fun hasSave(game: Game, profile: Profile) = saveFile(game, profile).exists()

    /** Date de la dernière écriture de la sauvegarde (0 s'il n'y en a pas). */
    fun saveDate(game: Game, profile: Profile): Long = saveFile(game, profile).takeIf { it.exists() }?.lastModified() ?: 0L

    /**
     * Sauvegardes déposées dans « À importer » qui portent le nom du jeu
     * (« Pokemon Emeraude.sav » pour « Pokemon Emeraude.gba »).
     */
    fun inboxMatches(game: Game): List<File> {
        val keys = setOf(
            game.fileName.substringBeforeLast('.').lowercase(),
            game.title.lowercase(),
        )
        return inboxDir.listFiles().orEmpty()
            .filter { it.isFile && it.extension.lowercase() in SAVE_EXTENSIONS }
            .filter { f -> f.nameWithoutExtension.lowercase().let { n -> keys.any { k -> n == k || n.startsWith("$k (") || n.startsWith("$k.") } } }
            .sortedByDescending { it.lastModified() }
    }

    /** Toutes les sauvegardes (jeu + rapides) dans un seul .zip, pour tout garder ou changer de téléphone. */
    suspend fun exportAll(target: Uri): Int = withContext(Dispatchers.IO) {
        var count = 0
        runCatching {
            appContext.contentResolver.openOutputStream(target, "w")?.use { raw ->
                ZipOutputStream(raw.buffered()).use { zip ->
                    listOf("saves", "states").forEach { top ->
                        File(root, top).walkTopDown()
                            .onEnter { !it.path.endsWith("/$N3DS_LOAD_REL") }
                            .filter { it.isFile && !it.name.endsWith(".tmp") }
                            .forEach { f ->
                                zip.putNextEntry(ZipEntry(f.relativeTo(root).invariantSeparatorsPath).apply { time = f.lastModified() })
                                f.inputStream().use { it.copyTo(zip) }
                                zip.closeEntry()
                                if (top == "saves" && f.extension == "sav") count++
                            }
                    }
                }
            } ?: return@withContext -1
        }.getOrElse { return@withContext -1 }
        count
    }

    private fun displayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment

    private fun fileSize(uri: Uri): Long = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        }
    }.getOrNull() ?: -1L

    companion object {
        const val INBOX = "À importer"
        const val PUBLIC_FOLDER = "ReBoy"
        const val N3DS_SDMC_REL = "Azahar/sdmc"
        /** Textures et mods : jusqu'à plusieurs Go, ils ne partent pas avec les sauvegardes. */
        const val N3DS_LOAD_REL = "Azahar/load"
        const val N3DS_ID0 = "00000000000000000000000000000000"

        /** Une sauvegarde de cartouche DS fait au plus 8 Mo ; au-delà, ce n'est pas une sauvegarde. */
        const val MAX_SAVE_SIZE = 16L * 1024 * 1024

        /** N64 : le moteur range tout dans un fichier, la puce EEPROM d'abord (celle d'un fichier .eep). */
        private const val N64_SAVE_SIZE = 296_960
        private const val N64_EEPROM_SIZE = 2048

        val SAVE_EXTENSIONS = setOf("sav", "srm", "dsv", "sa1", "sav1", "bin", "eep", "fla", "sra", "dss", "dat")

        /** Sauvegardes rapides d'autres émulateurs : propres à chaque émulateur, donc impossibles à reprendre. */
        val STATE_EXTENSIONS = setOf("ss0", "ss1", "ss2", "ss3", "ss4", "ss5", "ss6", "ss7", "ss8", "ss9", "sgm", "state", "st0", "mst", "ml1", "ml2", "ml3", "dst", "gqs")
    }
}

/** Conversion des sauvegardes d'autres émulateurs vers la sauvegarde brute de la cartouche. */
object SaveFormats {
    private const val DESMUME_MARKER = "|<--Snip above here to create a raw sav by excluding this DeSmuME savedata footer:"

    /** Renvoie la sauvegarde brute, et true si une conversion a eu lieu. */
    fun toRaw(bytes: ByteArray): Pair<ByteArray, Boolean> {
        // DeSmuME (.dsv) : la sauvegarde brute, suivie d'un pied de page de 122 octets qui commence par ce texte.
        val marker = DESMUME_MARKER.toByteArray(Charsets.US_ASCII)
        val searchFrom = (bytes.size - 512).coerceAtLeast(0)
        for (i in bytes.size - marker.size downTo searchFrom) {
            if (i >= 0 && matchesAt(bytes, marker, i)) return bytes.copyOf(i) to true
        }
        return bytes to false
    }

    private fun matchesAt(bytes: ByteArray, pattern: ByteArray, at: Int): Boolean {
        if (at + pattern.size > bytes.size) return false
        for (j in pattern.indices) if (bytes[at + j] != pattern[j]) return false
        return true
    }
}
