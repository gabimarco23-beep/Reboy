package com.reboy.ui.game

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.reboy.core.EmuButton
import kotlin.math.abs
import kotlin.math.hypot

/*
 * Habillage Azahar : touches gris clair translucides à lettres noires (le jeu reste visible dessous),
 * croix d'une seule pièce et stick à cuvette sombre et chapeau bombé. Redessiné ici, sans image.
 * Sous le doigt tout s'inverse, comme dans Azahar : touche noire, lettre blanche.
 */

private val Face = Color(0xFFDEDEDE)
private val Ink = Color(0xFF111111)
private val PressedFace = Color(0xFF151515)
private val PressedInk = Color(0xFFEAEAEA)

/** Transparence des faces : 0,5 comme Azahar au réglage d'origine (60 %), plus pleines au-delà. */
val LocalAzaharFace = compositionLocalOf { 0.5f }

fun azaharFaceAlpha(opacity: Float) = 0.5f + ((opacity - 0.6f) / 0.4f).coerceIn(0f, 1f) * 0.25f

/** L'habillage est déjà translucide : le réglage d'opacité ne l'efface qu'en dessous de 60 %. */
fun azaharLayerAlpha(opacity: Float) = (opacity / 0.6f).coerceIn(0f, 1f)

private fun faceBrush(alpha: Float, pressed: Boolean, tint: Color?, height: Float): Brush {
    val normal = if (tint == null) Face else lerp(Face, tint, 0.55f)
    val base = if (pressed) lerp(PressedFace, normal, if (tint == null) 0f else 0.12f) else normal
    // Une touche noire se verrait mal sur une image sombre : un peu plus pleine
    val a = if (pressed) (alpha + 0.25f).coerceAtMost(0.95f) else alpha
    if (pressed) return Brush.verticalGradient(listOf(base.copy(alpha = a), base.copy(alpha = a)), endY = height)
    return Brush.verticalGradient(
        0f to lerp(base, Color.White, 0.35f).copy(alpha = a),
        0.5f to base.copy(alpha = a),
        1f to lerp(base, Color.Black, 0.18f).copy(alpha = a),
        endY = height,
    )
}

/** Fin liseré clair en haut, sombre en bas : la touche a une épaisseur. */
private fun rimBrush(height: Float) = Brush.verticalGradient(
    0f to Color.White.copy(alpha = 0.38f),
    0.5f to Color.White.copy(alpha = 0.06f),
    1f to Color.Black.copy(alpha = 0.35f),
    endY = height,
)

/** Forme des gâchettes : le coin extérieur suit l'arrondi de la console. */
fun azaharShoulder(left: Boolean, height: Dp): Shape {
    val round = height * 0.92f
    return RoundedCornerShape(topStart = if (left) round else 5.dp, topEnd = if (left) 5.dp else round, bottomStart = 5.dp, bottomEnd = 5.dp)
}

@Composable
fun AzaharFace(label: String, width: Dp, height: Dp, shape: Shape, pressed: Boolean, modifier: Modifier = Modifier, tint: Color? = null) {
    val alpha = LocalAzaharFace.current
    Box(
        modifier
            .size(width, height)
            .drawWithCache {
                val outline = shape.createOutline(size, layoutDirection, this)
                val face = faceBrush(alpha, pressed, tint, size.height)
                val rim = rimBrush(size.height)
                onDrawBehind {
                    drawOutline(outline, face)
                    drawOutline(outline, rim, style = Stroke(1.dp.toPx()))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // Taille tirée de la touche, pas de la taille du texte d'Android : SELECT doit tenir dans son rond
        val fontSize = with(LocalDensity.current) { minOf(height * 0.56f, width * 0.9f / (0.64f * label.length.coerceAtLeast(1))).toSp() }
        Text(label, color = (if (pressed) PressedInk else Ink).copy(alpha = 0.92f), fontSize = fontSize, lineHeight = fontSize, maxLines = 1, softWrap = false)
    }
}

private val DIRECTIONS = listOf(EmuButton.UP, EmuButton.DOWN, EmuButton.LEFT, EmuButton.RIGHT)

/** Directions poussées selon la place du doigt ; deux à la fois dans les diagonales. */
internal fun dpadDirections(dx: Float, dy: Float, size: Float): Set<EmuButton> {
    if (hypot(dx, dy) < size * 0.1f) return emptySet()
    return buildSet {
        if (abs(dx) > abs(dy) * 0.42f) add(if (dx < 0) EmuButton.LEFT else EmuButton.RIGHT)
        if (abs(dy) > abs(dx) * 0.42f) add(if (dy < 0) EmuButton.UP else EmuButton.DOWN)
    }
}

/** Croix d'une seule pièce : le doigt glisse d'une direction à l'autre sans se relever. */
@Composable
fun AzaharDpad(size: Dp, haptics: PadHaptics, onButton: (EmuButton, Boolean) -> Unit) {
    var held by remember { mutableStateOf(emptySet<EmuButton>()) }
    val send by rememberUpdatedState(onButton)
    val haptic by rememberUpdatedState(haptics)
    val alpha = LocalAzaharFace.current
    Canvas(
        Modifier
            .size(size)
            .pointerInput(Unit) {
                trackFinger { at ->
                    val next = if (at == null) emptySet() else dpadDirections(at.x - this.size.width / 2f, at.y - this.size.height / 2f, this.size.width.toFloat())
                    if (next != held) {
                        if ((next - held).isNotEmpty()) haptic.press()
                        DIRECTIONS.forEach { if ((it in held) != (it in next)) send(it, it in next) }
                        held = next
                    }
                }
            },
    ) {
        val s = this.size.width
        val arm = s * 0.32f
        val near = (s - arm) / 2f
        val round = CornerRadius(s * 0.05f)
        val cross = Path.combine(
            PathOperation.Union,
            Path().apply { addRoundRect(RoundRect(Rect(near, 0f, near + arm, s), round)) },
            Path().apply { addRoundRect(RoundRect(Rect(0f, near, s, near + arm), round)) },
        )
        // Poussée, la croix entière devient noire et seuls les traits des directions tenues s'allument
        val pushed = held.isNotEmpty()
        drawPath(cross, faceBrush(alpha, pushed, null, s))
        drawPath(cross, rimBrush(s), style = Stroke(1.dp.toPx()))
        // Un trait gravé au milieu de chaque branche
        val long = s * 0.13f
        val thin = s * 0.045f
        val mid = s / 2f
        val far = near / 2f + s * 0.015f
        fun mark(d: EmuButton, cx: Float, cy: Float, w: Float, h: Float) {
            val color = if (!pushed) Ink.copy(alpha = 0.92f) else PressedInk.copy(alpha = if (d in held) 0.92f else 0.35f)
            drawRect(color, Offset(cx - w / 2, cy - h / 2), Size(w, h))
        }
        mark(EmuButton.UP, mid, far, thin, long)
        mark(EmuButton.DOWN, mid, s - far, thin, long)
        mark(EmuButton.LEFT, far, mid, long, thin)
        mark(EmuButton.RIGHT, s - far, mid, long, thin)
    }
}

/** Diamètre du chapeau du stick, par rapport à la cuvette. */
const val AZAHAR_KNOB = 0.645f

/** Cuvette du stick : noire au fond, plus claire vers le bord. */
fun DrawScope.drawAzaharStickBase() {
    val r = size.minDimension / 2f
    drawCircle(
        Brush.radialGradient(
            0f to Color(0xFF101010), 0.62f to Color(0xFF121212), 0.93f to Color(0xFF363636), 1f to Color(0xFF2A2A2A),
            center = center, radius = r,
        ),
        r, alpha = 0.92f,
    )
    drawCircle(Brush.verticalGradient(listOf(Color(0xFF242424), Color(0xFF585858))), r * 0.975f, style = Stroke(r * 0.05f))
}

/** Chapeau bombé : bord biseauté éclairé d'en haut, dessus en léger creux. Sous le doigt : noir, cerclé de clair. */
fun DrawScope.drawAzaharStickKnob(active: Boolean) {
    val r = size.minDimension / 2f
    drawCircle(Brush.radialGradient(0.8f to Color.Black.copy(alpha = 0.55f), 1f to Color.Transparent, center = center, radius = r * 1.15f), r * 1.15f)
    if (active) {
        drawCircle(Color(0xFF060606), r, alpha = 0.95f)
        drawCircle(PressedInk, r * 0.81f, alpha = 0.85f, style = Stroke(r * 0.07f))
        return
    }
    drawCircle(Brush.verticalGradient(listOf(Color(0xFF757575), Color(0xFF545454), Color(0xFF353333))), r)
    drawCircle(
        Brush.linearGradient(
            listOf(Color(0xFF4E4E4E), Color(0xFF6A6A6A)),
            start = Offset(size.width * 0.2f, size.height * 0.1f), end = Offset(size.width * 0.7f, size.height * 0.95f),
        ),
        r * 0.85f,
    )
}
