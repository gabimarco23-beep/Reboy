package com.reboy.ui.components

import android.view.SoundEffectConstants
import androidx.compose.foundation.border
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp

/** Sons d'interface activés ou non (réglage général). */
val LocalUiSounds = compositionLocalOf { true }

/**
 * Cadre blanc + léger zoom sur l'élément sélectionné à la manette, et petit son de déplacement.
 * À placer AVANT clickable/focusable dans la chaîne de modificateurs.
 */
fun Modifier.reboyFocus(shape: Shape, zoom: Float = 1f): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val view = LocalView.current
    val sounds = LocalUiSounds.current
    this
        .onFocusChanged {
            if (it.isFocused && !focused && sounds) view.playSoundEffect(SoundEffectConstants.CLICK)
            focused = it.isFocused
        }
        .scale(if (focused) zoom else 1f)
        .border(if (focused) 3.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape)
}
