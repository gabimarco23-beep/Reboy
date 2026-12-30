package com.reboy.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import com.reboy.core.Game
import com.reboy.core.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

/** Réglages graphiques prêts à l'emploi. L'API et le pilote ne changent pas : ils dépendent du téléphone. */
enum class N3dsPreset(
    private val resolution: Int,
    private val filter: N3dsTextureFilter,
    private val accurate: Boolean,
) {
    SMOOTH(2, N3dsTextureFilter.NONE, false),
    BALANCED(3, N3dsTextureFilter.NONE, false),
    BEAUTIFUL(4, N3dsTextureFilter.NONE, true),
    MAXIMUM(MAX_N3DS_RESOLUTION, N3dsTextureFilter.XBRZ, true);

    fun applyTo(s: ConsoleSettings) = s.copy(
        n3dsResolutionFactor = resolution,
        n3dsTextureFilter = filter,
        n3dsTextureSampling = N3dsTextureSampling.GAME_CONTROLLED,
        // La 3D entrelacée ou côte à côte mélange les vues des deux yeux : contours baveux sur un écran normal
        n3dsRender3d = N3dsStereoMode.OFF,
        n3dsFactor3d = 0,
        n3dsCpuClock = 100,
        n3dsAccurateMul = accurate,
        n3dsHwShader = true,
        n3dsShaderJit = true,
        n3dsDiskShaderCache = true,
        n3dsDirectDisplay = true,
        n3dsCpuJit = true,
        n3dsDumpTextures = false,
    )

    companion object {
        /** Le profil en place, ou null si le joueur a ses propres réglages. */
        fun of(s: ConsoleSettings) = entries.firstOrNull { it.applyTo(s) == s }
    }
}

/** Reprend d'un dossier Azahar (Android ou PC) ses réglages graphiques, textures, mods et pilotes. Rien n'y est modifié. */
object AzaharImport {
    data class Report(
        val settings: Boolean,
        val games: Int,
        val textureFiles: Int,
        val modFiles: Int,
        val drivers: Int,
    ) {
        val isEmpty get() = !settings && games == 0 && textureFiles == 0 && modFiles == 0 && drivers == 0
    }

    class NoSpace : IOException()

    private val TITLE_ID = Regex("[0-9A-Fa-f]{16}")
    private val IMAGES = setOf("png", "dds", "ktx", "jpg", "jpeg")
    private val MOD_FOLDERS = setOf("romfs", "romfs_ext", "exefs", "exefs_ext")
    private val MOD_FILES = setOf("code.ips", "code.bps", "exheader.bin")

    /** Place laissée libre pour les sauvegardes et le reste du téléphone. */
    private const val SPARE = 300L shl 20

    fun isAzaharFolder(dir: File) =
        File(dir, "config/config.ini").isFile || File(dir, "load/textures").isDirectory ||
            File(dir, "load/mods").isDirectory || File(dir, "gpu_drivers").isDirectory

    /** Le dossier d'Azahar est choisi librement par le joueur : on regarde à la racine et un étage plus bas. */
    suspend fun find(saves: SaveManager): File? = withContext(Dispatchers.IO) {
        if (!saves.hasPublicAccess) return@withContext null
        val top = folders(Environment.getExternalStorageDirectory())
        (top.asSequence() + top.asSequence().flatMap { folders(it).asSequence() })
            .filter { File(it, "config/config.ini").isFile && File(it, "sdmc").isDirectory }
            // Plusieurs dossiers : celui servi en dernier
            .maxByOrNull { File(it, "config/config.ini").lastModified() }
    }

    private fun folders(dir: File) =
        dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') && it.name != "Android" }

    suspend fun import(
        context: Context,
        source: File,
        saves: SaveManager,
        settings: SettingsRepository,
        games: List<Game>,
        onProgress: (Int) -> Unit,
    ): Report = withContext(Dispatchers.IO) {
        val load = loadDir(saves)
        val textures = pending(File(source, "load/textures"), File(load, "textures")) { it.extension.lowercase() in IMAGES || it.name == "pack.json" }
        val mods = pending(File(source, "load/mods"), File(load, "mods")) { true }
        val all = textures.todo + mods.todo
        val total = all.sumOf { it.first.length() }
        if (total + SPARE > load.usableSpace) throw NoSpace()

        var done = 0L
        for ((from, to) in all) {
            ensureActive()
            from.inputStream().use { write(it, to) }
            done += from.length()
            onProgress((done * 100 / total.coerceAtLeast(1)).toInt())
        }

        val drivers = File(source, "gpu_drivers").listFiles().orEmpty()
            .filter { it.isFile && it.extension.equals("zip", ignoreCase = true) }
            .count { GpuDriverManager.importZip(context, it).isSuccess }

        val ini = File(source, "config/config.ini").takeIf { it.isFile }?.let { parseIni(it.readText()) }
        settings.updateConsole(Platform.N3DS) { s ->
            val imported = if (ini != null) applyIni(s, ini) else s
            if (textures.count > 0) imported.copy(n3dsCustomTextures = true) else imported
        }

        // Un ancien réglage par jeu cacherait celui d'Azahar : chaque jeu prend le sien, ou celui de la console
        var gameCount = 0
        if (ini != null) for (game in games.filter { it.platform == Platform.N3DS }) {
            val file = titleId(context, game)?.let { File(source, "config/custom/$it.ini") }?.takeIf { it.isFile }
            val own = if (file != null) overrides(parseIni(file.readText())) else GameOverrides()
            settings.updateGame(game.id) {
                it.copy(
                    n3dsGraphicsApi = own.n3dsGraphicsApi,
                    n3dsResolutionFactor = own.n3dsResolutionFactor,
                    n3dsCpuClock = own.n3dsCpuClock,
                )
            }
            if (!own.isEmpty) gameCount++
        }
        Report(ini != null, gameCount, textures.count, mods.count, drivers)
    }

    /**
     * Installe un pack de textures ou un mod téléchargé (.zip) pour [game]. Un pack rangé par numéro de jeu
     * garde la partie de ce jeu ; sinon tout va à ce jeu (beaucoup de packs servent à plusieurs régions).
     * Renvoie le nombre de fichiers installés.
     */
    suspend fun installPack(context: Context, uri: Uri, game: Game, saves: SaveManager): Int = withContext(Dispatchers.IO) {
        val id = titleId(context, game) ?: return@withContext -1
        fun open(): InputStream =
            if (uri.scheme == "file") File(uri.path!!).inputStream()
            else context.contentResolver.openInputStream(uri) ?: throw IOException("archive illisible")

        suspend fun entries(block: (List<String>, ZipInputStream) -> Unit) = ZipInputStream(open().buffered()).use { zip ->
            while (true) {
                ensureActive()
                val entry = zip.nextEntry ?: break
                val path = entry.name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
                if (!entry.isDirectory && path.isNotEmpty() && ".." !in path) block(path, zip)
            }
        }

        var hasOwnFolder = false
        entries { path, _ -> if (path.any { it.equals(id, ignoreCase = true) }) hasOwnFolder = true }

        val load = loadDir(saves)
        var count = 0
        entries { path, zip ->
            val at = path.indexOfFirst { TITLE_ID.matches(it) }
            if (hasOwnFolder && (at < 0 || !path[at].equals(id, ignoreCase = true))) return@entries
            val rel = path.drop(at + 1)
            val target = packTarget(rel) ?: return@entries
            if (load.usableSpace < SPARE) throw NoSpace()
            write(zip, File(load, "${target.first}/$id/${target.second}"))
            count++
        }
        if (count > 0) settings(context) { it.copy(n3dsCustomTextures = true) }
        count
    }

    private suspend fun settings(context: Context, change: (ConsoleSettings) -> ConsoleSettings) =
        (context.applicationContext as com.reboy.ReBoyApp).settings.updateConsole(Platform.N3DS, change)

    /** Où ranger un fichier d'un pack : (« textures » ou « mods », chemin), ou null s'il ne sert à rien. */
    internal fun packTarget(path: List<String>): Pair<String, String>? {
        if (path.isEmpty()) return null
        val mod = path.indexOfFirst { it.lowercase() in MOD_FOLDERS }
        val name = path.last()
        return when {
            mod in 0 until path.lastIndex -> "mods" to (listOf(path[mod].lowercase()) + path.drop(mod + 1)).joinToString("/")
            name.lowercase() in MOD_FILES -> "mods" to name.lowercase()
            name.equals("pack.json", ignoreCase = true) -> "textures" to "pack.json"
            name.substringAfterLast('.', "").lowercase() in IMAGES -> "textures" to path.joinToString("/")
            else -> null
        }
    }

    /** Numéro complet du jeu, comme le nom de ses dossiers chez Azahar. */
    fun titleId(context: Context, game: Game): String? =
        N3dsTitleId.read(context, game.uri)?.let { "00040000$it".uppercase() }

    private fun loadDir(saves: SaveManager) = File(saves.platformSavesDir(Platform.N3DS), SaveManager.N3DS_LOAD_REL).apply {
        mkdirs()
        // Sans ce fichier, la galerie du téléphone se remplirait de textures
        runCatching { File(this, ".nomedia").createNewFile() }
    }

    private class Pending(val count: Int, val todo: List<Pair<File, File>>)

    /** Fichiers à copier ; ceux déjà là avec la même taille sont laissés, pour reprendre une copie coupée. */
    private fun pending(from: File, to: File, keep: (File) -> Boolean): Pending {
        if (!from.isDirectory || from.canonicalPath == to.canonicalPath) return Pending(0, emptyList())
        val files = from.walkTopDown().filter { it.isFile && it.name != ".nomedia" && keep(it) }.toList()
        val todo = files.map { it to File(to, it.relativeTo(from).path) }
            .filter { (a, b) -> !b.isFile || a.length() != b.length() }
        return Pending(files.size, todo)
    }

    private fun write(input: InputStream, to: File) {
        to.parentFile?.mkdirs()
        val tmp = File(to.path + ".tmp")
        try {
            tmp.outputStream().use { input.copyTo(it, 1 shl 16) }
            if (!tmp.renameTo(to)) {
                to.delete()
                if (!tmp.renameTo(to)) throw IOException("impossible d'écrire ${to.name}")
            }
        } finally {
            tmp.delete()
        }
    }

    // ---- config.ini ----

    internal fun parseIni(text: String): Map<String, String> = buildMap {
        text.lineSequence().map { it.trim() }.forEach { line ->
            if (line.isEmpty() || line[0] == '#' || line[0] == ';' || line[0] == '[') return@forEach
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEach
            val value = line.substring(eq + 1).trim()
            if (value.isNotEmpty()) put(line.substring(0, eq).trim(), value)
        }
    }

    private fun Map<String, String>.int(key: String) = get(key)?.toDoubleOrNull()?.toInt()
    private fun Map<String, String>.flag(key: String, default: Boolean) = when (get(key)?.lowercase()) {
        "1", "true" -> true
        "0", "false" -> false
        else -> default
    }

    private fun api(value: Int?) = when (value) {
        0 -> N3dsGraphicsApi.SOFTWARE
        1 -> N3dsGraphicsApi.OPENGL
        2 -> N3dsGraphicsApi.VULKAN
        else -> null
    }

    /** 0 = « automatique » chez Azahar : 4× couvre les écrans de téléphone. */
    private fun resolution(value: Int?) = when {
        value == null -> null
        value <= 0 -> 4
        else -> value.coerceAtMost(MAX_N3DS_RESOLUTION)
    }

    /** Un réglage absent du fichier vaut la valeur d'origine d'Azahar, pas celle de ReBoy. */
    internal fun applyIni(s: ConsoleSettings, ini: Map<String, String>) = s.copy(
        n3dsGraphicsApi = api(ini.int("graphics_api")) ?: N3dsGraphicsApi.VULKAN,
        n3dsResolutionFactor = resolution(ini.int("resolution_factor")) ?: 1,
        n3dsHwShader = ini.flag("use_hw_shader", true),
        n3dsShaderJit = ini.flag("use_shader_jit", true),
        n3dsAccurateMul = ini.flag("shaders_accurate_mul", false),
        n3dsDiskShaderCache = ini.flag("use_disk_shader_cache", true),
        n3dsTextureFilter = N3dsTextureFilter.entries.getOrNull(ini.int("texture_filter") ?: 0) ?: N3dsTextureFilter.NONE,
        n3dsTextureSampling = N3dsTextureSampling.entries.getOrNull(ini.int("texture_sampling") ?: 0) ?: N3dsTextureSampling.GAME_CONTROLLED,
        n3dsCustomTextures = ini.flag("custom_textures", false),
        n3dsDumpTextures = false,
        n3dsRender3d = N3dsStereoMode.entries.getOrNull(ini.int("render_3d") ?: 0) ?: N3dsStereoMode.OFF,
        n3dsFactor3d = (ini.int("factor_3d") ?: 0).coerceIn(0, 100),
        n3dsCpuJit = ini.flag("use_cpu_jit", true),
        n3dsCpuClock = (ini.int("cpu_clock_percentage") ?: 100).coerceIn(25, 400),
        n3dsNew3ds = ini.flag("is_new_3ds", true),
        n3dsAudioEmulation = N3dsAudioEmulation.entries.getOrNull(ini.int("audio_emulation") ?: 0) ?: N3dsAudioEmulation.HLE,
    )

    internal fun overrides(ini: Map<String, String>) = GameOverrides(
        n3dsGraphicsApi = api(ini.int("graphics_api")),
        n3dsResolutionFactor = resolution(ini.int("resolution_factor")),
        n3dsCpuClock = ini.int("cpu_clock_percentage")?.coerceIn(25, 400),
    )
}
