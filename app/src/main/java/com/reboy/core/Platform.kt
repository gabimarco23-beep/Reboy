package com.reboy.core

import android.view.KeyEvent

/** Boutons virtuels communs à toutes les consoles. Chaque console n'en utilise qu'une partie. */
enum class EmuButton {
    UP, DOWN, LEFT, RIGHT, A, B, X, Y, L, R, START, SELECT,
    // Toujours à la fin : la place d'un bouton est son numéro dans ReBoy Remote
    ZL, ZR,
    // Clic des sticks (Wii U)
    L3, R3,
    // Les quatre boutons jaunes de la N64. Sa gâchette Z est ZL
    C_UP, C_DOWN, C_LEFT, C_RIGHT;

    val defaultKeyCode: Int
        get() = when (this) {
            UP -> KeyEvent.KEYCODE_DPAD_UP
            DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            // Disposition Nintendo par position : A = bouton de droite, B = bas, X = haut, Y = gauche
            // (sur une manette Xbox/Android, le bouton du bas s'appelle « A » : il devient B, comme sur la console)
            A -> KeyEvent.KEYCODE_BUTTON_B
            B -> KeyEvent.KEYCODE_BUTTON_A
            X -> KeyEvent.KEYCODE_BUTTON_Y
            Y -> KeyEvent.KEYCODE_BUTTON_X
            L -> KeyEvent.KEYCODE_BUTTON_L1
            R -> KeyEvent.KEYCODE_BUTTON_R1
            START -> KeyEvent.KEYCODE_BUTTON_START
            SELECT -> KeyEvent.KEYCODE_BUTTON_SELECT
            ZL -> KeyEvent.KEYCODE_BUTTON_L2
            ZR -> KeyEvent.KEYCODE_BUTTON_R2
            L3 -> KeyEvent.KEYCODE_BUTTON_THUMBL
            R3 -> KeyEvent.KEYCODE_BUTTON_THUMBR
            // La N64 n'a ni X, ni Y, ni ZR : leurs touches font les boutons C, comme le stick droit
            C_UP -> KeyEvent.KEYCODE_BUTTON_Y
            C_LEFT -> KeyEvent.KEYCODE_BUTTON_X
            C_DOWN -> KeyEvent.KEYCODE_BUTTON_R2
            C_RIGHT -> KeyEvent.KEYCODE_BUTTON_THUMBR
        }
}

private val DPAD = listOf(EmuButton.UP, EmuButton.DOWN, EmuButton.LEFT, EmuButton.RIGHT)

/**
 * Les consoles de ReBoy, plus les fan games RPG Maker XP/VX/VX Ace (Pokémon Essentials…).
 * Pour [RPGM], un « jeu » est un dossier contenant Game.ini (le .exe Windows n'est pas utilisé).
 * [plannedEngine] = moteur prévu, branché plus tard via [com.reboy.emulator.CoreRegistry].
 */
enum class Platform(
    val id: String,
    val displayName: String,
    val extensions: Set<String>,
    val buttons: List<EmuButton>,
    /** Taille de l'image produite par la console (NDS = les deux écrans empilés). */
    val frameWidth: Int,
    val frameHeight: Int,
    val plannedEngine: String,
) {
    GBA(
        id = "gba", displayName = "GBA", extensions = setOf("gba"),
        buttons = DPAD + listOf(EmuButton.A, EmuButton.B, EmuButton.L, EmuButton.R, EmuButton.START, EmuButton.SELECT),
        frameWidth = 240, frameHeight = 160, plannedEngine = "mGBA",
    ),
    GBC(
        id = "gbc", displayName = "GBC", extensions = setOf("gb", "gbc"),
        buttons = DPAD + listOf(EmuButton.A, EmuButton.B, EmuButton.START, EmuButton.SELECT),
        frameWidth = 160, frameHeight = 144, plannedEngine = "SameBoy",
    ),
    NDS(
        id = "nds", displayName = "NDS", extensions = setOf("nds"),
        buttons = DPAD + listOf(
            EmuButton.A, EmuButton.B, EmuButton.X, EmuButton.Y,
            EmuButton.L, EmuButton.R, EmuButton.START, EmuButton.SELECT,
        ),
        frameWidth = 256, frameHeight = 384, plannedEngine = "melonDS",
    ),
    N3DS(
        id = "3ds", displayName = "3DS",
        extensions = setOf("3ds", "cci", "cxi", "3dsx", "app", "z3ds", "zcci", "zcxi"),
        buttons = DPAD + listOf(
            EmuButton.A, EmuButton.B, EmuButton.X, EmuButton.Y,
            EmuButton.L, EmuButton.R, EmuButton.ZL, EmuButton.ZR, EmuButton.START, EmuButton.SELECT,
        ),
        // Azahar en mode Top-Bottom : haut 400 × 240, bas 320 × 240 centré (400 × 480)
        frameWidth = 400, frameHeight = 480, plannedEngine = "Azahar",
    ),
    N64(
        id = "n64", displayName = "N64", extensions = setOf("z64", "n64", "v64"),
        buttons = DPAD + listOf(
            EmuButton.A, EmuButton.B, EmuButton.ZL, EmuButton.L, EmuButton.R,
            EmuButton.C_UP, EmuButton.C_DOWN, EmuButton.C_LEFT, EmuButton.C_RIGHT, EmuButton.START,
        ),
        frameWidth = 320, frameHeight = 240, plannedEngine = "Mupen64Plus-Next",
    ),
    RPGM(
        id = "rpgm", displayName = "RPG Maker", extensions = setOf("ini"),
        buttons = DPAD + listOf(
            EmuButton.A, EmuButton.B, EmuButton.X, EmuButton.Y,
            EmuButton.L, EmuButton.R, EmuButton.START, EmuButton.SELECT,
        ),
        // RPG Maker XP : 640 × 480 (VX / VX Ace : 544 × 416, centré dans la même image)
        frameWidth = 640, frameHeight = 480, plannedEngine = "mkxp-z",
    ),

    /** Seulement sur ReBoy PC : le téléphone en est la manette, avec l'écran tactile du GamePad (mode ReboyRemote). */
    WIIU(
        id = "wiiu", displayName = "Wii U", extensions = emptySet(),
        buttons = DPAD + listOf(
            EmuButton.A, EmuButton.B, EmuButton.X, EmuButton.Y,
            EmuButton.L, EmuButton.R, EmuButton.ZL, EmuButton.ZR, EmuButton.L3, EmuButton.R3, EmuButton.START, EmuButton.SELECT,
        ),
        frameWidth = 1280, frameHeight = 720, plannedEngine = "Cemu",
    );

    val isDualScreen: Boolean get() = this == NDS || this == N3DS

    companion object {
        const val RPGM_MARKER = "Game.ini"

        /** Les consoles dont les jeux tournent sur le téléphone. */
        val onPhone: List<Platform> = entries - WIIU

        fun fromId(id: String?): Platform? = entries.firstOrNull { it.id == id }

        fun forFileName(name: String): Platform? {
            // Un jeu RPG Maker se reconnaît à son Game.ini (les autres .ini ne sont pas des jeux)
            if (name.equals(RPGM_MARKER, ignoreCase = true)) return RPGM
            val ext = name.substringAfterLast('.', "").lowercase()
            if (ext == "ini") return null
            return entries.firstOrNull { ext in it.extensions }
        }
    }
}
