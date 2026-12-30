package com.reboy.data

import com.reboy.core.EmuButton
import com.reboy.core.Platform
import org.json.JSONObject

enum class ScaleMode { FIT, STRETCH, INTEGER }
/** Rendu de l'image (shaders OpenGL de ReBoy). */
enum class VideoFilter { SHARP, SMOOTH, ANIME4K, HQ, LCD, CRT }

/** Force du petit choc à l'appui sur une touche tactile. */
enum class VibrationStrength { LIGHT, MEDIUM, STRONG }

/** Habillage visuel des boutons tactiles (manette virtuelle). */
enum class PadSkin { AZAHAR, GLASS, CLASSIC_RETRO, NEON, MINIMAL }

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

/** Au-delà de 6× (2400 × 2880), aucun écran de téléphone ne montre la différence. */
const val MAX_N3DS_RESOLUTION = 6

/** API graphique Azahar (3DS). Vulkan prend en charge les pilotes Mesa Turnip via libadrenotools. */
enum class N3dsGraphicsApi(val coreValue: String) {
    OPENGL("OpenGL"),
    VULKAN("Vulkan"),
    SOFTWARE("Software"),
}
enum class N3dsTextureFilter(val coreValue: String) {
    NONE("none"),
    ANIME4K("Anime4K"),
    BICUBIC("Bicubic"),
    SCALE_FORCE("ScaleForce"),
    XBRZ("xBRZ"),
    MMPX("MMPX"),
}
enum class N3dsTextureSampling(val coreValue: String) {
    GAME_CONTROLLED("GameControlled"),
    NEAREST("NearestNeighbor"),
    LINEAR("Linear"),
}
enum class N3dsAudioEmulation(val coreValue: String) {
    HLE("hle"),
    LLE("lle"),
    LLE_MULTITHREAD("lle_multithread"),
}
enum class N3dsRegion(val coreValue: String) {
    AUTO("Auto"),
    EUROPE("Europe"),
    USA("USA"),
    JAPAN("Japan"),
    AUSTRALIA("Australia"),
    CHINA("China"),
    KOREA("Korea"),
    TAIWAN("Taiwan"),
}
enum class N3dsStereoMode(val coreValue: String) {
    OFF("off"),
    SIDE_BY_SIDE("side-by-side"),
    SIDE_BY_SIDE_FULL("side-by-side-full"),
    ANAGLYPH("anaglyph"),
    INTERLACED("interlaced"),
    REVERSE_INTERLACED("reverse-interlaced"),
    CARDBOARD("cardboard"),
}
enum class N3dsRightAnalog(val coreValue: String) {
    C_STICK_AND_TOUCH("c_stick_and_touchscreen"),
    C_STICK("c_stick"),
    TOUCH("touchscreen_pointer"),
}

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
    val vibrationStrength: VibrationStrength = VibrationStrength.MEDIUM,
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
    /** Mode ReboyRemote : tout le jeu du PC s'affiche ici, avec le son (sinon le PC le montre). */
    val padPlayHere: Boolean = true,
) {
    fun toJson(): String = JSONObject().apply {
        put("masterVolume", masterVolume); put("muted", muted); put("uiSounds", uiSounds)
        put("playInBackground", playInBackground); put("vibration", vibration); put("vibrationStrength", vibrationStrength.name); put("showFps", showFps)
        put("startInterface", startInterface.name); put("background", background.name)
        put("customBackgroundUri", customBackgroundUri ?: JSONObject.NULL)
        put("autoVirtualPad", autoVirtualPad); put("autoSaveOnExit", autoSaveOnExit)
        put("activeProfileId", activeProfileId); put("onboardingDone", onboardingDone)
        put("remoteLast", remoteLast ?: JSONObject.NULL); put("remoteAudioOnPc", remoteAudioOnPc)
        put("padPlayHere", padPlayHere)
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
                    vibrationStrength = enumOr(o.optString("vibrationStrength"), d.vibrationStrength),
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
                    padPlayHere = o.optBoolean("padPlayHere", d.padPlayHere),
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

private fun padLayoutToJson(layout: Map<String, PadPlacement>) = JSONObject().apply {
    layout.forEach { (k, v) -> put(k, org.json.JSONArray(listOf(v.dx.toDouble(), v.dy.toDouble(), v.scale.toDouble()))) }
}

private fun padLayoutFromJson(l: JSONObject?): Map<String, PadPlacement> =
    l?.keys()?.asSequence()?.mapNotNull { k ->
        val a = l.optJSONArray(k) ?: return@mapNotNull null
        k to PadPlacement(a.optDouble(0, 0.0).toFloat(), a.optDouble(1, 0.0).toFloat(), a.optDouble(2, 1.0).toFloat())
    }?.toMap().orEmpty()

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
    /** Vitesse du jeu en %, son compris ; à part de l'avance rapide. */
    val gameSpeed: Int = 100,
    val frameSkip: Int = 0,
    val volume: Int = 100,
    val biosMode: BiosMode = BiosMode.BUILT_IN,
    val customBiosName: String? = null,
    val keyMap: Map<EmuButton, Int> = defaultKeyMap(),
    val padOpacity: Int = 60,
    val padSize: Int = 100,
    val padSkin: PadSkin = PadSkin.AZAHAR,
    val padLayout: Map<String, PadPlacement> = emptyMap(),
    /** Disposition du mode ReboyRemote, où l'écran du bas prend le milieu. */
    val remotePadLayout: Map<String, PadPlacement> = emptyMap(),
    /** N64 : la 3D est calculée en n fois 320 × 240. */
    val n64ResolutionFactor: Int = 2,
    // ---- Nintendo 3DS (Azahar) ----
    val n3dsGraphicsApi: N3dsGraphicsApi = N3dsGraphicsApi.OPENGL,
    /** Identifiant du pilote Turnip importé (null = pilote Vulkan système Android). */
    val n3dsCustomDriverId: String? = null,
    val n3dsResolutionFactor: Int = 1,
    /** L'image va droit à l'écran sans repasser par le processeur ; à couper si l'image s'affiche mal. */
    val n3dsDirectDisplay: Boolean = true,
    val n3dsHwShader: Boolean = true,
    val n3dsShaderJit: Boolean = true,
    val n3dsAccurateMul: Boolean = false,
    val n3dsDiskShaderCache: Boolean = true,
    val n3dsTextureFilter: N3dsTextureFilter = N3dsTextureFilter.NONE,
    val n3dsTextureSampling: N3dsTextureSampling = N3dsTextureSampling.GAME_CONTROLLED,
    val n3dsCustomTextures: Boolean = false,
    val n3dsDumpTextures: Boolean = false,
    val n3dsRender3d: N3dsStereoMode = N3dsStereoMode.OFF,
    val n3dsFactor3d: Int = 0,
    val n3dsCpuJit: Boolean = true,
    val n3dsFastInterp: Boolean = true,
    val n3dsCpuClock: Int = 100,
    val n3dsNew3ds: Boolean = true,
    val n3dsRegion: N3dsRegion = N3dsRegion.AUTO,
    val n3dsVirtualSd: Boolean = true,
    val n3dsAudioEmulation: N3dsAudioEmulation = N3dsAudioEmulation.HLE,
    val n3dsRightAnalog: N3dsRightAnalog = N3dsRightAnalog.C_STICK,
    val n3dsAnalogDeadzone: Int = 15,
    val n3dsMotion: Boolean = true,
    val n3dsMotionSensitivity: Int = 100,
) {
    fun toJson(): String = JSONObject().apply {
        put("scale", scale.name); put("filter", filter.name); put("colorCorrection", colorCorrection)
        put("frameBlending", frameBlending); put("ndsLanguage", ndsLanguage.name)
        put("ndsLayout", ndsLayout.name); put("ndsLayoutLandscape", ndsLayoutLandscape.name)
        put("ndsSwapScreens", ndsSwapScreens); put("padOverlay", padOverlay); put("fastForwardSpeed", fastForwardSpeed); put("gameSpeed", gameSpeed); put("frameSkip", frameSkip)
        put("volume", volume); put("biosMode", biosMode.name)
        put("customBiosName", customBiosName ?: JSONObject.NULL)
        put("keyMap", keyMapToJson(keyMap)); put("padOpacity", padOpacity); put("padSize", padSize); put("padSkin", padSkin.name); put("azaharPad", true)
        put("padLayout", padLayoutToJson(padLayout)); put("remotePadLayout", padLayoutToJson(remotePadLayout))
        put("n64ResolutionFactor", n64ResolutionFactor)
        put("n3dsGraphicsApi", n3dsGraphicsApi.name)
        put("n3dsCustomDriverId", n3dsCustomDriverId ?: JSONObject.NULL)
        put("n3dsResolutionFactor", n3dsResolutionFactor)
        put("n3dsDirectDisplay", n3dsDirectDisplay)
        put("n3dsHwShader", n3dsHwShader)
        put("n3dsShaderJit", n3dsShaderJit)
        put("n3dsAccurateMul", n3dsAccurateMul)
        put("n3dsDiskShaderCache", n3dsDiskShaderCache)
        put("n3dsTextureFilter", n3dsTextureFilter.name)
        put("n3dsTextureSampling", n3dsTextureSampling.name)
        put("n3dsCustomTextures", n3dsCustomTextures)
        put("n3dsDumpTextures", n3dsDumpTextures)
        put("n3dsRender3d", n3dsRender3d.name)
        put("n3dsFactor3d", n3dsFactor3d)
        put("n3dsCpuJit", n3dsCpuJit)
        put("n3dsFastInterp", n3dsFastInterp)
        put("n3dsCpuClock", n3dsCpuClock)
        put("n3dsNew3ds", n3dsNew3ds)
        put("n3dsRegion", n3dsRegion.name)
        put("n3dsVirtualSd", n3dsVirtualSd)
        put("n3dsAudioEmulation", n3dsAudioEmulation.name)
        // « n3dsRightAnalog » avant que le stick C existe : son ancienne valeur ferait apparaître un curseur tactile
        put("n3dsCStick", n3dsRightAnalog.name)
        put("n3dsAnalogDeadzone", n3dsAnalogDeadzone)
        put("n3dsMotion", n3dsMotion)
        put("n3dsMotionSensitivity", n3dsMotionSensitivity)
    }.toString()

    companion object {
        fun defaultKeyMap(): Map<EmuButton, Int> = EmuButton.entries.associateWith { it.defaultKeyCode }

        /** 3DS : la manette passe une fois à l'habillage Azahar redessiné ; le joueur peut ensuite en changer. */
        fun fromJson(json: String?, platform: Platform): ConsoleSettings {
            val s = fromJson(json)
            val seen = json.isNullOrBlank() || json.contains("\"azaharPad\"")
            return if (platform == Platform.N3DS && !seen) s.copy(padSkin = PadSkin.AZAHAR) else s
        }

        private fun fromJson(json: String?): ConsoleSettings {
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
                    gameSpeed = o.optInt("gameSpeed", d.gameSpeed).coerceIn(50, 200),
                    frameSkip = o.optInt("frameSkip", d.frameSkip),
                    volume = o.optInt("volume", d.volume),
                    biosMode = enumOr(o.optString("biosMode"), d.biosMode),
                    customBiosName = o.optStringOrNull("customBiosName"),
                    keyMap = o.optJSONObject("keyMap")?.let(::keyMapFromJson) ?: d.keyMap,
                    padOpacity = o.optInt("padOpacity", d.padOpacity),
                    padSize = o.optInt("padSize", d.padSize),
                    padSkin = enumOr(o.optString("padSkin"), d.padSkin),
                    padLayout = padLayoutFromJson(o.optJSONObject("padLayout")),
                    remotePadLayout = padLayoutFromJson(o.optJSONObject("remotePadLayout")),
                    n64ResolutionFactor = o.optInt("n64ResolutionFactor", d.n64ResolutionFactor).coerceIn(1, 4),
                    n3dsGraphicsApi = enumOr(o.optString("n3dsGraphicsApi"), d.n3dsGraphicsApi),
                    n3dsCustomDriverId = o.optStringOrNull("n3dsCustomDriverId"),
                    n3dsResolutionFactor = o.optInt("n3dsResolutionFactor", d.n3dsResolutionFactor).coerceIn(1, MAX_N3DS_RESOLUTION),
                    n3dsDirectDisplay = o.optBoolean("n3dsDirectDisplay", d.n3dsDirectDisplay),
                    n3dsHwShader = o.optBoolean("n3dsHwShader", d.n3dsHwShader),
                    n3dsShaderJit = o.optBoolean("n3dsShaderJit", d.n3dsShaderJit),
                    n3dsAccurateMul = o.optBoolean("n3dsAccurateMul", d.n3dsAccurateMul),
                    n3dsDiskShaderCache = o.optBoolean("n3dsDiskShaderCache", d.n3dsDiskShaderCache),
                    n3dsTextureFilter = enumOr(o.optString("n3dsTextureFilter"), d.n3dsTextureFilter),
                    n3dsTextureSampling = enumOr(o.optString("n3dsTextureSampling"), d.n3dsTextureSampling),
                    n3dsCustomTextures = o.optBoolean("n3dsCustomTextures", d.n3dsCustomTextures),
                    n3dsDumpTextures = o.optBoolean("n3dsDumpTextures", d.n3dsDumpTextures),
                    n3dsRender3d = enumOr(o.optString("n3dsRender3d"), d.n3dsRender3d),
                    n3dsFactor3d = o.optInt("n3dsFactor3d", d.n3dsFactor3d).coerceIn(0, 100),
                    n3dsCpuJit = o.optBoolean("n3dsCpuJit", d.n3dsCpuJit),
                    n3dsFastInterp = o.optBoolean("n3dsFastInterp", d.n3dsFastInterp),
                    n3dsCpuClock = o.optInt("n3dsCpuClock", d.n3dsCpuClock).coerceIn(25, 400),
                    n3dsNew3ds = o.optBoolean("n3dsNew3ds", d.n3dsNew3ds),
                    n3dsRegion = enumOr(o.optString("n3dsRegion"), d.n3dsRegion),
                    n3dsVirtualSd = o.optBoolean("n3dsVirtualSd", d.n3dsVirtualSd),
                    n3dsAudioEmulation = enumOr(o.optString("n3dsAudioEmulation"), d.n3dsAudioEmulation),
                    n3dsRightAnalog = enumOr(o.optString("n3dsCStick"), d.n3dsRightAnalog),
                    n3dsAnalogDeadzone = o.optInt("n3dsAnalogDeadzone", d.n3dsAnalogDeadzone).coerceIn(0, 35),
                    n3dsMotion = o.optBoolean("n3dsMotion", d.n3dsMotion),
                    n3dsMotionSensitivity = o.optInt("n3dsMotionSensitivity", d.n3dsMotionSensitivity).coerceIn(10, 200),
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
    val gameSpeed: Int? = null,
    val keyMap: Map<EmuButton, Int>? = null,
    val n3dsGraphicsApi: N3dsGraphicsApi? = null,
    val n3dsResolutionFactor: Int? = null,
    val n3dsCpuClock: Int? = null,
) {
    val isEmpty: Boolean get() = this == GameOverrides()

    fun toJson(): String = JSONObject().apply {
        scale?.let { put("scale", it.name) }
        filter?.let { put("filter", it.name) }
        ndsLayout?.let { put("ndsLayout", it.name) }
        volume?.let { put("volume", it) }
        gameSpeed?.let { put("gameSpeed", it) }
        keyMap?.let { put("keyMap", keyMapToJson(it)) }
        n3dsGraphicsApi?.let { put("n3dsGraphicsApi", it.name) }
        n3dsResolutionFactor?.let { put("n3dsResolutionFactor", it) }
        n3dsCpuClock?.let { put("n3dsCpuClock", it) }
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
                    gameSpeed = if (o.has("gameSpeed")) o.getInt("gameSpeed").coerceIn(50, 200) else null,
                    keyMap = o.optJSONObject("keyMap")?.let(::keyMapFromJson),
                    n3dsGraphicsApi = o.optStringOrNull("n3dsGraphicsApi")?.let { enumOrNull<N3dsGraphicsApi>(it) },
                    n3dsResolutionFactor = if (o.has("n3dsResolutionFactor")) o.getInt("n3dsResolutionFactor").coerceIn(1, MAX_N3DS_RESOLUTION) else null,
                    n3dsCpuClock = if (o.has("n3dsCpuClock")) o.getInt("n3dsCpuClock").coerceIn(25, 400) else null,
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
    val gameSpeed get() = (game.gameSpeed ?: console.gameSpeed).coerceIn(50, 200)
    val keyMap get() = game.keyMap ?: console.keyMap
    val n3dsGraphicsApi get() = game.n3dsGraphicsApi ?: console.n3dsGraphicsApi
    val n3dsResolutionFactor get() = (game.n3dsResolutionFactor ?: console.n3dsResolutionFactor).coerceIn(1, MAX_N3DS_RESOLUTION)
    /** Définition de l'image, en multiple de celle de la console. */
    val resolutionFactor get() = when (platform) {
        Platform.N3DS -> n3dsResolutionFactor
        Platform.N64 -> console.n64ResolutionFactor
        else -> 1
    }
    val n3dsCpuClock get() = (game.n3dsCpuClock ?: console.n3dsCpuClock).coerceIn(25, 400)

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
