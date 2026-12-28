package com.reboy.input

import android.content.Context
import android.hardware.input.InputManager
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import com.reboy.R

/**
 * Point d'entrée des touches physiques (manette, clavier).
 *
 * - Quand un [interceptor] est posé (écran de jeu, attribution d'une touche), il reçoit les touches en premier.
 * - Sinon, MainActivity traduit A en « valider » et B en « retour », pour naviguer partout à la manette.
 */
object InputHub {
    @Volatile
    var interceptor: ((KeyEvent) -> Boolean)? = null

    /** Sticks, croix et gâchettes d'une manette, pour un écran qui sait s'en servir. Sinon, Android en fait des touches. */
    @Volatile
    var motion: ((MotionEvent) -> Boolean)? = null

    /**
     * Raccourcis d'un écran (Start, Select, L, R du mode ReBoy). Reçus même quand aucun élément
     * n'a le focus, par exemple juste après un toucher ou au retour d'une partie.
     */
    @Volatile
    var shortcuts: ((KeyEvent) -> Boolean)? = null

    fun isGamepadConnected(context: Context): Boolean {
        val manager = context.getSystemService(Context.INPUT_SERVICE) as InputManager
        return manager.inputDeviceIds.any { id ->
            val device = manager.getInputDevice(id) ?: return@any false
            !device.isVirtual && (
                device.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                    device.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
                )
        }
    }

    /** Nom lisible d'une touche Android (« BUTTON_A » → « A »). */
    fun keyLabel(context: Context, keyCode: Int): String {
        if (keyCode == KeyEvent.KEYCODE_UNKNOWN) return context.getString(R.string.key_none)
        return KeyEvent.keyCodeToString(keyCode)
            .removePrefix("KEYCODE_")
            .removePrefix("BUTTON_")
            .replace('_', ' ')
    }
}
