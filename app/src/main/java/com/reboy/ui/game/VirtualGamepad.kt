package com.reboy.ui.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.PadPlacement
import com.reboy.data.PadSkin
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Manette tactile affichée par-dessus le jeu. Chaque bouton gère son propre doigt,
 * donc on peut appuyer sur plusieurs boutons en même temps.
 *
 * Prend en charge 5 skins (Azahar 3D réaliste, Verre dépoli, Rétro classique, Néon, Minimal)
 * et le déplacement / redimensionnement libre de chaque groupe en mode [editing].
 */
@Composable
fun VirtualGamepad(
    platform: Platform,
    opacity: Float,
    sizePercent: Int,
    haptics: PadHaptics,
    fastForward: Boolean,
    onButton: (EmuButton, Boolean) -> Unit,
    onFastForward: () -> Unit,
    modifier: Modifier = Modifier,
    skin: PadSkin = PadSkin.AZAHAR,
    onAnalog: (Float, Float) -> Unit = { _, _ -> },
    /** Stick C de la 3DS, stick droit de la Wii U ; null = pas de stick droit. */
    onRightStick: ((Float, Float) -> Unit)? = null,
    onKey: (Int, Boolean) -> Unit = { _, _ -> },
    layout: Map<String, PadPlacement> = emptyMap(),
    portrait: Boolean = true,
    /** NDS et 3DS debout : écrans collés en pleine largeur, manette dessous (voir [NdsStackedPad] et [StackedPad]). */
    stacked: Boolean = false,
    editing: Boolean = false,
    onLayoutChange: (Map<String, PadPlacement>) -> Unit = {},
    onEditDone: () -> Unit = {},
) {
    val wiiU = platform == Platform.WIIU
    val n64 = platform == Platform.N64
    val screen = LocalConfiguration.current
    val unit = 56.dp * (fittingPadSize(platform, sizePercent, screen.screenWidthDp, screen.screenHeightDp, portrait) / 100f)
    val style = padStyle(platform)
    val dpad = unit * style.dpadScale
    val action = unit * style.actionScale
    val clusterLift = unit * 0.55f + 12.dp
    val has = { b: EmuButton -> b in platform.buttons }
    // « a: » : cette disposition a ses propres places, les anciens déplacements n'y ont pas de sens
    val prefix = if (stacked) "a:" else if (portrait) "p:" else "l:"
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

    val azahar = skin == PadSkin.AZAHAR
    val layer = if (editing) 1f else if (azahar) azaharLayerAlpha(opacity) else opacity
    CompositionLocalProvider(LocalAzaharFace provides azaharFaceAlpha(opacity)) {
    if (stacked && platform == Platform.NDS) {
        NdsStackedPad(modifier.fillMaxSize().safeDrawingPadding().alpha(layer), sizePercent, fastForward, skin, haptics, onButton, onFastForward, group)
    } else if (stacked) {
        StackedPad(modifier.fillMaxSize().safeDrawingPadding().alpha(layer), sizePercent, fastForward, skin, haptics, onButton, onFastForward, onAnalog, onRightStick, group)
    } else Box(modifier.fillMaxSize().safeDrawingPadding().padding(16.dp).alpha(layer)) {
        // Gâchettes L / R
        if (has(EmuButton.L)) group("L", Modifier.align(Alignment.TopStart)) {
            PadButton("L", EmuButton.L, unit * 1.65f, unit * 0.78f, if (skin == PadSkin.AZAHAR) azaharShoulder(true, unit * 0.78f) else RoundedCornerShape(topStart = 20.dp, topEnd = 10.dp, bottomStart = 10.dp, bottomEnd = 16.dp), skin, haptics, onButton)
        }
        if (has(EmuButton.R)) group("R", Modifier.align(Alignment.TopEnd)) {
            PadButton("R", EmuButton.R, unit * 1.65f, unit * 0.78f, if (skin == PadSkin.AZAHAR) azaharShoulder(false, unit * 0.78f) else RoundedCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomStart = 16.dp, bottomEnd = 10.dp), skin, haptics, onButton)
        }
        // ZL / ZR, sous L et R ; à côté quand les sticks de la Wii U ou de la N64 prennent toute la hauteur
        val beside = (wiiU || n64) && !portrait
        if (has(EmuButton.ZL)) group("ZL", Modifier.align(Alignment.TopStart).then(if (beside) Modifier.padding(start = unit * 1.65f + 8.dp) else Modifier.padding(top = unit * 0.9f))) {
            PadButton(if (n64) "Z" else "ZL", EmuButton.ZL, unit * 1.3f, unit * 0.62f, RoundedCornerShape(12.dp), skin, haptics, onButton)
        }
        if (has(EmuButton.ZR)) group("ZR", Modifier.align(Alignment.TopEnd).then(if (beside) Modifier.padding(end = unit * 1.65f + 8.dp) else Modifier.padding(top = unit * 0.9f))) {
            PadButton("ZR", EmuButton.ZR, unit * 1.3f, unit * 0.62f, RoundedCornerShape(12.dp), skin, haptics, onButton)
        }
        // RPG Maker : touches ESC, DEL (effacer) et ENTER dédiées (façon JoiPlay)
        if (platform == Platform.RPGM) {
            group("esc", Modifier.align(Alignment.TopStart).padding(top = unit * 0.9f)) {
                KeyButton("ESC", RETROK_ESCAPE, unit * 1.4f, unit * 0.62f, RoundedCornerShape(50), skin, haptics, onKey)
            }
            group("del", Modifier.align(Alignment.TopEnd).padding(top = unit * 0.9f, end = unit * 1.62f + 8.dp)) {
                KeyButton("⌫ DEL", RETROK_BACKSPACE, unit * 1.45f, unit * 0.62f, RoundedCornerShape(50), skin, haptics, onKey)
            }
            group("enter", Modifier.align(Alignment.TopEnd).padding(top = unit * 0.9f)) {
                KeyButton("↵ ENTER", RETROK_RETURN, unit * 1.62f, unit * 0.62f, RoundedCornerShape(50), skin, haptics, onKey)
            }
        }

        // Croix directionnelle (+ Circle Pad analogique sur 3DS, stick sur N64)
        if (platform == Platform.N3DS || n64) {
            val cpadSize = unit * 2.05f
            val miniDpad = unit * 0.62f
            group("cpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift)) {
                CirclePad(cpadSize, skin, haptics, onAnalog)
            }
            group("dpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift + cpadSize + 10.dp)) {
                DpadCluster(miniDpad, skin, haptics, onButton)
            }
        } else {
            group("dpad", Modifier.align(Alignment.BottomStart).padding(bottom = clusterLift)) {
                DpadCluster(dpad, skin, haptics, onButton)
            }
        }

        // Boutons C, au-dessus de A et B comme sur la manette de la N64
        if (n64) group("cbuttons", Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift + action * 1.55f + 10.dp)) {
            CButtons(unit * N64_C_BUTTON, skin, haptics, onButton)
        }

        // Boutons d'action
        group("actions", Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift)) {
            if (EmuButton.X in platform.buttons) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    PadButton("X", EmuButton.X, action, action, CircleShape, skin, haptics, onButton)
                    Row {
                        PadButton("Y", EmuButton.Y, action, action, CircleShape, skin, haptics, onButton)
                        Spacer(Modifier.size(action))
                        PadButton("A", EmuButton.A, action, action, CircleShape, skin, haptics, onButton)
                    }
                    PadButton("B", EmuButton.B, action, action, CircleShape, skin, haptics, onButton)
                }
            } else if (n64) {
                // B plus haut que A, l'inverse des portables
                Row(verticalAlignment = Alignment.Bottom) {
                    PadButton("B", EmuButton.B, action, action, CircleShape, skin, haptics, onButton, Modifier.padding(bottom = action * 0.55f), n64Accent(EmuButton.B, skin))
                    Spacer(Modifier.width(action * 0.3f))
                    PadButton("A", EmuButton.A, action, action, CircleShape, skin, haptics, onButton, accent = n64Accent(EmuButton.A, skin))
                }
            } else {
                Row(verticalAlignment = Alignment.Bottom) {
                    PadButton("B", EmuButton.B, action, action, CircleShape, skin, haptics, onButton)
                    Spacer(Modifier.width(action * 0.3f))
                    PadButton("A", EmuButton.A, action, action, CircleShape, skin, haptics, onButton, Modifier.padding(bottom = action * 0.55f))
                }
            }
        }

        // Stick C, à gauche de X et au-dessus de Y comme sur la New 3DS
        if (onRightStick != null && platform == Platform.N3DS) {
            group("cstick", Modifier.align(Alignment.BottomEnd).padding(bottom = clusterLift + action * 2f + 4.dp, end = action * 2f + 4.dp)) {
                CirclePad(unit * 1.1f, skin, haptics, onRightStick, "C")
            }
        }

        // GamePad de la Wii U : les sticks au-dessus de la croix et des boutons, comme sur la vraie
        if (wiiU) {
            val above = clusterLift + unit * WII_U_CLUSTER + 10.dp
            group("lstick", Modifier.align(Alignment.BottomStart).padding(bottom = above)) {
                CirclePad(unit * WII_U_STICK, skin, haptics, onAnalog, "L") { onButton(EmuButton.L3, it) }
            }
            if (onRightStick != null) group("rstick", Modifier.align(Alignment.BottomEnd).padding(bottom = above)) {
                CirclePad(unit * WII_U_STICK, skin, haptics, onRightStick, "R") { onButton(EmuButton.R3, it) }
            }
            Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val pill: @Composable (String, String, EmuButton) -> Unit = { id, label, b ->
                    Box { group(id, Modifier) { PadButton(label, b, unit * 0.9f, unit * 0.52f, RoundedCornerShape(50), skin, haptics, onButton) } }
                }
                pill("select", "−", EmuButton.SELECT)
                pill("l3", "L3", EmuButton.L3)
                Box { group("ff", Modifier) { ToggleChip("▶▶", unit * 1.1f, unit * 0.52f, fastForward, skin, haptics, onFastForward) } }
                pill("r3", "R3", EmuButton.R3)
                pill("start", "+", EmuButton.START)
            }
        }

        // Select / Start / avance rapide
        if (!wiiU) Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (has(EmuButton.SELECT)) Box { group("select", Modifier) { PadButton("SELECT", EmuButton.SELECT, unit * 1.4f, unit * 0.52f, RoundedCornerShape(50), skin, haptics, onButton) } }
            Box { group("ff", Modifier) { ToggleChip(if (fastForward) "▶▶ ON" else "▶▶", unit * 1.25f, unit * 0.52f, fastForward, skin, haptics, onFastForward) } }
            Box { group("start", Modifier) { PadButton("START", EmuButton.START, unit * 1.4f, unit * 0.52f, RoundedCornerShape(50), skin, haptics, onButton) } }
        }
    }
    }

    if (editing) Box(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Barre d'édition
        Column(
            Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.88f), RoundedCornerShape(16.dp))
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

/** Largeur de téléphone pour laquelle la disposition Azahar est dessinée : au-dessous, tout rétrécit. */
private const val STACKED_WIDTH = 410f

/**
 * 3DS debout, comme Azahar : L, R et la croix à cheval sur le bas de l'écran tactile, le reste dessous.
 * Les hauteurs se comptent depuis le bas ; sur un téléphone court, la manette monte davantage sur l'image.
 */
@Composable
private fun StackedPad(
    modifier: Modifier,
    sizePercent: Int,
    fastForward: Boolean,
    skin: PadSkin,
    haptics: PadHaptics,
    onButton: (EmuButton, Boolean) -> Unit,
    onFastForward: () -> Unit,
    onAnalog: (Float, Float) -> Unit,
    onRightStick: ((Float, Float) -> Unit)?,
    group: @Composable BoxScope.(String, Modifier, @Composable () -> Unit) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val u = stackedUnit(maxWidth, sizePercent)
        val w = maxWidth
        val h = maxHeight
        // Bord du bas de l'écran tactile, compté depuis le bas du téléphone
        val seam = h - w * stackedScreensRatio(Platform.N3DS)
        val row = seam.coerceIn(u * 297f, u * 380f)
        // Place un groupe par son centre
        val at = { x: Dp, up: Dp, gw: Dp, gh: Dp -> Modifier.align(Alignment.TopStart).offset(x - gw / 2, h - up - gh / 2) }
        val azahar = skin == PadSkin.AZAHAR

        val shoulderW = u * 76f
        val shoulderH = u * 36f
        group("L", at(u * 56f, row + u * 20f, shoulderW, shoulderH)) {
            PadButton("L", EmuButton.L, shoulderW, shoulderH, if (azahar) azaharShoulder(true, shoulderH) else RoundedCornerShape(topStart = 20.dp, topEnd = 10.dp, bottomStart = 10.dp, bottomEnd = 10.dp), skin, haptics, onButton)
        }
        group("R", at(w - u * 56f, row + u * 20f, shoulderW, shoulderH)) {
            PadButton("R", EmuButton.R, shoulderW, shoulderH, if (azahar) azaharShoulder(false, shoulderH) else RoundedCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomStart = 10.dp, bottomEnd = 10.dp), skin, haptics, onButton)
        }
        group("ZL", at(u * 56f, row - u * 24f, shoulderW, shoulderH)) {
            PadButton("ZL", EmuButton.ZL, shoulderW, shoulderH, RoundedCornerShape(if (azahar) 5.dp else 12.dp), skin, haptics, onButton)
        }
        group("ZR", at(w - u * 56f, row - u * 24f, shoulderW, shoulderH)) {
            PadButton("ZR", EmuButton.ZR, shoulderW, shoulderH, RoundedCornerShape(if (azahar) 5.dp else 12.dp), skin, haptics, onButton)
        }
        group("dpad", at(w / 2, row, u * 96f, u * 96f)) { DpadCluster(u * 32f, skin, haptics, onButton) }

        group("cpad", at(u * 90f, u * 134f, u * 114f, u * 114f)) { CirclePad(u * 114f, skin, haptics, onAnalog) }
        if (onRightStick != null) group("cstick", at(w - u * 146f, u * 212f, u * 52f, u * 52f)) {
            CirclePad(u * 52f, skin, haptics, onRightStick, "C")
        }
        // Ronds chez Azahar ; les autres habillages écrivent plus gros, il leur faut une pastille
        val smallW = if (azahar) u * 36f else u * 60f
        val smallH = if (azahar) u * 36f else u * 30f
        group("select", at(w / 2, u * 166f, smallW, smallH)) {
            PadButton("SELECT", EmuButton.SELECT, smallW, smallH, RoundedCornerShape(50), skin, haptics, onButton)
        }
        group("start", at(w / 2, u * 112f, smallW, smallH)) {
            PadButton("START", EmuButton.START, smallW, smallH, RoundedCornerShape(50), skin, haptics, onButton)
        }
        // Losange plus aéré que des touches collées : 94 entre deux centres opposés, touches de 46
        group("actions", at(w - u * 78f, u * 140f, u * 140f, u * 140f)) {
            Box(Modifier.size(u * 140f)) {
                val key: @Composable (String, EmuButton, Alignment) -> Unit = { label, b, side ->
                    PadButton(label, b, u * 46f, u * 46f, CircleShape, skin, haptics, onButton, Modifier.align(side))
                }
                key("X", EmuButton.X, Alignment.TopCenter)
                key("Y", EmuButton.Y, Alignment.CenterStart)
                key("A", EmuButton.A, Alignment.CenterEnd)
                key("B", EmuButton.B, Alignment.BottomCenter)
            }
        }
        group("ff", at(w - u * 78f, u * 34f, u * 72f, u * 32f)) {
            ToggleChip("▶▶", u * 72f, u * 32f, fastForward, skin, haptics, onFastForward)
        }
    }
}

private fun stackedUnit(width: Dp, sizePercent: Int): Dp = 1.dp * minOf(sizePercent / 100f, width.value / STACKED_WIDTH)

/** NDS debout : hauteur qu'il faut au moins à la manette sous les écrans. */
fun ndsPadHeight(width: Dp, sizePercent: Int): Dp = stackedUnit(width, sizePercent) * 196f

/** NDS et 3DS debout, quand seul l'écran tactile est sur le téléphone : place de la manette, dessous. */
fun touchPadHeight(platform: Platform, width: Dp, sizePercent: Int): Dp =
    stackedUnit(width, sizePercent) * if (platform == Platform.N3DS) 340f else 300f

/**
 * NDS debout, rangée comme DraStic : L, Start, Select et R sur une ligne, la croix et les boutons dessous,
 * le menu tout en bas au milieu. Rien ne recouvre l'écran tactile, sauf sur un téléphone trop court.
 */
@Composable
private fun NdsStackedPad(
    modifier: Modifier,
    sizePercent: Int,
    fastForward: Boolean,
    skin: PadSkin,
    haptics: PadHaptics,
    onButton: (EmuButton, Boolean) -> Unit,
    onFastForward: () -> Unit,
    group: @Composable BoxScope.(String, Modifier, @Composable () -> Unit) -> Unit,
) {
    BoxWithConstraints(modifier) {
        val u = stackedUnit(maxWidth, sizePercent)
        val w = maxWidth
        val h = maxHeight
        val azahar = skin == PadSkin.AZAHAR
        // Hauteur libre sous les écrans ; au-delà, la manette reste à portée de pouce
        val free = (h - w * stackedScreensRatio(Platform.NDS)).coerceIn(u * 196f, u * 300f)
        val at = { x: Dp, up: Dp, gw: Dp, gh: Dp -> Modifier.align(Alignment.TopStart).offset(x - gw / 2, h - up - gh / 2) }

        val row = free - u * 25f
        val shoulderW = u * 96f
        val shoulderH = u * 36f
        group("L", at(u * 60f, row, shoulderW, shoulderH)) {
            PadButton("L", EmuButton.L, shoulderW, shoulderH, if (azahar) azaharShoulder(true, shoulderH) else RoundedCornerShape(topStart = 20.dp, topEnd = 10.dp, bottomStart = 10.dp, bottomEnd = 10.dp), skin, haptics, onButton)
        }
        group("R", at(w - u * 60f, row, shoulderW, shoulderH)) {
            PadButton("R", EmuButton.R, shoulderW, shoulderH, if (azahar) azaharShoulder(false, shoulderH) else RoundedCornerShape(topStart = 10.dp, topEnd = 20.dp, bottomStart = 10.dp, bottomEnd = 10.dp), skin, haptics, onButton)
        }
        val pillW = u * 72f
        val pillH = u * 30f
        group("start", at(w / 2 - u * 41f, row, pillW, pillH)) {
            PadButton("START", EmuButton.START, pillW, pillH, RoundedCornerShape(50), skin, haptics, onButton)
        }
        group("select", at(w / 2 + u * 41f, row, pillW, pillH)) {
            PadButton("SELECT", EmuButton.SELECT, pillW, pillH, RoundedCornerShape(50), skin, haptics, onButton)
        }

        val cluster = (free - u * 60f).coerceIn(u * 132f, u * 150f)
        val middle = (free - u * 40f) / 2
        group("dpad", at(u * 12f + cluster / 2, middle, cluster, cluster)) { DpadCluster(cluster / 3, skin, haptics, onButton) }
        group("actions", at(w - u * 12f - cluster / 2, middle, cluster, cluster)) {
            Box(Modifier.size(cluster)) {
                val key: @Composable (String, EmuButton, Alignment) -> Unit = { label, b, side ->
                    PadButton(label, b, cluster * 0.34f, cluster * 0.34f, CircleShape, skin, haptics, onButton, Modifier.align(side))
                }
                key("X", EmuButton.X, Alignment.TopCenter)
                key("Y", EmuButton.Y, Alignment.CenterStart)
                key("A", EmuButton.A, Alignment.CenterEnd)
                key("B", EmuButton.B, Alignment.BottomCenter)
            }
        }
        // Au-dessus du bouton du menu
        group("ff", at(w / 2, middle + cluster / 2 - u * 24f, u * 58f, u * 30f)) {
            ToggleChip("▶▶", u * 58f, u * 30f, fastForward, skin, haptics, onFastForward)
        }
    }
}

@Composable
private fun DpadCluster(
    cell: Dp,
    skin: PadSkin,
    haptics: PadHaptics,
    onButton: (EmuButton, Boolean) -> Unit,
) {
    if (skin == PadSkin.AZAHAR) {
        AzaharDpad(cell * 3f, haptics, onButton)
        return
    }
    val palette = skinPalette(skin)
    val radius = (cell * 0.22f).coerceAtLeast(6.dp)
    Box(contentAlignment = Alignment.Center) {
        if (skin == PadSkin.CLASSIC_RETRO) {
            // Socle réaliste en creux sous la croix directionnelle
            Box(
                Modifier
                    .size(cell * 3.05f)
                    .background(
                        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Black.copy(alpha = 0.15f), Color.Transparent)),
                        CircleShape,
                    ),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            PadButton("▲", EmuButton.UP, cell, cell, RoundedCornerShape(topStart = radius, topEnd = radius, bottomStart = 4.dp, bottomEnd = 4.dp), skin, haptics, onButton)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PadButton("◀", EmuButton.LEFT, cell, cell, RoundedCornerShape(topStart = radius, bottomStart = radius, topEnd = 4.dp, bottomEnd = 4.dp), skin, haptics, onButton)
                // Centre de la croix directionnelle avec creux circulaire réaliste
                Box(
                    Modifier
                        .size(cell)
                        .background(palette.dpadCenter),
                    contentAlignment = Alignment.Center,
                ) {
                    if (skin != PadSkin.MINIMAL) {
                        Box(
                            Modifier
                                .size(cell * 0.56f)
                                .background(
                                    Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent)),
                                    CircleShape,
                                )
                                .border(1.dp, palette.border.copy(alpha = 0.25f), CircleShape),
                        )
                    }
                }
                PadButton("▶", EmuButton.RIGHT, cell, cell, RoundedCornerShape(topEnd = radius, bottomEnd = radius, topStart = 4.dp, bottomStart = 4.dp), skin, haptics, onButton)
            }
            PadButton("▼", EmuButton.DOWN, cell, cell, RoundedCornerShape(bottomStart = radius, bottomEnd = radius, topStart = 4.dp, topEnd = 4.dp), skin, haptics, onButton)
        }
    }
}

/** Les quatre boutons C, en losange. */
@Composable
private fun CButtons(size: Dp, skin: PadSkin, haptics: PadHaptics, onButton: (EmuButton, Boolean) -> Unit) {
    val button: @Composable (String, EmuButton) -> Unit = { label, b ->
        PadButton(label, b, size, size, CircleShape, skin, haptics, onButton, accent = n64Accent(b, skin))
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        button("▲", EmuButton.C_UP)
        Row(verticalAlignment = Alignment.CenterVertically) {
            button("◀", EmuButton.C_LEFT)
            Box(Modifier.size(size), contentAlignment = Alignment.Center) { Text("C", color = skinPalette(skin).glyph, fontSize = 15.sp, fontWeight = FontWeight.Bold) }
            button("▶", EmuButton.C_RIGHT)
        }
        button("▼", EmuButton.C_DOWN)
    }
}

/** Couleurs de la vraie manette de la N64 : A bleu, B vert, boutons C jaunes. Rien pour les habillages sans couleurs. */
private fun n64Accent(button: EmuButton, skin: PadSkin): Color? = if (skin == PadSkin.AZAHAR) when (button) {
    EmuButton.A -> Color(0xFF42A5F5)
    EmuButton.B -> Color(0xFF66BB6A)
    else -> Color(0xFFFFCA28)
} else actionAccent(
    when (button) {
        EmuButton.A -> EmuButton.X
        EmuButton.B -> EmuButton.Y
        else -> EmuButton.B
    },
    skin,
)

private data class SkinPalette(
    val faceTop: Color,
    val faceBottom: Color,
    val pressedTop: Color,
    val pressedBottom: Color,
    val border: Color,
    val borderPressed: Color,
    val glyph: Color,
    val glyphPressed: Color,
    val dpadCenter: Color,
    val baseRing: Color,
    val knobTop: Color,
    val knobBottom: Color,
    val useShadow: Boolean,
    val useGloss: Boolean,
)

private fun skinPalette(skin: PadSkin): SkinPalette = when (skin) {
    PadSkin.AZAHAR -> SkinPalette(
        faceTop = Color(0xFF424752),
        faceBottom = Color(0xFF21242B),
        pressedTop = Color(0xFF5F6878),
        pressedBottom = Color(0xFF343A46),
        border = Color(0xFF8B94A6),
        borderPressed = Color(0xFFD5E1FF),
        glyph = Color(0xFFF1F5FF),
        glyphPressed = Color.White,
        dpadCenter = Color(0xFF2B2F37),
        baseRing = Color(0xFF1A1D23),
        knobTop = Color(0xFF6B7382),
        knobBottom = Color(0xFF3D434E),
        useShadow = true,
        useGloss = true,
    )
    PadSkin.GLASS -> SkinPalette(
        faceTop = Color.White.copy(alpha = 0.28f),
        faceBottom = Color.White.copy(alpha = 0.08f),
        pressedTop = Color.White.copy(alpha = 0.65f),
        pressedBottom = Color.White.copy(alpha = 0.35f),
        border = Color.White.copy(alpha = 0.65f),
        borderPressed = Color.White,
        glyph = Color.White,
        glyphPressed = Color(0xFF111318),
        dpadCenter = Color.White.copy(alpha = 0.14f),
        baseRing = Color.White.copy(alpha = 0.12f),
        knobTop = Color.White.copy(alpha = 0.55f),
        knobBottom = Color.White.copy(alpha = 0.22f),
        useShadow = false,
        useGloss = true,
    )
    PadSkin.CLASSIC_RETRO -> SkinPalette(
        faceTop = Color(0xFF3E3F44),
        faceBottom = Color(0xFF1E1F23),
        pressedTop = Color(0xFF5A5C63),
        pressedBottom = Color(0xFF2D2E33),
        border = Color(0xFF70727A),
        borderPressed = Color.White,
        glyph = Color(0xFFEBECEE),
        glyphPressed = Color.White,
        dpadCenter = Color(0xFF26272B),
        baseRing = Color(0xFF191A1D),
        knobTop = Color(0xFF787B82),
        knobBottom = Color(0xFF47494E),
        useShadow = true,
        useGloss = true,
    )
    PadSkin.NEON -> SkinPalette(
        faceTop = Color(0xFF141824),
        faceBottom = Color(0xFF0A0C12),
        pressedTop = Color(0xFF00E5FF).copy(alpha = 0.45f),
        pressedBottom = Color(0xFF7C4DFF).copy(alpha = 0.45f),
        border = Color(0xFF00E5FF).copy(alpha = 0.85f),
        borderPressed = Color(0xFF80F3FF),
        glyph = Color(0xFF80F3FF),
        glyphPressed = Color.White,
        dpadCenter = Color(0xFF10131D),
        baseRing = Color(0xFF0C0F18),
        knobTop = Color(0xFF1E2A3D),
        knobBottom = Color(0xFF0E131D),
        useShadow = true,
        useGloss = false,
    )
    PadSkin.MINIMAL -> SkinPalette(
        faceTop = Color.White.copy(alpha = 0.10f),
        faceBottom = Color.White.copy(alpha = 0.10f),
        pressedTop = Color.White,
        pressedBottom = Color.White,
        border = Color.White.copy(alpha = 0.7f),
        borderPressed = Color.White,
        glyph = Color.White,
        glyphPressed = Color.Black,
        dpadCenter = Color.Transparent,
        baseRing = Color.White.copy(alpha = 0.08f),
        knobTop = Color.White.copy(alpha = 0.30f),
        knobBottom = Color.White.copy(alpha = 0.22f),
        useShadow = false,
        useGloss = false,
    )
}

/** Couleurs distinctives des boutons ABXY pour les skins Rétro / Néon. */
private fun actionAccent(button: EmuButton, skin: PadSkin): Color? = when (skin) {
    PadSkin.CLASSIC_RETRO -> when (button) {
        EmuButton.A -> Color(0xFFD32F2F)
        EmuButton.B -> Color(0xFFFBC02D)
        EmuButton.X -> Color(0xFF1976D2)
        EmuButton.Y -> Color(0xFF388E3C)
        else -> null
    }
    PadSkin.NEON -> when (button) {
        EmuButton.A -> Color(0xFFFF4081)
        EmuButton.B -> Color(0xFFFFD740)
        EmuButton.X -> Color(0xFF00E5FF)
        EmuButton.Y -> Color(0xFF69F0AE)
        else -> null
    }
    else -> null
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

/** Wii U : diamètre d'un stick, et hauteur de la croix ou des quatre boutons. */
private const val WII_U_STICK = 1.75f
private const val WII_U_CLUSTER = 2.4f

private data class PadStyle(val dpadScale: Float, val actionScale: Float)

private fun padStyle(platform: Platform) = when (platform) {
    Platform.GBC -> PadStyle(dpadScale = 1.1f, actionScale = 1.3f)
    Platform.GBA -> PadStyle(dpadScale = 1.0f, actionScale = 1.15f)
    Platform.NDS, Platform.N3DS, Platform.RPGM -> PadStyle(dpadScale = 0.9f, actionScale = 0.9f)
    Platform.N64 -> PadStyle(dpadScale = 0.62f, actionScale = 1.05f)
    Platform.WIIU -> PadStyle(dpadScale = 0.76f, actionScale = WII_U_CLUSTER / 3f)
}

/** N64 : taille d'un bouton C. */
private const val N64_C_BUTTON = 0.68f

/** Taille de la manette, réduite si besoin : avec deux sticks, la croix et quatre boutons, elle se toucherait sur un petit téléphone. */
fun fittingPadSize(platform: Platform, sizePercent: Int, widthDp: Int, heightDp: Int, portrait: Boolean): Int {
    if (platform == Platform.N64) {
        // Couché, le stick et la croix montent jusque sous L et Z
        val fit = if (portrait) (widthDp - 48) / 4.2f else (heightDp - 62) / 5.3f
        return minOf(sizePercent, (fit / 56f * 100).toInt())
    }
    if (platform != Platform.WIIU) return sizePercent
    val unit = if (portrait) (widthDp - 60) / 4.9f else (heightDp - 58) / 5.5f
    return minOf(sizePercent, (unit / 56f * 100).toInt())
}

fun virtualPadBottomHeight(platform: Platform, sizePercent: Int): Dp {
    val unit = 56.dp * (sizePercent / 100f)
    val style = padStyle(platform)
    val actions = when {
        EmuButton.X in platform.buttons -> unit * style.actionScale * 3f
        platform == Platform.N64 -> unit * (style.actionScale * 1.55f + N64_C_BUTTON * 3f) + 10.dp
        else -> unit * style.actionScale * 1.55f
    }
    val left = if (platform == Platform.N3DS || platform == Platform.N64) unit * 2.05f + 10.dp + unit * 0.62f * 3f else unit * style.dpadScale * 3f
    val cluster = maxOf(left, actions) + if (platform == Platform.WIIU) unit * WII_U_STICK + 10.dp else 0.dp
    return cluster + unit * 0.55f + 12.dp + 16.dp * 2
}

fun virtualPadTopHeight(platform: Platform, sizePercent: Int): Dp {
    val unit = 56.dp * (sizePercent / 100f)
    return when {
        platform == Platform.RPGM || EmuButton.ZL in platform.buttons -> unit * (0.9f + 0.62f) + 16.dp * 2
        EmuButton.L in platform.buttons -> unit * 0.78f + 16.dp * 2
        else -> 0.dp
    }
}

/** Suit un doigt : sa place tant qu'il est posé, puis null ; null aussi si la manette disparaît sous le doigt. */
internal suspend fun PointerInputScope.trackFinger(onMove: (Offset?) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false)
    try {
        onMove(down.position)
        while (true) {
            val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
            if (!change.pressed) break
            change.consume()
            onMove(change.position)
        }
    } finally {
        onMove(null)
    }
}

/** Une touche : enfoncée tant que le doigt reste dessus. Relâchée aussi si le menu s'ouvre entre-temps. */
@Composable
private fun Modifier.padPress(key: Any, haptics: PadHaptics, onPress: (Boolean) -> Unit): Modifier {
    val send by rememberUpdatedState(onPress)
    val haptic by rememberUpdatedState(haptics)
    return pointerInput(key) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            haptic.press()
            try {
                send(true)
                waitForUpOrCancellation()
            } finally {
                send(false)
            }
        }
    }
}

@Composable
private fun PadButton(
    label: String,
    button: EmuButton,
    width: Dp,
    height: Dp,
    shape: Shape,
    skin: PadSkin,
    haptics: PadHaptics,
    onButton: (EmuButton, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = actionAccent(button, skin),
) {
    var pressed by remember { mutableStateOf(false) }
    val press = Modifier.padPress(button, haptics) { pressed = it; onButton(button, it) }
    if (skin == PadSkin.AZAHAR) {
        AzaharFace(label, width, height, shape, pressed, modifier.then(press), accent)
        return
    }
    val palette = skinPalette(skin)

    val topCol = when {
        pressed && skin == PadSkin.CLASSIC_RETRO && accent != null -> accent.copy(alpha = 0.95f)
        pressed -> palette.pressedTop
        skin == PadSkin.CLASSIC_RETRO && accent != null -> accent.copy(alpha = 0.85f)
        else -> palette.faceTop
    }
    val botCol = when {
        pressed && skin == PadSkin.CLASSIC_RETRO && accent != null -> accent.copy(alpha = 0.65f)
        pressed -> palette.pressedBottom
        skin == PadSkin.CLASSIC_RETRO && accent != null -> Color.Black.copy(alpha = 0.35f).compositeOver(accent)
        else -> palette.faceBottom
    }
    val borderCol = when {
        pressed && accent != null -> accent
        pressed -> palette.borderPressed
        skin == PadSkin.NEON && accent != null -> accent.copy(alpha = 0.9f)
        else -> palette.border
    }
    val textCol = when {
        pressed -> palette.glyphPressed
        skin == PadSkin.CLASSIC_RETRO && button == EmuButton.B -> Color(0xFF1F1B0E)
        skin == PadSkin.NEON && accent != null -> accent
        else -> palette.glyph
    }

    val isPill = button == EmuButton.SELECT || button == EmuButton.START
    Box(
        modifier
            .size(width, height)
            .graphicsLayer {
                scaleX = if (pressed) 0.93f else 1f
                scaleY = if (pressed) 0.93f else 1f
                translationY = if (pressed && palette.useShadow) 2.dp.toPx() else 0f
            }
            .then(if (palette.useShadow && !pressed) Modifier.shadow(6.dp, shape, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topCol, botCol)), shape)
            .border(if (skin == PadSkin.NEON) 2.dp else 1.5.dp, borderCol, shape)
            .then(press),
        contentAlignment = Alignment.Center,
    ) {
        if (palette.useGloss) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxSize(0.9f)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = if (pressed) 0.14f else 0.24f),
                            0.45f to Color.Transparent,
                        ),
                        shape,
                    ),
            )
        }
        Text(
            label,
            color = textCol,
            fontSize = if (label == "+" || label == "−") 18.sp else if (isPill) 10.sp else 14.sp,
            fontWeight = if (skin == PadSkin.MINIMAL) FontWeight.Normal else FontWeight.Bold,
            letterSpacing = if (isPill) 0.8.sp else 0.sp,
        )
    }
}

private fun Color.compositeOver(background: Color): Color {
    val a = alpha + background.alpha * (1f - alpha)
    if (a == 0f) return Color.Transparent
    return Color(
        red = (red * alpha + background.red * background.alpha * (1f - alpha)) / a,
        green = (green * alpha + background.green * background.alpha * (1f - alpha)) / a,
        blue = (blue * alpha + background.blue * background.alpha * (1f - alpha)) / a,
        alpha = a,
    )
}

@Composable
private fun CirclePad(
    size: Dp,
    skin: PadSkin,
    haptics: PadHaptics,
    onAnalog: (Float, Float) -> Unit,
    label: String? = null,
    /** Stick cliquable : toucher deux fois et garder le doigt posé l'enfonce, tout en laissant le pousser. */
    onClick: ((Boolean) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val haptic by rememberUpdatedState(haptics)
    val currentCallback by rememberUpdatedState(onAnalog)
    var knob by remember { mutableStateOf(Offset.Zero) }
    // Azahar : le stick entier vient se centrer sous le doigt, et retourne à sa place une fois lâché
    var shift by remember { mutableStateOf(Offset.Zero) }
    val currentClick by rememberUpdatedState(onClick)
    var active by remember { mutableStateOf(false) }
    val palette = skinPalette(skin)
    val azahar = skin == PadSkin.AZAHAR
    val knobSize = size * if (azahar) AZAHAR_KNOB else 0.48f
    val maxTravelPx = with(density) { (if (azahar) size / 2f else (size - knobSize) / 2f).toPx() }.coerceAtLeast(1f)
    // Un menu qui s'ouvre pendant qu'on pousse le stick ne doit pas le laisser poussé
    DisposableEffect(Unit) { onDispose { currentCallback(0f, 0f) } }

    Box(
        Modifier
            .size(size)
            .then(
                if (azahar) Modifier.drawBehind { translate(shift.x, shift.y) { drawAzaharStickBase() } }
                else Modifier
                    .then(if (palette.useShadow) Modifier.shadow(6.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
                    .background(
                        Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.5f), palette.baseRing)),
                        CircleShape,
                    )
                    .border(
                        width = if (skin == PadSkin.NEON) 2.dp else 1.8.dp,
                        color = if (active) palette.borderPressed else palette.border.copy(alpha = 0.85f),
                        shape = CircleShape,
                    )
            )
            .pointerInput(azahar, maxTravelPx) {
                var lastTap = Long.MIN_VALUE / 2
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val clicked = currentClick != null && down.uptimeMillis - lastTap < 280
                    var still = true
                    var end = down.uptimeMillis
                    if (clicked) currentClick?.invoke(true)
                    active = true
                    haptic.press()
                    val middle = Offset(this.size.width / 2f, this.size.height / 2f)
                    val center = if (azahar) down.position else middle
                    shift = center - middle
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
                        end = change.uptimeMillis
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) still = false
                        if (change.pressed) {
                            change.consume()
                            update(change.position)
                        }
                    } while (change.pressed)
                    active = false
                    knob = Offset.Zero
                    shift = Offset.Zero
                    currentCallback(0f, 0f)
                    if (clicked) currentClick?.invoke(false)
                    lastTap = if (still && !clicked && end - down.uptimeMillis < 220) end else Long.MIN_VALUE / 2
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Anneau guide subtil façon vraie 3DS
        if (skin != PadSkin.MINIMAL && !azahar) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    color = palette.border.copy(alpha = 0.22f),
                    radius = this.size.minDimension * 0.36f,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }
        }
        // Chapeau caoutchouc du Circle Pad (avec stries concentriques réalistes)
        Box(
            Modifier
                .offset(
                    x = with(density) { (shift.x + knob.x).toDp() },
                    y = with(density) { (shift.y + knob.y).toDp() },
                )
                .size(knobSize)
                .then(
                    if (azahar) Modifier.drawBehind { drawAzaharStickKnob(active) }
                    else Modifier
                        .then(if (palette.useShadow) Modifier.shadow(8.dp, CircleShape) else Modifier)
                        .background(
                            Brush.radialGradient(
                                listOf(
                                    if (active) palette.pressedTop else palette.knobTop,
                                    if (active) palette.pressedBottom else palette.knobBottom,
                                ),
                            ),
                            CircleShape,
                        )
                        .border(1.5.dp, if (active) palette.borderPressed else palette.border, CircleShape)
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (label != null) Text(label, color = if (azahar) (if (active) Color.White else Color.Black).copy(alpha = 0.75f) else palette.glyph.copy(alpha = 0.8f), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            if (skin != PadSkin.MINIMAL && !azahar) {
                Canvas(Modifier.fillMaxSize()) {
                    val r = this.size.minDimension / 2f
                    drawCircle(
                        color = Color.White.copy(alpha = if (active) 0.28f else 0.14f),
                        radius = r * 0.72f,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                    drawCircle(
                        color = Color.Black.copy(alpha = 0.25f),
                        radius = r * 0.44f,
                        style = Stroke(width = 1.dp.toPx()),
                    )
                }
            }
        }
    }
}

private const val RETROK_BACKSPACE = 8
private const val RETROK_RETURN = 13
private const val RETROK_ESCAPE = 27

@Composable
private fun KeyButton(
    label: String,
    retroKey: Int,
    width: Dp,
    height: Dp,
    shape: Shape,
    skin: PadSkin,
    haptics: PadHaptics,
    onKey: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pressed by remember { mutableStateOf(false) }
    val press = Modifier.padPress(retroKey, haptics) { pressed = it; onKey(retroKey, it) }
    if (skin == PadSkin.AZAHAR) {
        AzaharFace(label, width, height, shape, pressed, modifier.then(press))
        return
    }
    val palette = skinPalette(skin)
    val accent = when (retroKey) {
        RETROK_RETURN -> Color(0xFF4CAF50)
        RETROK_ESCAPE -> Color(0xFFEF5350)
        RETROK_BACKSPACE -> Color(0xFFFFB300)
        else -> null
    }
    val topCol = if (pressed) palette.pressedTop else palette.faceTop
    val botCol = if (pressed) palette.pressedBottom else palette.faceBottom
    val borderCol = when {
        pressed && accent != null -> accent
        pressed -> palette.borderPressed
        skin != PadSkin.MINIMAL && accent != null -> accent.copy(alpha = 0.8f)
        else -> palette.border
    }
    val textCol = when {
        pressed -> palette.glyphPressed
        skin != PadSkin.MINIMAL && skin != PadSkin.GLASS && accent != null -> accent
        else -> palette.glyph
    }
    Box(
        modifier
            .size(width, height)
            .graphicsLayer {
                scaleX = if (pressed) 0.93f else 1f
                scaleY = if (pressed) 0.93f else 1f
                translationY = if (pressed && palette.useShadow) 2.dp.toPx() else 0f
            }
            .then(if (palette.useShadow && !pressed) Modifier.shadow(6.dp, shape, ambientColor = Color.Black, spotColor = Color.Black) else Modifier)
            .clip(shape)
            .background(Brush.verticalGradient(listOf(topCol, botCol)), shape)
            .border(if (skin == PadSkin.NEON) 2.dp else 1.5.dp, borderCol, shape)
            .then(press),
        contentAlignment = Alignment.Center,
    ) {
        if (palette.useGloss) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxSize(0.9f)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = if (pressed) 0.14f else 0.24f),
                            0.45f to Color.Transparent,
                        ),
                        shape,
                    ),
            )
        }
        Text(
            label,
            color = textCol,
            fontSize = 11.sp,
            fontWeight = if (skin == PadSkin.MINIMAL) FontWeight.Normal else FontWeight.Bold,
            letterSpacing = 0.6.sp,
        )
    }
}

@Composable
private fun ToggleChip(label: String, width: Dp, height: Dp, active: Boolean, skin: PadSkin, haptics: PadHaptics, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    val click by rememberUpdatedState(onClick)
    val haptic by rememberUpdatedState(haptics)
    val tap = Modifier.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            haptic.press()
            if (waitForUpOrCancellation() != null) click()
        }
    }
    if (skin == PadSkin.AZAHAR) {
        AzaharFace(label, width, height, shape, active, tap)
        return
    }
    val palette = skinPalette(skin)
    Box(
        Modifier
            .size(width, height)
            .clip(shape)
            .background(
                if (active) Brush.verticalGradient(listOf(palette.pressedTop, palette.pressedBottom))
                else Brush.verticalGradient(listOf(palette.faceTop, palette.faceBottom)),
                shape,
            )
            .border(1.5.dp, if (active) palette.borderPressed else palette.border, shape)
            .then(tap),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (active) palette.glyphPressed else palette.glyph,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
