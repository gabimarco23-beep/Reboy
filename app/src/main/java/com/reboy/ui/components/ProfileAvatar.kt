package com.reboy.ui.components

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import java.io.File
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Avatar de profil : un motif 5 × 5 en pixels, symétrique, dérivé de son numéro. */
@Composable
fun ProfileAvatar(avatar: Int, size: Dp = 36.dp, modifier: Modifier = Modifier, photo: String? = null) {
    val image by rememberUriImage(photo?.let { Uri.fromFile(File(it)) }, maxSize = 256, key = photo)
    val img = image
    if (img != null) {
        Image(
            img, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = modifier.size(size).clip(CircleShape).border(1.5.dp, Color.White, CircleShape),
        )
        return
    }
    Box(modifier.size(size).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
        Canvas(Modifier.padding(size * 0.22f).size(size * 0.56f)) {
            val cell = this.size.width / 5
            var seed = avatar * 2654435761L + 12345L
            for (y in 0 until 5) {
                for (x in 0 until 3) {
                    seed = (seed * 1103515245L + 12345L) and 0x7fffffffL
                    if (seed % 2L == 0L) {
                        drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell, cell))
                        drawRect(Color.Black, Offset((4 - x) * cell, y * cell), Size(cell, cell))
                    }
                }
            }
        }
    }
}
