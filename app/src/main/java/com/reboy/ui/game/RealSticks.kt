package com.reboy.ui.game

import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import com.reboy.input.InputHub
import kotlin.math.abs

/**
 * Les vrais sticks d'une manette branchée au téléphone, pour une console qui en a. Android ne fait alors plus de
 * touches avec ses axes : la croix et les gâchettes analogiques passent par [key], avec leur code de touche.
 */
@Composable
fun RealSticks(active: Boolean, left: (Float, Float) -> Unit, right: (Float, Float) -> Unit, key: (Int, Boolean) -> Unit) {
    val sendLeft by rememberUpdatedState(left)
    val sendRight by rememberUpdatedState(right)
    val sendKey by rememberUpdatedState(key)
    DisposableEffect(active) {
        val held = mutableSetOf<Int>()
        fun hold(code: Int, on: Boolean) { if (if (on) held.add(code) else held.remove(code)) sendKey(code, on) }
        val handler: (MotionEvent) -> Boolean = handler@{ e ->
            if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.action != MotionEvent.ACTION_MOVE) return@handler false
            fun axis(id: Int) = e.getAxisValue(id).let { if (abs(it) < 0.12f) 0f else it }
            // Android annonce le stick droit sur Z et RZ
            sendLeft(axis(MotionEvent.AXIS_X), axis(MotionEvent.AXIS_Y))
            sendRight(axis(MotionEvent.AXIS_Z), axis(MotionEvent.AXIS_RZ))
            hold(KeyEvent.KEYCODE_DPAD_LEFT, e.getAxisValue(MotionEvent.AXIS_HAT_X) < -0.5f)
            hold(KeyEvent.KEYCODE_DPAD_RIGHT, e.getAxisValue(MotionEvent.AXIS_HAT_X) > 0.5f)
            hold(KeyEvent.KEYCODE_DPAD_UP, e.getAxisValue(MotionEvent.AXIS_HAT_Y) < -0.5f)
            hold(KeyEvent.KEYCODE_DPAD_DOWN, e.getAxisValue(MotionEvent.AXIS_HAT_Y) > 0.5f)
            hold(KeyEvent.KEYCODE_BUTTON_L2, maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.4f)
            hold(KeyEvent.KEYCODE_BUTTON_R2, maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.4f)
            true
        }
        if (active) InputHub.motion = handler
        onDispose {
            if (InputHub.motion === handler) InputHub.motion = null
            if (active) {
                held.forEach { sendKey(it, false) }
                sendLeft(0f, 0f)
                sendRight(0f, 0f)
            }
        }
    }
}
