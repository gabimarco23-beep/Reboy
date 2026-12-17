package com.reboy.ui.game

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reboy.core.EmuButton
import com.reboy.core.Platform

/**
 * Manette tactile affichée par-dessus le jeu. Chaque bouton gère son propre doigt,
 * donc on peut appuyer sur plusieurs boutons en même temps.
 */
@Composable
fun VirtualGamepad(
    platform: Platform,
    opacity: Float,
    sizePercent: Int,
    vibration: Boolean,
    fastForward: Boolean,
    onButton: (EmuButton, Boolean) -> Unit,
    onFastForward: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unit = 56.dp * (sizePercent / 100f)
    // Select / Start / avance rapide occupent la rangée du bas : la croix et les boutons d'action
    // sont posés au-dessus, pour qu'aucun bouton n'en recouvre un autre.
    val clusterLift = unit * 0.55f + 12.dp
    val has = { b: EmuButton -> b in platform.buttons }

    Box(modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).alpha(opacity)) {
        // Gâchettes
        if (has(EmuButton.L)) PadButton("L", EmuButton.L, unit * 1.6f, unit * 0.8f, RoundedCornerShape(12.dp), vibration, onButton, Modifier.align(Alignment.TopStart))
        if (has(EmuButton.R)) PadButton("R", EmuButton.R, unit * 1.6f, unit * 0.8f, RoundedCornerShape(12.dp), vibration, onButton, Modifier.align(Alignment.TopEnd))

        // Croix directionnelle
        Column(Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift), horizontalAlignment = Alignment.CenterHorizontally) {
            PadButton("▲", EmuButton.UP, unit, unit, RoundedCornerShape(10.dp), vibration, onButton)
            Row {
                PadButton("◀", EmuButton.LEFT, unit, unit, RoundedCornerShape(10.dp), vibration, onButton)
                Spacer(Modifier.size(unit))
                PadButton("▶", EmuButton.RIGHT, unit, unit, RoundedCornerShape(10.dp), vibration, onButton)
            }
            PadButton("▼", EmuButton.DOWN, unit, unit, RoundedCornerShape(10.dp), vibration, onButton)
        }

        // Boutons d'action
        Box(Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift)) {
            if (platform == Platform.NDS) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadButton("X", EmuButton.X, unit, unit, CircleShape, vibration, onButton)
                    Row {
                        PadButton("Y", EmuButton.Y, unit, unit, CircleShape, vibration, onButton)
                        Spacer(Modifier.size(unit))
                        PadButton("A", EmuButton.A, unit, unit, CircleShape, vibration, onButton)
                    }
                    PadButton("B", EmuButton.B, unit, unit, CircleShape, vibration, onButton)
                }
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    PadButton("B", EmuButton.B, unit * 1.1f, unit * 1.1f, CircleShape, vibration, onButton)
                    Spacer(Modifier.width(unit * 0.3f))
                    PadButton("A", EmuButton.A, unit * 1.1f, unit * 1.1f, CircleShape, vibration, onButton, Modifier.padding(bottom = unit * 0.6f))
                }
            }
        }

        // Select / Start / avance rapide
        Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PadButton("SELECT", EmuButton.SELECT, unit * 1.4f, unit * 0.55f, RoundedCornerShape(50), vibration, onButton)
            ToggleChip(if (fastForward) "▶▶ ON" else "▶▶", unit * 1.2f, unit * 0.55f, onFastForward)
            PadButton("START", EmuButton.START, unit * 1.4f, unit * 0.55f, RoundedCornerShape(50), vibration, onButton)
        }
    }
}

/** Hauteur de la manette tactile (sans les gâchettes), pour réserver sa place sous l'image en portrait. */
fun virtualPadBottomHeight(sizePercent: Int): Dp {
    val unit = 56.dp * (sizePercent / 100f)
    return unit * 3f + unit * 0.55f + 12.dp + 16.dp * 2
}

/** Hauteur des gâchettes L/R en haut de l'écran. */
fun virtualPadTopHeight(sizePercent: Int): Dp = 56.dp * (sizePercent / 100f) * 0.8f + 16.dp * 2

@Composable
private fun PadButton(
    label: String,
    button: EmuButton,
    width: Dp,
    height: Dp,
    shape: Shape,
    vibration: Boolean,
    onButton: (EmuButton, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val haptic = LocalHapticFeedback.current
    Box(
        modifier
            .size(width, height)
            .background(if (pressed) Color.White else Color.White.copy(alpha = 0.12f), shape)
            .border(1.5.dp, Color.White.copy(alpha = 0.7f), shape)
            .pointerInput(button) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    pressed = true
                    if (vibration) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onButton(button, true)
                    waitForUpOrCancellation()
                    pressed = false
                    onButton(button, false)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (pressed) Color.Black else Color.White, fontSize = 13.sp)
    }
}

@Composable
private fun ToggleChip(label: String, width: Dp, height: Dp, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .size(width, height)
            .background(Color.White.copy(alpha = 0.12f), shape)
            .border(1.5.dp, Color.White.copy(alpha = 0.7f), shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    if (waitForUpOrCancellation() != null) onClick()
                }
            },
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color.White, fontSize = 12.sp) }
}
