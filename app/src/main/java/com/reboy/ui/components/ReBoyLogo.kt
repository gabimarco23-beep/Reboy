package com.reboy.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Logo ReBoy : un « R » en pixels, noir sur un carré blanc (ou inversé). */
@Composable
fun ReBoyLogo(size: Dp = 40.dp, inverted: Boolean = false, modifier: Modifier = Modifier) {
    val bg = if (inverted) Color.Black else Color.White
    val fg = if (inverted) Color.White else Color.Black
    Box(
        modifier = modifier
            .size(size)
            .background(bg, RoundedCornerShape(size * 0.18f)),
        contentAlignment = Alignment.Center,
    ) {
        val cells = PixelFont.cells("R")
        Canvas(Modifier.padding(size * 0.2f).size(size * 0.6f)) {
            val cell = minOf(this.size.width / PixelFont.WIDTH, this.size.height / PixelFont.HEIGHT)
            val ox = (this.size.width - cell * PixelFont.WIDTH) / 2
            val oy = (this.size.height - cell * PixelFont.HEIGHT) / 2
            cells.forEach { (x, y) ->
                drawRect(fg, Offset(ox + x * cell, oy + y * cell), Size(cell + 0.5f, cell + 0.5f))
            }
        }
    }
}
