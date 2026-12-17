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
    val style = padStyle(platform)
    val dpad = unit * style.dpadScale
    val action = unit * style.actionScale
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
            PadButton("▲", EmuButton.UP, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
            Row {
                PadButton("◀", EmuButton.LEFT, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
                Spacer(Modifier.size(dpad))
                PadButton("▶", EmuButton.RIGHT, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
            }
            PadButton("▼", EmuButton.DOWN, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
        }

        // Boutons d'action
        Box(Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift)) {
            if (platform == Platform.NDS) {
                // NDS : losange X / Y / A / B comme sur la console
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadButton("X", EmuButton.X, action, action, CircleShape, vibration, onButton)
                    Row {
                        PadButton("Y", EmuButton.Y, action, action, CircleShape, vibration, onButton)
                        Spacer(Modifier.size(action))
                        PadButton("A", EmuButton.A, action, action, CircleShape, vibration, onButton)
                    }
                    PadButton("B", EmuButton.B, action, action, CircleShape, vibration, onButton)
                }
            } else {
                // GBA / GBC : B en bas à gauche, A en haut à droite, en diagonale
                Row(verticalAlignment = Alignment.Bottom) {
                    PadButton("B", EmuButton.B, action, action, CircleShape, vibration, onButton)
                    Spacer(Modifier.width(action * 0.3f))
                    PadButton("A", EmuButton.A, action, action, CircleShape, vibration, onButton, Modifier.padding(bottom = action * 0.55f))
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

/**
 * Disposition propre à chaque console :
 * - GBC : grosse croix et gros boutons A / B, pas de gâchettes
 * - GBA : A / B en diagonale et gâchettes L / R
 * - NDS : quatre boutons en losange, plus compacts pour laisser de la place aux deux écrans
 */
private data class PadStyle(val dpadScale: Float, val actionScale: Float)

private fun padStyle(platform: Platform) = when (platform) {
    Platform.GBC -> PadStyle(dpadScale = 1.1f, actionScale = 1.3f)
    Platform.GBA -> PadStyle(dpadScale = 1.0f, actionScale = 1.15f)
    Platform.NDS -> PadStyle(dpadScale = 0.9f, actionScale = 0.9f)
}

/** Hauteur de la manette tactile (sans les gâchettes), pour réserver sa place sous l'image en portrait. */
fun virtualPadBottomHeight(platform: Platform, sizePercent: Int): Dp {
    val unit = 56.dp * (sizePercent / 100f)
    val style = padStyle(platform)
    val actions = if (platform == Platform.NDS) unit * style.actionScale * 3f else unit * style.actionScale * 1.55f
    val cluster = maxOf(unit * style.dpadScale * 3f, actions)
    return cluster + unit * 0.55f + 12.dp + 16.dp * 2
}

/** Hauteur des gâchettes L/R en haut de l'écran (rien à réserver pour la GBC, qui n'en a pas). */
fun virtualPadTopHeight(platform: Platform, sizePercent: Int): Dp =
    if (EmuButton.L in platform.buttons) 56.dp * (sizePercent / 100f) * 0.8f + 16.dp * 2 else 0.dp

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
