package com.reboy.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reboy.core.Game
import com.reboy.ui.theme.PixelTitle
import com.reboy.ui.theme.ReBoyColors

/**
 * Forme « cartouche » propre à ReBoy : coins arrondis et coin haut droit coupé en biais,
 * comme une vraie cartouche de console portable.
 */
class CartridgeShape(private val cut: Dp = 18.dp, private val corner: Dp = 10.dp) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val c = with(density) { cut.toPx() }.coerceAtMost(size.minDimension / 3f)
        val r = with(density) { corner.toPx() }.coerceAtMost(size.minDimension / 4f)
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(r, 0f)
            lineTo(w - c, 0f)
            lineTo(w, c)
            lineTo(w, h - r)
            quadraticBezierTo(w, h, w - r, h)
            lineTo(r, h)
            quadraticBezierTo(0f, h, 0f, h - r)
            lineTo(0f, r)
            quadraticBezierTo(0f, 0f, r, 0f)
            close()
        }
        return Outline.Generic(path)
    }
}

/**
 * Carte de jeu en forme de cartouche : rainures en haut, étiquette (jaquette) au centre,
 * bandeau console en bas. [highlight] (0 à 1) éclaircit le bord quand la carte est mise en avant.
 */
@Composable
fun CartridgeCard(
    game: Game,
    modifier: Modifier = Modifier,
    highlight: Float = 0f,
    badge: String? = null,
    compact: Boolean = false,
) {
    val shape = CartridgeShape(cut = if (compact) 14.dp else 22.dp, corner = if (compact) 8.dp else 12.dp)
    val border = lerpColor(ReBoyColors.Line, Color.White, highlight)
    Column(
        modifier
            .clip(shape)
            .background(lerpColor(ReBoyColors.SurfaceHigh, Color(0xFF242424), highlight))
            .border(if (highlight > 0.5f) 3.dp else 1.dp, border, shape)
            .padding(if (compact) 7.dp else 12.dp),
    ) {
        // Rainures de prise en main
        Canvas(Modifier.fillMaxWidth(0.55f).height(if (compact) 8.dp else 12.dp)) {
            val lines = 3
            val gap = size.height / lines
            repeat(lines) { i ->
                drawRect(
                    ReBoyColors.Line,
                    topLeft = Offset(0f, i * gap),
                    size = Size(size.width, gap * 0.45f),
                )
            }
        }
        Spacer(Modifier.height(if (compact) 5.dp else 8.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            GameCover(game, Modifier.fillMaxWidth().aspectRatio(1f), showTitle = true)
            if (badge != null) {
                Text(
                    badge,
                    style = PixelTitle.copy(fontSize = if (compact) 9.sp else 11.sp, letterSpacing = 1.sp),
                    color = Color.Black,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(6.dp)
                        .background(Color.White, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Spacer(Modifier.height(if (compact) 5.dp else 10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformChip(game.platform.displayName, small = compact)
            Spacer(Modifier.weight(1f))
            if (game.favorite) {
                Icon(Icons.Filled.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(if (compact) 14.dp else 18.dp))
            }
        }
    }
}

/** Petite pastille noire et blanche avec le nom de la console, en police pixel. */
@Composable
fun PlatformChip(text: String, small: Boolean = false, inverted: Boolean = false) {
    Text(
        text,
        style = PixelTitle.copy(fontSize = if (small) 9.sp else 11.sp, letterSpacing = 2.sp),
        color = if (inverted) Color.Black else Color.White,
        modifier = Modifier
            .border(1.dp, if (inverted) Color.Black else Color.White, RoundedCornerShape(3.dp))
            .background(if (inverted) Color.White else Color.Transparent, RoundedCornerShape(3.dp))
            .padding(horizontal = if (small) 5.dp else 7.dp, vertical = 1.dp),
    )
}

/** Rangée de petits cubes : position dans une liste (le cube courant est plus long et blanc). */
@Composable
fun PixelPageIndicator(count: Int, current: Int, modifier: Modifier = Modifier, max: Int = 15) {
    if (count <= 1) return
    // Fenêtre glissante pour les grandes bibliothèques
    val start = (current - max / 2).coerceIn(0, (count - max).coerceAtLeast(0))
    val end = (start + max).coerceAtMost(count)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        for (i in start until end) {
            val selected = i == current
            Box(
                Modifier
                    .padding(horizontal = 3.dp)
                    .width(if (selected) 22.dp else 7.dp)
                    .height(7.dp)
                    .background(if (selected) Color.White else ReBoyColors.Line, RoundedCornerShape(1.dp)),
            )
        }
    }
}

internal fun lerpColor(a: Color, b: Color, t: Float): Color {
    val f = t.coerceIn(0f, 1f)
    return Color(
        red = a.red + (b.red - a.red) * f,
        green = a.green + (b.green - a.green) * f,
        blue = a.blue + (b.blue - a.blue) * f,
        alpha = a.alpha + (b.alpha - a.alpha) * f,
    )
}

/** Style de titre en police pixel à une taille donnée. */
fun pixelStyle(size: Int): TextStyle = PixelTitle.copy(fontSize = size.sp)
