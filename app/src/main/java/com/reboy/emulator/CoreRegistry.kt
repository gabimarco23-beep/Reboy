package com.reboy.emulator

import android.content.Context
import com.reboy.core.Platform
import java.io.File

/**
 * Annuaire des moteurs. Au démarrage, ReBoy regarde quels moteurs libretro sont présents dans
 * l'APK et choisit le meilleur pour chaque console. Si aucun n'est présent (compilation locale
 * sans scripts/fetch-cores.sh), [TestPatternCore] prend le relais pour que l'appli reste utilisable.
 */
object CoreRegistry {
    private val mgba = LibretroCoreSpec("mgba", "mGBA", "MPL-2.0", "https://github.com/libretro/mgba")

    /** Moteur des cartouches GBC à détecteur d'inclinaison. */
    val tiltEngine: LibretroCoreSpec get() = mgba

    /** Moteurs possibles par console, du préféré au moins préféré. */
    private val candidates = mapOf(
        Platform.GBA to listOf(
            mgba,
        ),
        Platform.GBC to listOf(
            LibretroCoreSpec("sameboy", "SameBoy", "MIT", "https://github.com/libretro/SameBoy"),
            mgba,
        ),
        Platform.NDS to listOf(
            LibretroCoreSpec("melondsds", "melonDS DS", "GPL-3.0", "https://github.com/JesseTG/melonds-ds"),
            LibretroCoreSpec("melonds", "melonDS", "GPL-3.0", "https://github.com/libretro/melonDS"),
        ),
        // Nintendo 3DS : Azahar (successeur maintenu de Citra, arm64-v8a)
        Platform.N3DS to listOf(
            LibretroCoreSpec("azahar", "Azahar", "GPL-2.0", "https://github.com/azahar-emu/azahar"),
        ),
        Platform.N64 to listOf(
            LibretroCoreSpec("mupen64plus_next_gles3", "Mupen64Plus-Next", "GPL-2.0", "https://github.com/libretro/mupen64plus-libretro-nx"),
        ),
        // Fan games RPG Maker XP / VX / VX Ace (Pokémon Essentials…), comme JoiPlay
        Platform.RPGM to listOf(
            LibretroCoreSpec("mkxp-z", "mkxp-z", "GPL-2.0", "https://github.com/mkxp-z/mkxp-z"),
        ),
    )

    private val engines = mutableMapOf<Platform, LibretroCoreSpec>()

    /** À appeler une fois dans Application.onCreate. */
    fun init(context: Context) {
        if (!LibretroBridge.available) return
        val libDir = File(context.applicationInfo.nativeLibraryDir)
        candidates.forEach { (platform, specs) ->
            specs.firstOrNull { File(libDir, "lib${it.libName}_libretro.so").exists() }?.let { engines[platform] = it }
        }
    }

    fun engineFor(platform: Platform): LibretroCoreSpec? = engines[platform]

    fun isRealEngineAvailable(platform: Platform) = engines.containsKey(platform)

    fun create(platform: Platform): EmulatorCore =
        engines[platform]?.let { LibretroCore(platform, it) } ?: TestPatternCore(platform)
}
