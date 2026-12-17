package com.reboy.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reboy.core.Game
import com.reboy.ui.theme.PixelTitle
import com.reboy.ui.theme.ReBoyColors

/** Jaquette d'un jeu ; sans jaquette, on affiche le nom de la console et le titre. */
@Composable
fun GameCover(game: Game, modifier: Modifier = Modifier, showTitle: Boolean = true) {
    val image by rememberUriImage(game.coverUri)
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .clip(shape)
            .background(ReBoyColors.SurfaceHigh)
            .border(1.dp, ReBoyColors.Line, shape),
    ) {
        val cover = image
        if (cover != null) {
            Image(cover, contentDescription = game.title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Column(
                Modifier.fillMaxSize().padding(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(game.platform.displayName, style = PixelTitle, color = ReBoyColors.Muted)
                if (showTitle) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(
                            game.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (game.favorite) {
            Icon(
                Icons.Filled.Star, contentDescription = null, tint = Color.White,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
            )
        }
    }
}
