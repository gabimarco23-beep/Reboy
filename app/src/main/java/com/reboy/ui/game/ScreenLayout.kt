package com.reboy.ui.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import com.reboy.core.Platform
import com.reboy.data.NdsLayout
import com.reboy.data.ScaleMode
import kotlin.math.floor
import kotlin.math.min

/** Où dessiner chaque écran de la console : (zone source dans l'image, zone à l'écran). */
data class ScreenPart(val src: Rect, val dst: Rect, val pixelScale: Float, val isTouchScreen: Boolean)

/**
 * Calcule la position des écrans selon la console, la mise à l'échelle et (NDS) la disposition.
 * [swap] = inverser les deux écrans NDS (l'écran du bas devient le premier / le grand).
 */
fun computeLayout(
    platform: Platform,
    area: Size,
    scale: ScaleMode,
    layout: NdsLayout,
    swap: Boolean = false,
    srcWidth: Int = platform.frameWidth,
    srcHeight: Int = platform.frameHeight,
    /** NDS et 3DS debout : voir [stackedLayout]. [alignTop] = contre le haut, la manette tactile étant dessous. */
    stacked: Boolean = false,
    alignTop: Boolean = false,
    /** Hauteur à laisser libre sous les écrans pour la manette, en pixels. */
    reserve: Float = 0f,
): List<ScreenPart> {
    val w = srcWidth.toFloat()
    val h = srcHeight.toFloat()
    if (!platform.isDualScreen) {
        val dst = fit(w, h, Rect(Offset.Zero, area), scale)
        return listOf(ScreenPart(Rect(0f, 0f, w, h), dst, dst.width / w, false))
    }
    val sh = h / 2 // une moitié = un écran (NDS : 256 × 192, 3DS : haut 400 × 240, bas 320 × 240 centré, × facteur de résolution)
    val top = Rect(0f, 0f, w, sh)
    val bottom = if (platform == Platform.N3DS) {
        val bw = w * 320f / 400f
        val bx = (w - bw) / 2f
        Rect(bx, sh, bx + bw, h)
    } else {
        Rect(0f, sh, w, h)
    }
    // « premier » écran = celui du haut, ou celui du bas si les écrans sont inversés
    val first = if (swap) bottom else top
    val second = if (swap) top else bottom
    val firstTouch = swap
    val full = Rect(Offset.Zero, area)
    if (stacked) return stackedLayout(first, second, firstTouch, area, alignTop, reserve)
    return when (layout) {
        NdsLayout.VERTICAL -> {
            val blockW = maxOf(first.width, second.width)
            val blockH = first.height + second.height
            val block = fit(blockW, blockH, full, scale)
            val s = block.width / blockW
            val firstW = first.width * s
            val firstH = first.height * s
            val secondW = second.width * s
            val secondH = second.height * s
            listOf(
                ScreenPart(first, Rect(block.left + (block.width - firstW) / 2f, block.top, block.left + (block.width + firstW) / 2f, block.top + firstH), s, firstTouch),
                ScreenPart(second, Rect(block.left + (block.width - secondW) / 2f, block.top + firstH, block.left + (block.width + secondW) / 2f, block.top + firstH + secondH), s, !firstTouch),
            )
        }
        NdsLayout.SIDE_BY_SIDE -> {
            val totalSrcW = first.width + second.width
            val block = fit(totalSrcW, sh, full, scale)
            val s = block.width / totalSrcW
            val firstW = first.width * s
            listOf(
                ScreenPart(first, Rect(block.left, block.top, block.left + firstW, block.bottom), s, firstTouch),
                ScreenPart(second, Rect(block.left + firstW, block.top, block.right, block.bottom), s, !firstTouch),
            )
        }
        NdsLayout.LARGE_SMALL -> {
            // Façon DraStic : un grand écran qui prend toute la hauteur, le petit en haut à droite
            var s = min(area.height / sh, area.width / (first.width + second.width * 0.35f))
            if (scale == ScaleMode.INTEGER && s >= 1f) s = floor(s)
            val bigW = first.width * s
            val smallS = min((area.width - bigW) / second.width, s * 0.6f).coerceAtLeast(0f)
            val total = bigW + second.width * smallS
            val left = (area.width - total) / 2
            val bigTop = (area.height - sh * s) / 2
            val big = Rect(left, bigTop, left + bigW, bigTop + sh * s)
            val small = Rect(big.right, bigTop, big.right + second.width * smallS, bigTop + sh * smallS)
            listOf(
                ScreenPart(first, big, s, firstTouch),
                ScreenPart(second, small, smallS, !firstTouch),
            )
        }
        NdsLayout.TOP_FOCUS, NdsLayout.BOTTOM_FOCUS -> {
            val bigIsTop = (layout == NdsLayout.TOP_FOCUS) != swap
            val bigSrc = if (bigIsTop) top else bottom
            val smallSrc = if (bigIsTop) bottom else top
            val main = fit(bigSrc.width, bigSrc.height, full, scale)
            val s = main.width / bigSrc.width
            val smallScale = 0.35f * s
            val small = Rect(area.width - smallSrc.width * smallScale, area.height - smallSrc.height * smallScale, area.width, area.height)
            listOf(
                ScreenPart(bigSrc, main, s, !bigIsTop),
                ScreenPart(smallSrc, small, small.width / smallSrc.width, bigIsTop),
            )
        }
    }
}

/** Console debout : hauteur des deux écrans collés, chacun prenant toute la largeur, pour une largeur de 1. */
fun stackedScreensRatio(platform: Platform) =
    if (platform == Platform.N3DS) 240f / 400f + 240f / 320f else 2f * 192f / 256f

/** Comme Azahar et DraStic : les deux écrans collés, chacun en pleine largeur (sur 3DS, celui du bas est donc agrandi davantage). */
private fun stackedLayout(first: Rect, second: Rect, firstTouch: Boolean, area: Size, alignTop: Boolean, reserve: Float): List<ScreenPart> {
    val ratio = first.height / first.width + second.height / second.width
    val width = min(area.width, (area.height - reserve).coerceAtLeast(area.height * 0.4f) / ratio)
    val firstH = first.height * width / first.width
    val secondH = second.height * width / second.width
    val left = (area.width - width) / 2f
    val y = if (alignTop) 0f else (area.height - firstH - secondH) / 2f
    return listOf(
        ScreenPart(first, Rect(left, y, left + width, y + firstH), width / first.width, firstTouch),
        ScreenPart(second, Rect(left, y + firstH, left + width, y + firstH + secondH), width / second.width, !firstTouch),
    )
}

/**
 * Mode ReBoy Remote : l'image part sur le PC. GBA / GBC : plus rien à afficher sur le téléphone
 * (il sert de manette) ; NDS / 3DS : seul l'écran tactile (bas) reste, aussi grand que possible sans le déformer.
 * [reserve] = hauteur laissée à la manette, dessous.
 */
fun computeRemoteLayout(
    platform: Platform,
    area: Size,
    srcWidth: Int = platform.frameWidth,
    srcHeight: Int = platform.frameHeight,
    reserve: Float = 0f,
): List<ScreenPart> {
    if (!platform.isDualScreen) return emptyList()
    val w = srcWidth.toFloat()
    val sh = srcHeight / 2f
    val bw = if (platform == Platform.N3DS) w * 320f / 400f else w
    val bx = (w - bw) / 2f
    val free = Size(area.width, (area.height - reserve).coerceAtLeast(area.height * 0.4f))
    val dst = fit(bw, sh, Rect(Offset.Zero, free), ScaleMode.FIT)
    return listOf(ScreenPart(Rect(bx, sh, bx + bw, sh * 2), dst, dst.width / bw, true))
}

/** Diffusion de toute l'appli : sur le PC, la NDS / 3DS n'affiche que l'écran du haut (le bas est sur le téléphone). */
fun computeCastLayout(
    platform: Platform,
    area: Size,
    scale: ScaleMode,
    srcWidth: Int = platform.frameWidth,
    srcHeight: Int = platform.frameHeight,
): List<ScreenPart> {
    val w = srcWidth.toFloat()
    val sh = srcHeight / 2f
    val dst = fit(w, sh, Rect(Offset.Zero, area), scale)
    return listOf(ScreenPart(Rect(0f, 0f, w, sh), dst, dst.width / w, false))
}

private fun fit(srcW: Float, srcH: Float, area: Rect, mode: ScaleMode): Rect {
    if (mode == ScaleMode.STRETCH) return area
    var s = min(area.width / srcW, area.height / srcH)
    if (mode == ScaleMode.INTEGER && s >= 1f) s = floor(s)
    val dw = srcW * s
    val dh = srcH * s
    return Rect(Offset(area.left + (area.width - dw) / 2, area.top + (area.height - dh) / 2), Size(dw, dh))
}
