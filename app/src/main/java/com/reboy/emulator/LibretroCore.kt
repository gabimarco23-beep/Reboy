package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.BiosChoice
import com.reboy.data.EffectiveSettings
import java.io.File

/**
 * Description d'un moteur libretro embarqué dans l'APK (fichier lib<nom>_libretro.so).
 * [license] et [sourceUrl] sont affichés dans les paramètres.
 */
data class LibretroCoreSpec(
    val libName: String,
    val displayName: String,
    val license: String,
    val sourceUrl: String,
)

/**
 * Un vrai moteur (mGBA, SameBoy, melonDS) chargé via le frontal libretro natif.
 *
 * Les réglages de ReBoy sont traduits en options du cœur en cherchant, parmi les options que le
 * cœur déclare, celles dont le nom et les valeurs correspondent : cela marche avec les différentes
 * versions des cœurs sans dépendre d'un nom exact.
 */
class LibretroCore(
    override val platform: Platform,
    private val spec: LibretroCoreSpec,
) : EmulatorCore {

    override var info = CoreInfo(spec.displayName, "", spec.license, isPlaceholder = false)
        private set

    private var loadedFps = 60.0

    /** Suit les changements de cadence en cours de partie (RPG Maker : Graphics.frame_rate). */
    override val fps: Double
        get() = if (loaded) LibretroBridge.nativeFps() else loadedFps

    private var saveFile: File? = null
    private var loaded = false
    private var buttonMask = 0
    private var declared: List<DeclaredOption> = emptyList()

    private data class DeclaredOption(val key: String, val default: String, val values: List<String>)

    override fun load(context: Context, request: LaunchRequest): Result<Unit> = runCatching {
        check(LibretroBridge.available) { "frontal natif absent" }
        val corePath = File(context.applicationInfo.nativeLibraryDir, "lib${spec.libName}_libretro.so")
        check(corePath.exists()) { "moteur ${spec.displayName} absent de l'APK" }

        val systemDir = prepareSystemDir(context, request.bios)
        val rom: File
        val saveDir: File
        if (platform == Platform.RPGM) {
            // mkxp-z range ses sauvegardes dans <dossier>/mkxp-z/Saves/<titre> : un dossier par profil
            saveDir = File(request.saveFile.parentFile, request.saveFile.nameWithoutExtension).apply { mkdirs() }
            rom = RpgMakerFiles.prepare(context, request.rom)
        } else {
            saveDir = request.saveFile.parentFile!!.apply { mkdirs() }
            rom = copyRom(context, request.rom, request.saveFile)
        }

        synchronized(LibretroBridge.lock) {
            check(LibretroBridge.nativeInit(corePath.path, systemDir.path, saveDir.path)) { "impossible d'ouvrir ${spec.displayName}" }
            val sys = LibretroBridge.nativeSystemInfo()
            info = info.copy(name = sys[0].ifBlank { spec.displayName }, version = sys[1])
            declared = LibretroBridge.nativeOptions().mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3) null else DeclaredOption(parts[0], parts[1], parts[2].split('|').filter { it.isNotEmpty() })
            }
            Log.i(TAG, "${info.name} ${info.version} : ${declared.size} options")
            applyOptions(baseRules(request.bios))
            val av = LibretroBridge.nativeLoadGame(rom.path) ?: error("le moteur n'a pas pu ouvrir ce jeu")
            loadedFps = av[0]
            loaded = true
            saveFile = request.saveFile
            request.saveFile.takeIf { it.exists() }?.readBytes()?.let {
                LibretroBridge.nativeSetMemory(LibretroBridge.MEMORY_SAVE_RAM, it)
            }
        }
    }

    // ---- Réglages → options du cœur ----

    /**
     * Une règle : pour chaque option dont la clé correspond à [key], choisir la valeur qui correspond
     * à la première préférence possible (les préférences sont essayées dans l'ordre).
     */
    private class Rule(key: String, vararg preferences: String) {
        val key = Regex(key, RegexOption.IGNORE_CASE)
        val preferences = preferences.map { Regex(it, RegexOption.IGNORE_CASE) }
    }

    private fun applyOptions(rules: List<Rule>) {
        for (rule in rules) {
            for (opt in declared) {
                if (!rule.key.containsMatchIn(opt.key)) continue
                val v = rule.preferences.firstNotNullOfOrNull { pref -> opt.values.firstOrNull { pref.matches(it) } } ?: continue
                LibretroBridge.nativeSetOption(opt.key, v)
            }
        }
    }

    /** Options fixées au démarrage : BIOS, rendu logiciel, écrans NDS l'un au-dessus de l'autre… */
    private fun baseRules(bios: BiosChoice): List<Rule> {
        val custom = bios is BiosChoice.Custom
        return buildList {
            when (platform) {
                Platform.GBA, Platform.GBC -> {
                    add(Rule("^mgba_use_bios$", if (custom) "on" else "off"))
                    add(Rule("^mgba_skip_bios$", "off"))
                    add(Rule("sgb_borders$", "off", "disabled"))
                }
                Platform.NDS -> {
                    add(Rule("render(er|_mode)$", "software"))
                    add(Rule("opengl_renderer$", "disabled", "off"))
                    add(Rule("screen_layout1?$", "top.?bottom", "top/bottom"))
                    add(Rule("number_of_screen_layouts$", "1"))
                    add(Rule("hybrid", "off", "disabled", "none"))
                    add(Rule("screen_gap$", "0"))
                    add(Rule("console_mode$", "ds"))
                    add(Rule("touch_mode$", "pointer", "touch", "auto"))
                    add(Rule("boot_(directly|mode)$", "direct", "enabled", "on"))
                    add(Rule("sysfile_mode$", if (custom) "native" else "built.?in"))
                    add(Rule("use_external_bios$", if (custom) "enabled" else "disabled", if (custom) "on" else "off"))
                    add(Rule("jit_enable$", "enabled", "on"))
                }
                Platform.N3DS -> {
                    // Azahar (3DS) : rendu OpenGL ES 3.x natif 1×, écrans empilés (400 × 480)
                    add(Rule("^citra_graphics_api$", "opengl", "gles", "open.*"))
                    add(Rule("^citra_layout_option$", "default top-bottom", "top-bottom"))
                    add(Rule("^citra_resolution_factor$", "^1x"))
                    add(Rule("^citra_use_cpu_jit$", "enabled", "on"))
                    add(Rule("^citra_use_hw_shader$", "enabled", "on"))
                    add(Rule("^citra_use_shader_jit$", "enabled", "on"))
                    add(Rule("^citra_use_disk_shader_cache$", "enabled", "on"))
                    add(Rule("^citra_use_libretro_save_path$", "enabled", "on"))
                    add(Rule("^citra_enable_touch_touchscreen$", "enabled", "on"))
                    add(Rule("^citra_enable_mouse_touchscreen$", "enabled", "on"))
                    add(Rule("^citra_swap_screen$", "disabled", "off"))
                }
                Platform.RPGM -> {
                    add(Rule("frame_?skip$", "disabled", "off", "0"))
                    add(Rule("rgss_version$", "inherit", "auto"))
                }
            }
        }
    }

    override fun applySettings(settings: EffectiveSettings) {
        if (!loaded) return
        val c = settings.console
        val rules = buildList {
            when (platform) {
                Platform.GBA, Platform.GBC -> {
                    // mGBA : "Auto" ; SameBoy : "emulate hardware"
                    val on = arrayOf("auto", "emulate hardware", "accurate", "on", "enabled")
                    val off = arrayOf("off", "disabled")
                    add(Rule("color_correction(_mode)?$", *if (c.colorCorrection) on else off))
                    add(Rule("interframe_blending$|mix_frames$", *if (c.frameBlending) arrayOf("mix_smart", "mix", "accurate", "enabled", "on") else off))
                }
                Platform.NDS -> add(Rule("language$", *c.ndsLanguage.coreValues))
                Platform.N3DS -> {
                    add(Rule("^citra_language_value$", *c.ndsLanguage.coreValues))
                }
                Platform.RPGM -> Unit
            }
        }
        synchronized(LibretroBridge.lock) { applyOptions(rules) }
    }

    // ---- Boucle ----

    override fun runFrame(frame: FrameBuffer) = runFrame(frame, copy = true)

    /** [copy] = false pendant l'avance rapide pour ne pas copier des images jamais affichées. */
    fun runFrame(frame: FrameBuffer, copy: Boolean) {
        synchronized(LibretroBridge.lock) {
            if (loaded) LibretroBridge.nativeRunFrame(frame.pixels, frame.width, frame.height, copy)
        }
    }

    override fun runFrameNoCopy(frame: FrameBuffer) = runFrame(frame, copy = false)

    override fun drainAudio(): ShortArray? = synchronized(LibretroBridge.lock) {
        if (loaded) LibretroBridge.nativeDrainAudio() else null
    }

    override fun setButton(button: EmuButton, pressed: Boolean) {
        val bit = 1 shl button.retroId
        buttonMask = if (pressed) buttonMask or bit else buttonMask and bit.inv()
        LibretroBridge.nativeSetButtons(buttonMask)
    }

    /** (x, y) en pixels dans l'image complète produite par le cœur (NDS : 256 × 384, 3DS : 400 × 480). */
    override fun touch(x: Int, y: Int, pressed: Boolean) {
        if (!platform.isDualScreen) return
        LibretroBridge.nativeSetTouch(x, y, pressed)
    }

    // ---- Sauvegardes ----

    override fun saveState(file: File): Boolean = runCatching {
        val data = synchronized(LibretroBridge.lock) { if (loaded) LibretroBridge.nativeSerialize() else null } ?: return false
        file.parentFile?.mkdirs()
        file.writeBytes(data)
        true
    }.getOrDefault(false)

    override fun loadState(file: File): Boolean = runCatching {
        if (!file.exists()) return false
        val data = file.readBytes()
        synchronized(LibretroBridge.lock) { loaded && LibretroBridge.nativeUnserialize(data) }
    }.getOrDefault(false)

    override fun flushSave() {
        val target = saveFile ?: return
        // Les cœurs qui gèrent eux-mêmes leurs sauvegardes (melonDS) ne renvoient rien ici.
        val data = synchronized(LibretroBridge.lock) { if (loaded) LibretroBridge.nativeGetMemory(LibretroBridge.MEMORY_SAVE_RAM) else null } ?: return
        runCatching {
            val tmp = File(target.path + ".tmp")
            tmp.writeBytes(data)
            tmp.renameTo(target)
        }
    }

    override fun reset() {
        synchronized(LibretroBridge.lock) { if (loaded) LibretroBridge.nativeReset() }
    }

    override fun release() {
        flushSave()
        synchronized(LibretroBridge.lock) {
            loaded = false
            LibretroBridge.nativeShutdown()
        }
    }

    // ---- Fichiers ----

    /** Dossier « système » du cœur : vide avec le BIOS intégré, sinon le BIOS du joueur sous le nom attendu. */
    private fun prepareSystemDir(context: Context, bios: BiosChoice): File {
        val dir = File(context.filesDir, "system/${platform.id}")
        dir.deleteRecursively()
        dir.mkdirs()
        if (bios is BiosChoice.Custom) {
            val size = bios.file.length()
            val names = when (platform) {
                Platform.GBA -> listOf("gba_bios.bin")
                Platform.GBC -> listOf(if (size <= 256) "dmg_boot.bin" else "cgb_boot.bin", if (size <= 256) "gb_bios.bin" else "gbc_bios.bin")
                Platform.NDS -> listOf(
                    when (size) {
                        4096L -> "bios9.bin"
                        16384L -> "bios7.bin"
                        else -> "firmware.bin"
                    },
                )
                Platform.N3DS, Platform.RPGM -> emptyList()
            }
            names.forEach { bios.file.copyTo(File(dir, it), overwrite = true) }
        }
        return dir
    }

    /**
     * Les moteurs lisent un vrai fichier : on copie le jeu dans le cache de l'appli, sous le nom de la
     * sauvegarde (« Jeu - Profil.ext ») pour que les cœurs qui écrivent eux-mêmes leur sauvegarde
     * (melonDS) produisent « Jeu - Profil.sav » à côté des autres. La copie est gardée d'une partie à l'autre.
     */
    private fun copyRom(context: Context, uri: Uri, saveFile: File): File {
        val dir = File(context.cacheDir, "roms").apply { mkdirs() }
        if (uri.scheme == "file") {
            val src = uri.path?.let(::File)?.takeIf { it.isFile } ?: error("jeu illisible")
            // 3DS (500 Mo – 4 Go) : Azahar lit le fichier sur place sans copie dans le cache
            if (platform == Platform.N3DS) return src
            val ext = src.extension.lowercase().ifBlank { platform.extensions.first() }
            val target = File(dir, "${saveFile.nameWithoutExtension}.$ext")
            val size = src.length()
            if (target.exists() && size > 0 && target.length() == size) return target
            dir.listFiles()?.forEach { it.delete() } // un seul jeu en cache à la fois
            src.inputStream().use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
            return target
        }
        val resolver = context.contentResolver
        val (name, size) = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst()) (it.getString(0) ?: "rom") to it.getLong(1) else null
        } ?: ("rom" to -1L)
        val ext = name.substringAfterLast('.', platform.extensions.first()).lowercase()
        val target = File(dir, "${saveFile.nameWithoutExtension}.$ext")
        if (target.exists() && size > 0 && target.length() == size) return target
        dir.listFiles()?.forEach { it.delete() } // un seul jeu en cache à la fois
        resolver.openInputStream(uri)?.use { input -> target.outputStream().use { input.copyTo(it, 1 shl 16) } }
            ?: error("jeu illisible")
        return target
    }

    private companion object {
        const val TAG = "ReBoyCore"
    }
}

/** Numéro du bouton dans la norme libretro (RETRO_DEVICE_ID_JOYPAD_*). */
private val EmuButton.retroId: Int
    get() = when (this) {
        EmuButton.B -> 0
        EmuButton.Y -> 1
        EmuButton.SELECT -> 2
        EmuButton.START -> 3
        EmuButton.UP -> 4
        EmuButton.DOWN -> 5
        EmuButton.LEFT -> 6
        EmuButton.RIGHT -> 7
        EmuButton.A -> 8
        EmuButton.X -> 9
        EmuButton.L -> 10
        EmuButton.R -> 11
    }
