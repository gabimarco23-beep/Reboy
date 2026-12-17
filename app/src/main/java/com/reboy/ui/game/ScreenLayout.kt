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

/** Calcule la position des écrans selon la console, la mise à l'échelle et (NDS) la disposition. */
fun computeLayout(platform: Platform, area: Size, scale: ScaleMode, layout: NdsLayout): List<ScreenPart> {
    val w = platform.frameWidth.toFloat()
    val h = platform.frameHeight.toFloat()
    if (!platform.isDualScreen) {
        val dst = fit(w, h, Rect(Offset.Zero, area), scale)
        return listOf(ScreenPart(Rect(0f, 0f, w, h), dst, dst.width / w, false))
    }
    val sh = h / 2 // une moitié = un écran (256 × 192)
    val top = Rect(0f, 0f, w, sh)
    val bottom = Rect(0f, sh, w, h)
    val full = Rect(Offset.Zero, area)
    return when (layout) {
        NdsLayout.VERTICAL -> {
            val block = fit(w, h, full, scale)
            val s = block.width / w
            listOf(
                ScreenPart(top, Rect(block.left, block.top, block.right, block.top + sh * s), s, false),
                ScreenPart(bottom, Rect(block.left, block.top + sh * s, block.right, block.bottom), s, true),
            )
        }
        NdsLayout.SIDE_BY_SIDE -> {
            val block = fit(w * 2, sh, full, scale)
            val s = block.width / (w * 2)
            listOf(
                ScreenPart(top, Rect(block.left, block.top, block.left + w * s, block.bottom), s, false),
                ScreenPart(bottom, Rect(block.left + w * s, block.top, block.right, block.bottom), s, true),
            )
        }
        NdsLayout.TOP_FOCUS, NdsLayout.BOTTOM_FOCUS -> {
            val main = fit(w, sh, full, scale)
            val s = main.width / w
            val small = Rect(area.width - w * 0.35f * s.coerceAtMost(3f), area.height - sh * 0.35f * s.coerceAtMost(3f), area.width, area.height)
            val bigIsTop = layout == NdsLayout.TOP_FOCUS
            listOf(
                ScreenPart(if (bigIsTop) top else bottom, main, s, !bigIsTop),
                ScreenPart(if (bigIsTop) bottom else top, small, small.width / w, bigIsTop),
            )
        }
    }
}

private fun fit(srcW: Float, srcH: Float, area: Rect, mode: ScaleMode): Rect {
    if (mode == ScaleMode.STRETCH) return area
    var s = min(area.width / srcW, area.height / srcH)
    if (mode == ScaleMode.INTEGER && s >= 1f) s = floor(s)
    val dw = srcW * s
    val dh = srcH * s
    return Rect(Offset(area.left + (area.width - dw) / 2, area.top + (area.height - dh) / 2), Size(dw, dh))
}
