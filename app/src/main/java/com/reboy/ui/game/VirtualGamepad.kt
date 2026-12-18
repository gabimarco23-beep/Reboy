package com.reboy.ui.game

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import com.reboy.R
import com.reboy.data.PadPlacement
import kotlin.math.hypot
import kotlin.math.roundToInt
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
 *
 * Chaque groupe (croix, boutons d'action, L, R, Select, Start, avance rapide) peut être déplacé et
 * agrandi par le joueur : en mode [editing], on fait glisser un groupe au doigt et on règle sa taille
 * avec − / +. La disposition est gardée par console, séparément en portrait et en paysage.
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
    onAnalog: (Float, Float) -> Unit = { _, _ -> },
    layout: Map<String, PadPlacement> = emptyMap(),
    portrait: Boolean = true,
    editing: Boolean = false,
    onLayoutChange: (Map<String, PadPlacement>) -> Unit = {},
    onEditDone: () -> Unit = {},
) {
    val unit = 56.dp * (sizePercent / 100f)
    val style = padStyle(platform)
    val dpad = unit * style.dpadScale
    val action = unit * style.actionScale
    // Select / Start / avance rapide occupent la rangée du bas : la croix et les boutons d'action
    // sont posés au-dessus, pour qu'aucun bouton n'en recouvre un autre.
    val clusterLift = unit * 0.55f + 12.dp
    val has = { b: EmuButton -> b in platform.buttons }
    val prefix = if (portrait) "p:" else "l:"
    var selected by remember { mutableStateOf<String?>(null) }
    val currentLayout by rememberUpdatedState(layout)

    val group: @Composable BoxScope.(String, Modifier, @Composable () -> Unit) -> Unit = { id, place, content ->
        val key = prefix + id
        val p = layout[key] ?: PadPlacement()
        val density = LocalDensity.current
        Box(
            place
                .offset(p.dx.dp, p.dy.dp)
                .graphicsLayer { scaleX = p.scale; scaleY = p.scale }
                .then(if (editing && selected == id) Modifier.border(2.dp, Color.White, RoundedCornerShape(12.dp)) else Modifier),
        ) {
            content()
            if (editing) {
                Box(
                    Modifier
                        .matchParentSize()
                        .background(Color.White.copy(alpha = if (selected == id) 0.18f else 0.06f), RoundedCornerShape(12.dp))
                        .pointerInput(key) {
                            detectDragGestures(onDragStart = { selected = id }) { change, amount ->
                                change.consume()
                                val cur = currentLayout[key] ?: PadPlacement()
                                // Le déplacement arrive dans le repère agrandi du groupe : on le ramène en dp écran
                                val dx = with(density) { (amount.x * cur.scale).toDp().value }
                                val dy = with(density) { (amount.y * cur.scale).toDp().value }
                                onLayoutChange(currentLayout + (key to cur.copy(dx = cur.dx + dx, dy = cur.dy + dy)))
                            }
                        }
                        .pointerInput(key, "tap") { detectTapGestures { selected = id } },
                )
            }
        }
    }

    Box(modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).alpha(if (editing) 1f else opacity)) {
        // Gâchettes
        if (has(EmuButton.L)) group("L", Modifier.align(Alignment.TopStart)) {
            PadButton("L", EmuButton.L, unit * 1.6f, unit * 0.8f, RoundedCornerShape(12.dp), vibration, onButton)
        }
        if (has(EmuButton.R)) group("R", Modifier.align(Alignment.TopEnd)) {
            PadButton("R", EmuButton.R, unit * 1.6f, unit * 0.8f, RoundedCornerShape(12.dp), vibration, onButton)
        }

        // Croix directionnelle (+ Circle Pad analogique sur 3DS)
        if (platform == Platform.N3DS) {
            val cpadSize = unit * 2.0f
            val miniDpad = unit * 0.6f
            group("cpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift)) {
                CirclePad(cpadSize, vibration, onAnalog)
            }
            group("dpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift + cpadSize + 8.dp)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadButton("▲", EmuButton.UP, miniDpad, miniDpad, RoundedCornerShape(8.dp), vibration, onButton)
                    Row {
                        PadButton("◀", EmuButton.LEFT, miniDpad, miniDpad, RoundedCornerShape(8.dp), vibration, onButton)
                        Spacer(Modifier.size(miniDpad))
                        PadButton("▶", EmuButton.RIGHT, miniDpad, miniDpad, RoundedCornerShape(8.dp), vibration, onButton)
                    }
                    PadButton("▼", EmuButton.DOWN, miniDpad, miniDpad, RoundedCornerShape(8.dp), vibration, onButton)
                }
            }
        } else {
            group("dpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadButton("▲", EmuButton.UP, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
                    Row {
                        PadButton("◀", EmuButton.LEFT, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
                        Spacer(Modifier.size(dpad))
                        PadButton("▶", EmuButton.RIGHT, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
                    }
                    PadButton("▼", EmuButton.DOWN, dpad, dpad, RoundedCornerShape(10.dp), vibration, onButton)
                }
            }
        }

        // Boutons d'action
        group("actions", Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift)) {
            if (EmuButton.X in platform.buttons) {
                // NDS et RPG Maker : losange X / Y / A / B comme sur la console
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
            Box { group("select", Modifier) { PadButton("SELECT", EmuButton.SELECT, unit * 1.4f, unit * 0.55f, RoundedCornerShape(50), vibration, onButton) } }
            Box { group("ff", Modifier) { ToggleChip(if (fastForward) "▶▶ ON" else "▶▶", unit * 1.2f, unit * 0.55f, onFastForward) } }
            Box { group("start", Modifier) { PadButton("START", EmuButton.START, unit * 1.4f, unit * 0.55f, RoundedCornerShape(50), vibration, onButton) } }
        }

        // Barre d'édition : taille du groupe choisi, remise à zéro, fin
        if (editing) {
            Column(
                Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.85f), RoundedCornerShape(16.dp))
                    .border(1.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(16.dp)).padding(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.pad_edit_hint), color = Color.White, fontSize = 13.sp)
                val sel = selected
                if (sel != null) {
                    val key = prefix + sel
                    val cur = layout[key] ?: PadPlacement()
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditChip("−") { onLayoutChange(layout + (key to cur.copy(scale = (cur.scale - 0.1f).coerceAtLeast(0.5f)))) }
                        Text("${(cur.scale * 100).roundToInt()} %", color = Color.White, fontSize = 13.sp)
                        EditChip("+") { onLayoutChange(layout + (key to cur.copy(scale = (cur.scale + 0.1f).coerceAtMost(2.5f)))) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditChip(stringResource(R.string.pad_edit_reset)) { onLayoutChange(layout.filterKeys { !it.startsWith(prefix) }); selected = null }
                    EditChip(stringResource(R.string.pad_edit_done)) { selected = null; onEditDone() }
                }
            }
        }
    }
}

@Composable
private fun EditChip(label: String, onClick: () -> Unit) {
    Box(
        Modifier
            .background(Color.White.copy(alpha = 0.15f), RoundedCornerShape(50))
            .border(1.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) { Text(label, color = Color.White, fontSize = 14.sp) }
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
    Platform.NDS, Platform.N3DS, Platform.RPGM -> PadStyle(dpadScale = 0.9f, actionScale = 0.9f)
}

/** Hauteur de la manette tactile (sans les gâchettes), pour réserver sa place sous l'image en portrait. */
fun virtualPadBottomHeight(platform: Platform, sizePercent: Int): Dp {
    val unit = 56.dp * (sizePercent / 100f)
    val style = padStyle(platform)
    val actions = if (EmuButton.X in platform.buttons) unit * style.actionScale * 3f else unit * style.actionScale * 1.55f
    val left = if (platform == Platform.N3DS) unit * 2.0f + 8.dp + unit * 0.6f * 3f else unit * style.dpadScale * 3f
    val cluster = maxOf(left, actions)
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
private fun CirclePad(
    size: Dp,
    vibration: Boolean,
    onAnalog: (Float, Float) -> Unit,
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val currentCallback by rememberUpdatedState(onAnalog)
    var knob by remember { mutableStateOf(Offset.Zero) }
    var active by remember { mutableStateOf(false) }
    val knobSize = size * 0.44f
    val maxTravelPx = with(density) { ((size - knobSize) / 2f).toPx() }.coerceAtLeast(1f)

    Box(
        Modifier
            .size(size)
            .background(Color.White.copy(alpha = 0.08f), CircleShape)
            .border(1.5.dp, Color.White.copy(alpha = 0.7f), CircleShape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    active = true
                    if (vibration) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    val center = Offset(this.size.width / 2f, this.size.height / 2f)
                    fun update(pos: Offset) {
                        val dx = pos.x - center.x
                        val dy = pos.y - center.y
                        val dist = hypot(dx, dy)
                        val clamped = if (dist > maxTravelPx) Offset(dx / dist * maxTravelPx, dy / dist * maxTravelPx) else Offset(dx, dy)
                        knob = clamped
                        currentCallback(clamped.x / maxTravelPx, clamped.y / maxTravelPx)
                    }
                    update(down.position)
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.pressed) {
                            change.consume()
                            update(change.position)
                        }
                    } while (change.pressed)
                    active = false
                    knob = Offset.Zero
                    currentCallback(0f, 0f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .offset(
                    x = with(density) { knob.x.toDp() },
                    y = with(density) { knob.y.toDp() },
                )
                .size(knobSize)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.25f), CircleShape)
                .border(1.5.dp, Color.White.copy(alpha = 0.9f), CircleShape),
        )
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
