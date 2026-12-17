package com.reboy.ui.components

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import com.reboy.data.BackgroundStyle
import kotlin.math.sin

/** Temps écoulé en millisecondes, mis à jour à chaque image. */
@Composable
private fun rememberElapsedMillis(): Long {
    var elapsed by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        val start = withFrameMillis { it }
        while (true) {
            withFrameMillis { elapsed = it - start }
        }
    }
    return elapsed
}

/**
 * Fond animé du mode ReBoy. Par défaut ([BackgroundStyle.CUBES]) le nom REBOY se construit
 * cube par cube, en pixels, puis se défait et recommence.
 */
@Composable
fun AnimatedBackground(style: BackgroundStyle, customImage: Uri?, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(Color.Black)) {
        when (style) {
            BackgroundStyle.CUBES -> CubeLogoBackground()
            BackgroundStyle.GRID -> GridBackground()
            BackgroundStyle.STARS -> StarsBackground()
            BackgroundStyle.CUSTOM_IMAGE -> CustomImageBackground(customImage)
            BackgroundStyle.NONE -> Unit
        }
        // Voile pour garder les textes lisibles
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.85f))),
            ),
        )
    }
}

private const val CUBE_STAGGER_MS = 45L
private const val CUBE_FALL_MS = 420L
private const val HOLD_MS = 9000L
private const val FADE_MS = 900L

@Composable
private fun CubeLogoBackground() {
    val word = "REBOY"
    // Ordre de construction : colonne par colonne, de bas en haut, comme des cubes qu'on empile
    val cells = remember { PixelFont.cells(word).sortedWith(compareBy({ it.first }, { -it.second })) }
    val columns = PixelFont.columns(word)
    val buildMs = cells.size * CUBE_STAGGER_MS + CUBE_FALL_MS
    val cycle = buildMs + HOLD_MS + FADE_MS
    val elapsed = rememberElapsedMillis()

    Canvas(Modifier.fillMaxSize()) {
        val t = elapsed % cycle
        val cell = minOf(size.width * 0.72f / columns, size.height * 0.34f / PixelFont.HEIGHT)
        val depth = cell * 0.28f
        val ox = (size.width - cell * columns) / 2
        val oy = size.height * 0.30f
        val fade = if (t > buildMs + HOLD_MS) 1f - (t - buildMs - HOLD_MS).toFloat() / FADE_MS else 1f
        val float = if (t > buildMs) sin((t - buildMs) / 900.0).toFloat() * cell * 0.06f else 0f

        cells.forEachIndexed { index, (cx, cy) ->
            val startAt = index * CUBE_STAGGER_MS
            if (t < startAt) return@forEachIndexed
            val p = ((t - startAt).toFloat() / CUBE_FALL_MS).coerceIn(0f, 1f)
            val eased = 1f - (1f - p) * (1f - p) * (1f - p)
            val targetY = oy + cy * cell
            val y = targetY - (1f - eased) * size.height * 0.5f + float
            val x = ox + cx * cell
            drawCube(x, y, cell * 0.92f, depth, alpha = eased * fade.coerceIn(0f, 1f))
        }
    }
}

private fun DrawScope.drawCube(x: Float, y: Float, s: Float, d: Float, alpha: Float) {
    // Face du dessus
    val top = Path().apply {
        moveTo(x, y); lineTo(x + d, y - d); lineTo(x + s + d, y - d); lineTo(x + s, y); close()
    }
    drawPath(top, Color(0xFFBDBDBD), alpha = alpha)
    // Face de droite
    val side = Path().apply {
        moveTo(x + s, y); lineTo(x + s + d, y - d); lineTo(x + s + d, y + s - d); lineTo(x + s, y + s); close()
    }
    drawPath(side, Color(0xFF5E5E5E), alpha = alpha)
    // Face avant
    drawRect(Color.White, Offset(x, y), Size(s, s), alpha = alpha)
}

@Composable
private fun GridBackground() {
    val elapsed = rememberElapsedMillis()
    Canvas(Modifier.fillMaxSize()) {
        val horizon = size.height * 0.45f
        val lineColor = Color.White.copy(alpha = 0.18f)
        val shift = (elapsed % 2000L) / 2000f
        for (i in 0..14) {
            val z = ((i + shift) / 14f)
            val y = horizon + (size.height - horizon) * z * z
            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = 2f)
        }
        val cx = size.width / 2
        for (i in -12..12) {
            drawLine(lineColor, Offset(cx + i * size.width * 0.02f, horizon), Offset(cx + i * size.width * 0.18f, size.height), strokeWidth = 2f)
        }
    }
}

@Composable
private fun StarsBackground() {
    val elapsed = rememberElapsedMillis()
    val stars = remember { List(90) { i -> Triple((i * 73 % 100) / 100f, (i * 37 % 100) / 100f, 1 + i % 3) } }
    Canvas(Modifier.fillMaxSize()) {
        stars.forEach { (sx, sy, speed) ->
            val y = ((sy + elapsed / 20000f * speed) % 1f) * size.height
            val px = 3f * speed
            drawRect(Color.White.copy(alpha = 0.25f * speed), Offset(sx * size.width, y), Size(px, px))
        }
    }
}

@Composable
private fun CustomImageBackground(uri: Uri?) {
    val image by rememberUriImage(uri, maxSize = 1600)
    val elapsed = rememberElapsedMillis()
    image?.let {
        val zoom = 1.05f + sin(elapsed / 6000.0).toFloat() * 0.05f
        Image(it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().scale(zoom))
    }
}
