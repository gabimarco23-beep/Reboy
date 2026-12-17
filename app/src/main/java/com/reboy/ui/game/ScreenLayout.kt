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
fun computeLayout(platform: Platform, area: Size, scale: ScaleMode, layout: NdsLayout, swap: Boolean = false): List<ScreenPart> {
    val w = platform.frameWidth.toFloat()
    val h = platform.frameHeight.toFloat()
    if (!platform.isDualScreen) {
        val dst = fit(w, h, Rect(Offset.Zero, area), scale)
        return listOf(ScreenPart(Rect(0f, 0f, w, h), dst, dst.width / w, false))
    }
    val sh = h / 2 // une moitié = un écran (256 × 192)
    val top = Rect(0f, 0f, w, sh)
    val bottom = Rect(0f, sh, w, h)
    // « premier » écran = celui du haut, ou celui du bas si les écrans sont inversés
    val first = if (swap) bottom else top
    val second = if (swap) top else bottom
    val firstTouch = swap
    val full = Rect(Offset.Zero, area)
    return when (layout) {
        NdsLayout.VERTICAL -> {
            val block = fit(w, h, full, scale)
            val s = block.width / w
            listOf(
                ScreenPart(first, Rect(block.left, block.top, block.right, block.top + sh * s), s, firstTouch),
                ScreenPart(second, Rect(block.left, block.top + sh * s, block.right, block.bottom), s, !firstTouch),
            )
        }
        NdsLayout.SIDE_BY_SIDE -> {
            val block = fit(w * 2, sh, full, scale)
            val s = block.width / (w * 2)
            listOf(
                ScreenPart(first, Rect(block.left, block.top, block.left + w * s, block.bottom), s, firstTouch),
                ScreenPart(second, Rect(block.left + w * s, block.top, block.right, block.bottom), s, !firstTouch),
            )
        }
        NdsLayout.LARGE_SMALL -> {
            // Façon DraStic : un grand écran qui prend toute la hauteur, le petit en haut à droite
            var s = min(area.height / sh, area.width / (w * 1.35f))
            if (scale == ScaleMode.INTEGER && s >= 1f) s = floor(s)
            val bigW = w * s
            val smallS = min((area.width - bigW) / w, s * 0.6f).coerceAtLeast(0f)
            val total = bigW + w * smallS
            val left = (area.width - total) / 2
            val bigTop = (area.height - sh * s) / 2
            val big = Rect(left, bigTop, left + bigW, bigTop + sh * s)
            val small = Rect(big.right, bigTop, big.right + w * smallS, bigTop + sh * smallS)
            listOf(
                ScreenPart(first, big, s, firstTouch),
                ScreenPart(second, small, smallS, !firstTouch),
            )
        }
        NdsLayout.TOP_FOCUS, NdsLayout.BOTTOM_FOCUS -> {
            val main = fit(w, sh, full, scale)
            val s = main.width / w
            val small = Rect(area.width - w * 0.35f * s.coerceAtMost(3f), area.height - sh * 0.35f * s.coerceAtMost(3f), area.width, area.height)
            val bigIsTop = (layout == NdsLayout.TOP_FOCUS) != swap
            listOf(
                ScreenPart(if (bigIsTop) top else bottom, main, s, !bigIsTop),
                ScreenPart(if (bigIsTop) bottom else top, small, small.width / w, bigIsTop),
            )
        }
    }
}

/**
 * Mode ReBoy Remote : l'image part sur le PC. GBA / GBC : plus rien à afficher sur le téléphone
 * (il sert de manette) ; NDS : seul l'écran tactile (bas) reste, aussi grand que possible.
 */
fun computeRemoteLayout(platform: Platform, area: Size, scale: ScaleMode): List<ScreenPart> {
    if (!platform.isDualScreen) return emptyList()
    val w = platform.frameWidth.toFloat()
    val sh = platform.frameHeight / 2f
    val dst = fit(w, sh, Rect(Offset.Zero, area), scale)
    return listOf(ScreenPart(Rect(0f, sh, w, sh * 2), dst, dst.width / w, true))
}

/** Diffusion de toute l'appli : sur le PC, la NDS n'affiche que l'écran du haut (le bas est sur le téléphone). */
fun computeCastLayout(platform: Platform, area: Size, scale: ScaleMode): List<ScreenPart> {
    val w = platform.frameWidth.toFloat()
    val sh = platform.frameHeight / 2f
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
