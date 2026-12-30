package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.BiosChoice
import com.reboy.data.EffectiveSettings
import com.reboy.data.GpuDriverManager
import com.reboy.data.MAX_N3DS_RESOLUTION
import com.reboy.data.N3dsGraphicsApi
import com.reboy.data.SaveManager
import java.io.File
import java.io.RandomAccessFile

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
        val systemDir = prepareSystemDir(context, request.bios)
        val rom: File
        val saveDir: File
        if (platform == Platform.RPGM) {
            // mkxp-z range ses sauvegardes dans <dossier>/mkxp-z/Saves/<titre> : un dossier par profil
            saveDir = request.saveDirOverride ?: File(request.saveFile.parentFile, request.saveFile.nameWithoutExtension).apply { mkdirs() }
            rom = RpgMakerFiles.prepare(context, request.rom)
        } else if (platform == Platform.N3DS) {
            // Azahar stocke ses sauvegardes dans <saveDir>/Azahar/sdmc/Nintendo 3DS/.../title/00040000/<id>/data/00000001/main
            saveDir = (request.saveDirOverride ?: request.saveFile.parentFile!!).apply { mkdirs() }
            rom = copyRom(context, request.rom, request.saveFile)
            hasTexturePacks = File(saveDir, "${SaveManager.N3DS_LOAD_REL}/textures").walkTopDown().any { it.isFile }
        } else {
            saveDir = (request.saveDirOverride ?: request.saveFile.parentFile!!).apply { mkdirs() }
            rom = copyRom(context, request.rom, request.saveFile)
        }

        var spec = spec
        if (platform == Platform.GBC && hasTiltCartridge(rom)) {
            // SameBoy ne lit pas l'accéléromètre du téléphone, mGBA oui
            CoreRegistry.tiltEngine.takeIf { coreFile(context, it).exists() }?.let { spec = it }
        }
        val corePath = coreFile(context, spec)
        check(corePath.exists()) { "moteur ${spec.displayName} absent de l'APK" }

        synchronized(LibretroBridge.lock) {
            LibretroBridge.nativeSetMotionAvailable(MotionSensors.hasAccelerometer(context), MotionSensors.hasGyroscope(context))
            val wantVulkan = platform == Platform.N3DS && request.settings?.n3dsGraphicsApi == N3dsGraphicsApi.VULKAN
            val driver = if (wantVulkan) GpuDriverManager.find(context, request.settings?.console?.n3dsCustomDriverId) else null
            LibretroBridge.nativeSetGpuDriver(
                hookDir = context.applicationInfo.nativeLibraryDir,
                driverDir = driver?.dir?.absolutePath.orEmpty(),
                driverLib = driver?.libraryName.orEmpty(),
                preferVulkan = wantVulkan,
            )
            LibretroBridge.nativeSetDirect(platform == Platform.N3DS && request.settings?.console?.n3dsDirectDisplay != false)
            check(LibretroBridge.nativeInit(corePath.path, systemDir.path, saveDir.path)) { "impossible d'ouvrir ${spec.displayName}" }
            val sys = LibretroBridge.nativeSystemInfo()
            info = info.copy(license = spec.license, name = sys[0].ifBlank { spec.displayName }, version = sys[1])
            declared = LibretroBridge.nativeOptions().mapNotNull { line ->
                val parts = line.split('\t')
                if (parts.size < 3) null else DeclaredOption(parts[0], parts[1], parts[2].split('|').filter { it.isNotEmpty() })
            }
            Log.i(TAG, "${info.name} ${info.version} : ${declared.size} options (Vulkan=${wantVulkan}, pilote=${driver?.label ?: "système"})")
            applyOptions(baseRules(request.bios, request.settings))
            val av = LibretroBridge.nativeLoadGame(rom.path) ?: error("le moteur n'a pas pu ouvrir ce jeu")
            val activeGpu = LibretroBridge.nativeActiveGpu()
            if (activeGpu.isNotBlank()) Log.i(TAG, "GPU Vulkan actif : $activeGpu")
            loadedFps = av[0]
            loaded = true
            saveFile = request.saveFile
            if (platform != Platform.N3DS) {
                request.saveFile.takeIf { it.exists() }?.readBytes()?.let {
                    LibretroBridge.nativeSetMemory(LibretroBridge.MEMORY_SAVE_RAM, it)
                }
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
                if (platform == Platform.N3DS) Log.i(TAG, "  ${opt.key} = $v")
                LibretroBridge.nativeSetOption(opt.key, v)
            }
        }
    }

    private fun flag(on: Boolean): String = if (on) "enabled" else "disabled"

    private fun motionSensitivityValue(percent: Int): String = when (percent) {
        10 -> "0.1"
        25 -> "0.25"
        50 -> "0.5"
        75 -> "0.75"
        125 -> "1.25"
        150 -> "1.5"
        200 -> "2.0"
        else -> "1.0"
    }

    private var hasTexturePacks = false

    private fun n3dsRules(settings: EffectiveSettings?, liveOnly: Boolean): List<Rule> {
        val c = settings?.console
        return buildList {
            if (!liveOnly) {
                val api = settings?.n3dsGraphicsApi?.coreValue ?: "OpenGL"
                add(Rule("^citra_graphics_api$", Regex.escape(api), "opengl", "gles", "open.*"))
                add(Rule("^citra_layout_option$", "^default$", "default top-bottom", "top-bottom"))
                add(Rule("^citra_swap_screen$", "^top$", "disabled", "off"))
                add(Rule("^citra_use_libretro_save_path$", "^LibRetro Default$", "enabled", "on"))
                add(Rule("^citra_enable_touch_touchscreen$", "enabled", "on"))
                add(Rule("^citra_enable_mouse_touchscreen$", "enabled", "on"))
                add(Rule("^citra_use_cpu_jit$", flag(c?.n3dsCpuJit ?: true)))
                add(Rule("^citra_use_fastinterp$", flag(c?.n3dsFastInterp ?: true)))
                add(Rule("^citra_is_new_3ds$", if (c?.n3dsNew3ds != false) "^New 3DS$" else "^Old 3DS$"))
                add(Rule("^citra_use_hw_shader$", flag(c?.n3dsHwShader ?: true)))
                add(Rule("^citra_use_shader_jit$", flag(c?.n3dsShaderJit ?: true)))
                add(Rule("^citra_use_disk_shader_cache$", flag(c?.n3dsDiskShaderCache ?: true)))
                add(Rule("^citra_use_virtual_sd$", flag(c?.n3dsVirtualSd ?: true)))
                add(Rule("^citra_audio_emulation$", Regex.escape(c?.n3dsAudioEmulation?.coreValue ?: "hle"), "hle"))
            }
            val res = (settings?.n3dsResolutionFactor ?: 1).coerceIn(1, MAX_N3DS_RESOLUTION)
            add(Rule("^citra_resolution_factor$", "^$res$", "^${res}x"))
            add(Rule("^citra_shaders_accurate_mul$", flag(c?.n3dsAccurateMul ?: true)))
            val texFilter = c?.n3dsTextureFilter?.coreValue ?: "none"
            add(Rule("^citra_texture_filter$", Regex.escape(texFilter), if (texFilter == "xBRZ") "xBRZ.*" else Regex.escape(texFilter), "none"))
            add(Rule("^citra_texture_sampling$", Regex.escape(c?.n3dsTextureSampling?.coreValue ?: "GameControlled"), "GameControlled"))
            // Sans aucun pack, le moteur chercherait chaque texture pour rien
            add(Rule("^citra_custom_textures$", flag(hasTexturePacks && c?.n3dsCustomTextures == true)))
            add(Rule("^citra_dump_textures$", flag(c?.n3dsDumpTextures ?: false)))
            add(Rule("^citra_render_3d$", Regex.escape(c?.n3dsRender3d?.coreValue ?: "off"), "off"))
            val depth = ((c?.n3dsFactor3d ?: 0).coerceIn(0, 100) / 10) * 10
            add(Rule("^citra_factor_3d$", "^$depth$"))
            val clock = ((settings?.n3dsCpuClock ?: 100).coerceIn(25, 400) / 25) * 25
            add(Rule("^citra_cpu_clock_percentage$", "^$clock$"))
            add(Rule("^citra_region_value$", Regex.escape(c?.n3dsRegion?.coreValue ?: "Auto"), "Auto"))
            if (c != null) add(Rule("^citra_language_value$", *c.ndsLanguage.coreValues))
            add(Rule("^citra_analog_function$", Regex.escape(c?.n3dsRightAnalog?.coreValue ?: "c_stick_and_touchscreen")))
            val deadzone = ((c?.n3dsAnalogDeadzone ?: 15).coerceIn(0, 35) / 5) * 5
            add(Rule("^citra_analog_deadzone$", "^$deadzone$"))
            add(Rule("^citra_enable_motion$", flag(c?.n3dsMotion ?: true)))
            add(Rule("^citra_motion_sensitivity$", Regex.escape(motionSensitivityValue(c?.n3dsMotionSensitivity ?: 100))))
        }
    }

    /** Options fixées au démarrage : BIOS, rendu logiciel, écrans NDS l'un au-dessus de l'autre… */
    private fun baseRules(bios: BiosChoice, settings: EffectiveSettings?): List<Rule> {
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
                Platform.N3DS -> addAll(n3dsRules(settings, liveOnly = false))
                Platform.N64 -> {
                    val n = settings?.resolutionFactor ?: 1
                    add(Rule("-rdp-plugin$", "gliden64"))
                    add(Rule("-43screensize$", "${320 * n}x${240 * n}"))
                    add(Rule("-aspect$", "4:3"))
                    add(Rule("-cpucore$", "dynamic_recompiler"))
                    // Les boutons C ont chacun leur numéro : voir n64Id
                    add(Rule("-alt-map$", "True"))
                    // Avec son propre fil, le moteur dessinerait hors du contexte OpenGL de ReBoy
                    add(Rule("-ThreadedRenderer$", "False"))
                    add(Rule("-pak1$", "memory"))
                }
                Platform.RPGM -> {
                    add(Rule("frame_?skip$", "disabled", "off", "0"))
                    add(Rule("rgss_version$", "inherit", "auto"))
                }
                Platform.WIIU -> Unit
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
                Platform.N3DS -> addAll(n3dsRules(settings, liveOnly = true))
                Platform.N64, Platform.RPGM, Platform.WIIU -> Unit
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

    override val canRunDirect: Boolean get() = loaded && LibretroBridge.nativeDirectReady()

    override fun runFrameDirect(): Boolean = synchronized(LibretroBridge.lock) { loaded && LibretroBridge.nativeRunDirect() != 0L }

    override fun readDirect(frame: FrameBuffer): Boolean = synchronized(LibretroBridge.lock) {
        val size = if (loaded) LibretroBridge.nativeDirectSize() else 0L
        if (size == 0L) return false
        frame.resize((size ushr 32).toInt(), size.toInt())
        LibretroBridge.nativeDirectRead(frame.pixels)
    }

    override fun drainAudio(): ShortArray? = synchronized(LibretroBridge.lock) {
        if (loaded) LibretroBridge.nativeDrainAudio() else null
    }

    override fun setButton(button: EmuButton, pressed: Boolean) {
        val bit = 1 shl ((if (platform == Platform.N64) button.n64Id else button.retroId) ?: return)
        buttonMask = if (pressed) buttonMask or bit else buttonMask and bit.inv()
        LibretroBridge.nativeSetButtons(buttonMask)
    }

    override fun setAnalog(x: Float, y: Float) {
        if (platform != Platform.N3DS && platform != Platform.N64) return
        val ix = (x.coerceIn(-1f, 1f) * 32767f).toInt()
        val iy = (y.coerceIn(-1f, 1f) * 32767f).toInt()
        LibretroBridge.nativeSetAnalog(ix, iy)
    }

    override fun setRightStick(x: Float, y: Float) {
        if (platform != Platform.N3DS && platform != Platform.N64) return
        LibretroBridge.nativeSetRightAnalog((x.coerceIn(-1f, 1f) * 32767f).toInt(), (y.coerceIn(-1f, 1f) * 32767f).toInt())
    }

    override fun takeMotionUse(): Boolean = loaded && LibretroBridge.nativeTakeMotionUse()

    override fun setAccelerometer(x: Float, y: Float, z: Float) = LibretroBridge.nativeSetAccelerometer(x, y, z)

    override fun setGyroscope(x: Float, y: Float, z: Float) = LibretroBridge.nativeSetGyroscope(x, y, z)

    /** (x, y) en pixels dans l'image complète produite par le cœur (NDS : 256 × 384, 3DS : 400 × 480). */
    override fun touch(x: Int, y: Int, pressed: Boolean) {
        if (!platform.isDualScreen) return
        LibretroBridge.nativeSetTouch(x, y, pressed)
    }

    override fun sendKey(retroKey: Int, unicode: Int, down: Boolean) {
        if (!loaded) return
        val mods = if (unicode in 'A'.code..'Z'.code) 0x0001 /* RETROKMOD_SHIFT */ else 0
        LibretroBridge.nativeSendKey(retroKey, unicode, mods, down)
    }

    override fun typeText(text: String) {
        if (!loaded || text.isEmpty()) return
        text.forEach { ch ->
            val (retroKey, needShift) = mapCharToRetro(ch)
            if (retroKey == 0) return@forEach
            val code = if (ch == '\n' || ch == '\r') 13 else ch.code
            if (needShift) {
                LibretroBridge.nativeSendKey(RETROK_LSHIFT, 0, 0x0001, true)
                Thread.sleep(20)
            }
            LibretroBridge.nativeSendKey(retroKey, code, if (needShift) 0x0001 else 0, true)
            Thread.sleep(55)
            LibretroBridge.nativeSendKey(retroKey, code, if (needShift) 0x0001 else 0, false)
            if (needShift) {
                Thread.sleep(15)
                LibretroBridge.nativeSendKey(RETROK_LSHIFT, 0, 0, false)
            }
            Thread.sleep(55)
        }
    }

    private fun mapCharToRetro(ch: Char): Pair<Int, Boolean> = when {
        ch == '\n' || ch == '\r' -> 13 to false
        ch == '\b' -> 8 to false
        ch == ' ' -> 32 to false
        ch in 'a'..'z' -> ch.code to false
        ch in 'A'..'Z' -> ch.lowercaseChar().code to true
        ch in '0'..'9' -> ch.code to false
        ch == '-' -> 45 to false
        ch == '_' -> 45 to true
        ch == '\'' -> 39 to false
        ch == '"' -> 39 to true
        ch == ',' -> 44 to false
        ch == '.' -> 46 to false
        else -> 0 to false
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

    private fun coreFile(context: Context, spec: LibretroCoreSpec) =
        File(context.applicationInfo.nativeLibraryDir, "lib${spec.libName}_libretro.so")

    /** Cartouche GBC à détecteur d'inclinaison (puce MBC7 : Kirby Tilt 'n' Tumble). */
    private fun hasTiltCartridge(rom: File): Boolean = runCatching {
        RandomAccessFile(rom, "r").use { it.seek(0x147); it.read() == 0x22 }
    }.getOrDefault(false)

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
                Platform.N3DS, Platform.N64, Platform.RPGM, Platform.WIIU -> emptyList()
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
        const val RETROK_LSHIFT = 304
    }
}

/** Numéro du bouton dans la norme libretro (RETRO_DEVICE_ID_JOYPAD_*). */
private val EmuButton.retroId: Int?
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
        EmuButton.ZL -> 12
        EmuButton.ZR -> 13
        EmuButton.L3 -> 14
        EmuButton.R3 -> 15
        EmuButton.C_UP, EmuButton.C_DOWN, EmuButton.C_LEFT, EmuButton.C_RIGHT -> null
    }

/** Où Mupen64Plus-Next lit chaque bouton de la N64 (option « alt-map »). Mêmes numéros que N64_CORE dans input.rs. */
private val EmuButton.n64Id: Int?
    get() = when (this) {
        EmuButton.A -> 0
        EmuButton.B -> 1
        EmuButton.L -> 2
        EmuButton.START -> 3
        EmuButton.UP -> 4
        EmuButton.DOWN -> 5
        EmuButton.LEFT -> 6
        EmuButton.RIGHT -> 7
        EmuButton.C_DOWN -> 8
        EmuButton.C_UP -> 9
        EmuButton.C_LEFT -> 10
        EmuButton.C_RIGHT -> 11
        EmuButton.ZL -> 12
        EmuButton.R -> 13
        else -> null
    }
