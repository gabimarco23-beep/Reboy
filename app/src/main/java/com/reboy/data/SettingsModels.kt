package com.reboy.data

import com.reboy.core.EmuButton
import com.reboy.core.Platform
import org.json.JSONObject

enum class ScaleMode { FIT, STRETCH, INTEGER }
/** Rendu de l'image (shaders OpenGL de ReBoy). */
enum class VideoFilter { SHARP, SMOOTH, HQ, LCD, CRT }

/**
 * Langue (et donc région du système) de la NDS. [coreValues] = valeurs acceptées par les cœurs
 * melonDS, essayées dans l'ordre.
 */
enum class NdsLanguage(vararg val coreValues: String) {
    AUTO("auto", "default"),
    FRENCH("fr", "french", "français"),
    ENGLISH("en", "english"),
    SPANISH("es", "spanish", "español"),
    GERMAN("de", "german", "deutsch"),
    ITALIAN("it", "italian", "italiano"),
    JAPANESE("ja", "jp", "japanese"),
}
/** Disposition des deux écrans NDS. [LARGE_SMALL] = grand écran + petit écran à droite (façon DraStic). */
enum class NdsLayout { VERTICAL, SIDE_BY_SIDE, LARGE_SMALL, TOP_FOCUS, BOTTOM_FOCUS }
enum class StartInterface { SIMPLE, REBOY }
enum class BiosMode { BUILT_IN, CUSTOM }
enum class BackgroundStyle { CUBES, GRID, STARS, CUSTOM_IMAGE, NONE }

/** Réglages valables pour toute l'appli. */
data class GeneralSettings(
    val masterVolume: Int = 80,
    val muted: Boolean = false,
    val uiSounds: Boolean = true,
    val playInBackground: Boolean = false,
    val vibration: Boolean = true,
    val showFps: Boolean = false,
    val startInterface: StartInterface = StartInterface.SIMPLE,
    val background: BackgroundStyle = BackgroundStyle.CUBES,
    val customBackgroundUri: String? = null,
    val autoVirtualPad: Boolean = true,
    val autoSaveOnExit: Boolean = true,
    val activeProfileId: String = com.reboy.core.Profile.DEFAULT_ID,
    val onboardingDone: Boolean = false,
    /** Dernier PC du mode ReBoy Remote (voir RemoteTarget) ; null = mode Remote arrêté. */
    val remoteLast: String? = null,
    /** En mode Remote, le son sort du PC (le téléphone se tait). */
    val remoteAudioOnPc: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("masterVolume", masterVolume); put("muted", muted); put("uiSounds", uiSounds)
        put("playInBackground", playInBackground); put("vibration", vibration); put("showFps", showFps)
        put("startInterface", startInterface.name); put("background", background.name)
        put("customBackgroundUri", customBackgroundUri ?: JSONObject.NULL)
        put("autoVirtualPad", autoVirtualPad); put("autoSaveOnExit", autoSaveOnExit)
        put("activeProfileId", activeProfileId); put("onboardingDone", onboardingDone)
        put("remoteLast", remoteLast ?: JSONObject.NULL); put("remoteAudioOnPc", remoteAudioOnPc)
    }.toString()

    companion object {
        fun fromJson(json: String?): GeneralSettings {
            if (json.isNullOrBlank()) return GeneralSettings()
            val d = GeneralSettings()
            return runCatching {
                val o = JSONObject(json)
                GeneralSettings(
                    masterVolume = o.optInt("masterVolume", d.masterVolume),
                    muted = o.optBoolean("muted", d.muted),
                    uiSounds = o.optBoolean("uiSounds", d.uiSounds),
                    playInBackground = o.optBoolean("playInBackground", d.playInBackground),
                    vibration = o.optBoolean("vibration", d.vibration),
                    showFps = o.optBoolean("showFps", d.showFps),
                    startInterface = enumOr(o.optString("startInterface"), d.startInterface),
                    background = enumOr(o.optString("background"), d.background),
                    customBackgroundUri = o.optStringOrNull("customBackgroundUri"),
                    autoVirtualPad = o.optBoolean("autoVirtualPad", d.autoVirtualPad),
                    autoSaveOnExit = o.optBoolean("autoSaveOnExit", d.autoSaveOnExit),
                    activeProfileId = o.optString("activeProfileId", d.activeProfileId),
                    onboardingDone = o.optBoolean("onboardingDone", d.onboardingDone),
                    remoteLast = o.optStringOrNull("remoteLast"),
                    remoteAudioOnPc = o.optBoolean("remoteAudioOnPc", d.remoteAudioOnPc),
                )
            }.getOrDefault(d)
        }
    }
}

/**
 * Position personnalisée d'un groupe de boutons de la manette tactile : décalage (dp) par rapport à
 * sa place par défaut, et taille relative. Clé : « p:dpad », « l:actions »… (p = portrait, l = paysage).
 */
data class PadPlacement(val dx: Float = 0f, val dy: Float = 0f, val scale: Float = 1f)

/** Réglages propres à une console (GBA, GBC ou NDS). */
data class ConsoleSettings(
    val scale: ScaleMode = ScaleMode.FIT,
    val filter: VideoFilter = VideoFilter.SHARP,
    val colorCorrection: Boolean = true,
    /** Fusionne deux images successives : supprime le scintillement de certains jeux GBA / GBC. */
    val frameBlending: Boolean = false,
    val ndsLanguage: NdsLanguage = NdsLanguage.AUTO,
    val ndsLayout: NdsLayout = NdsLayout.VERTICAL,
    /** Disposition quand le téléphone est à l'horizontale. */
    val ndsLayoutLandscape: NdsLayout = NdsLayout.LARGE_SMALL,
    /** Inverse les écrans : l'écran du bas devient le grand. */
    val ndsSwapScreens: Boolean = false,
    /** En portrait : la manette tactile se pose par-dessus l'image au lieu de réserver sa place (image plus grande). */
    val padOverlay: Boolean = false,
    val fastForwardSpeed: Int = 3,
    val frameSkip: Int = 0,
    val volume: Int = 100,
    val biosMode: BiosMode = BiosMode.BUILT_IN,
    val customBiosName: String? = null,
    val keyMap: Map<EmuButton, Int> = defaultKeyMap(),
    val padOpacity: Int = 60,
    val padSize: Int = 100,
    val padLayout: Map<String, PadPlacement> = emptyMap(),
) {
    fun toJson(): String = JSONObject().apply {
        put("scale", scale.name); put("filter", filter.name); put("colorCorrection", colorCorrection)
        put("frameBlending", frameBlending); put("ndsLanguage", ndsLanguage.name)
        put("ndsLayout", ndsLayout.name); put("ndsLayoutLandscape", ndsLayoutLandscape.name)
        put("ndsSwapScreens", ndsSwapScreens); put("padOverlay", padOverlay); put("fastForwardSpeed", fastForwardSpeed); put("frameSkip", frameSkip)
        put("volume", volume); put("biosMode", biosMode.name)
        put("customBiosName", customBiosName ?: JSONObject.NULL)
        put("keyMap", keyMapToJson(keyMap)); put("padOpacity", padOpacity); put("padSize", padSize)
        put("padLayout", JSONObject().apply {
            padLayout.forEach { (k, v) -> put(k, org.json.JSONArray(listOf(v.dx.toDouble(), v.dy.toDouble(), v.scale.toDouble()))) }
        })
    }.toString()

    companion object {
        fun defaultKeyMap(): Map<EmuButton, Int> = EmuButton.entries.associateWith { it.defaultKeyCode }

        fun fromJson(json: String?): ConsoleSettings {
            if (json.isNullOrBlank()) return ConsoleSettings()
            val d = ConsoleSettings()
            return runCatching {
                val o = JSONObject(json)
                ConsoleSettings(
                    scale = enumOr(o.optString("scale"), d.scale),
                    filter = enumOr(o.optString("filter"), d.filter),
                    colorCorrection = o.optBoolean("colorCorrection", d.colorCorrection),
                    frameBlending = o.optBoolean("frameBlending", d.frameBlending),
                    ndsLanguage = enumOr(o.optString("ndsLanguage"), d.ndsLanguage),
                    ndsLayout = enumOr(o.optString("ndsLayout"), d.ndsLayout),
                    ndsLayoutLandscape = enumOr(o.optString("ndsLayoutLandscape"), d.ndsLayoutLandscape),
                    ndsSwapScreens = o.optBoolean("ndsSwapScreens", d.ndsSwapScreens),
                    padOverlay = o.optBoolean("padOverlay", d.padOverlay),
                    fastForwardSpeed = o.optInt("fastForwardSpeed", d.fastForwardSpeed),
                    frameSkip = o.optInt("frameSkip", d.frameSkip),
                    volume = o.optInt("volume", d.volume),
                    biosMode = enumOr(o.optString("biosMode"), d.biosMode),
                    customBiosName = o.optStringOrNull("customBiosName"),
                    keyMap = o.optJSONObject("keyMap")?.let(::keyMapFromJson) ?: d.keyMap,
                    padOpacity = o.optInt("padOpacity", d.padOpacity),
                    padSize = o.optInt("padSize", d.padSize),
                    padLayout = o.optJSONObject("padLayout")?.let { l ->
                        l.keys().asSequence().mapNotNull { k ->
                            val a = l.optJSONArray(k) ?: return@mapNotNull null
                            k to PadPlacement(a.optDouble(0, 0.0).toFloat(), a.optDouble(1, 0.0).toFloat(), a.optDouble(2, 1.0).toFloat())
                        }.toMap()
                    } ?: emptyMap(),
                )
            }.getOrDefault(d)
        }
    }
}

/** Réglages d'un jeu précis : une valeur nulle = « comme la console ». */
data class GameOverrides(
    val scale: ScaleMode? = null,
    val filter: VideoFilter? = null,
    val ndsLayout: NdsLayout? = null,
    val volume: Int? = null,
    val keyMap: Map<EmuButton, Int>? = null,
) {
    val isEmpty: Boolean get() = this == GameOverrides()

    fun toJson(): String = JSONObject().apply {
        scale?.let { put("scale", it.name) }
        filter?.let { put("filter", it.name) }
        ndsLayout?.let { put("ndsLayout", it.name) }
        volume?.let { put("volume", it) }
        keyMap?.let { put("keyMap", keyMapToJson(it)) }
    }.toString()

    companion object {
        fun fromJson(json: String?): GameOverrides {
            if (json.isNullOrBlank()) return GameOverrides()
            return runCatching {
                val o = JSONObject(json)
                GameOverrides(
                    scale = o.optStringOrNull("scale")?.let { enumOrNull<ScaleMode>(it) },
                    filter = o.optStringOrNull("filter")?.let { enumOrNull<VideoFilter>(it) },
                    ndsLayout = o.optStringOrNull("ndsLayout")?.let { enumOrNull<NdsLayout>(it) },
                    volume = if (o.has("volume")) o.getInt("volume") else null,
                    keyMap = o.optJSONObject("keyMap")?.let(::keyMapFromJson),
                )
            }.getOrDefault(GameOverrides())
        }
    }
}

/** Réglages réellement appliqués en jeu : général + console + jeu. */
data class EffectiveSettings(
    val platform: Platform,
    val general: GeneralSettings,
    val console: ConsoleSettings,
    val game: GameOverrides,
) {
    val scale get() = game.scale ?: console.scale
    val filter get() = game.filter ?: console.filter
    fun ndsLayout(portrait: Boolean) = game.ndsLayout ?: if (portrait) console.ndsLayout else console.ndsLayoutLandscape
    val keyMap get() = game.keyMap ?: console.keyMap

    /** Volume final de 0 à 1 (général × console × jeu). */
    val volume: Float
        get() = if (general.muted) 0f
        else general.masterVolume / 100f * console.volume / 100f * (game.volume ?: 100) / 100f
}

private fun keyMapToJson(map: Map<EmuButton, Int>) = JSONObject().apply {
    map.forEach { (button, code) -> put(button.name, code) }
}

private fun keyMapFromJson(o: JSONObject): Map<EmuButton, Int> {
    val result = ConsoleSettings.defaultKeyMap().toMutableMap()
    o.keys().forEach { key -> enumOrNull<EmuButton>(key)?.let { result[it] = o.getInt(key) } }
    return result
}

private fun JSONObject.optStringOrNull(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).ifBlank { null }

private inline fun <reified T : Enum<T>> enumOrNull(name: String): T? =
    enumValues<T>().firstOrNull { it.name == name }

private inline fun <reified T : Enum<T>> enumOr(name: String, default: T): T = enumOrNull<T>(name) ?: default
