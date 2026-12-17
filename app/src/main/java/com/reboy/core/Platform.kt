package com.reboy.core

import android.view.KeyEvent

/** Boutons virtuels communs à toutes les consoles. Chaque console n'en utilise qu'une partie. */
enum class EmuButton {
    UP, DOWN, LEFT, RIGHT, A, B, X, Y, L, R, START, SELECT;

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
        }
}

private val DPAD = listOf(EmuButton.UP, EmuButton.DOWN, EmuButton.LEFT, EmuButton.RIGHT)

/**
 * Les trois consoles de ReBoy.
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
    );

    val isDualScreen: Boolean get() = this == NDS

    companion object {
        fun fromId(id: String?): Platform? = entries.firstOrNull { it.id == id }

        fun forFileName(name: String): Platform? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { ext in it.extensions }
        }
    }
}
