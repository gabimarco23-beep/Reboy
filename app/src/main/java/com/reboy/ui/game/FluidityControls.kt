package com.reboy.ui.game

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reboy.R
import com.reboy.data.Fluidity
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.label
import com.reboy.ui.theme.ReBoyColors

/** Fréquence la plus haute de l'écran du téléphone. */
@Composable
private fun rememberMaxRefreshRate(): Int {
    val view = LocalView.current
    return remember(view.display) { view.display?.maxRefreshRate() ?: 60 }
}

private fun Fluidity.fits(maxRate: Int) = fps <= maxRate + 1

/** Bouton posé sur le jeu : montre le réglage actuel et ouvre le choix. */
@Composable
fun FluidityButton(selected: Fluidity, open: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        Modifier
            .height(48.dp)
            .clip(shape)
            .background(if (open) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.45f))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (selected == Fluidity.OFF) "FPS" else stringResource(selected.label()),
            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
        )
    }
}

/** Choix rapide sans mettre le jeu en pause : l'effet se voit tout de suite. */
@Composable
fun FluidityPicker(selected: Fluidity, onSelect: (Fluidity) -> Unit) {
    val maxRate = rememberMaxRefreshRate()
    Column(
        Modifier
            .padding(top = 8.dp)
            .widthIn(max = 360.dp)
            .background(Color.Black.copy(alpha = 0.8f), RoundedCornerShape(16.dp))
            .padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Fluidity.entries.forEach { choice ->
                val on = choice == selected
                val possible = choice.fits(maxRate)
                Box(
                    Modifier
                        .height(48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (on) Color.White else Color.Transparent)
                        .clickable(enabled = possible) { onSelect(choice) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (choice == Fluidity.OFF) stringResource(choice.label()) else choice.fps.toString(),
                        color = if (on) Color.Black else if (possible) Color.White else ReBoyColors.Muted.copy(alpha = 0.5f),
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        if (!Fluidity.FPS_120.fits(maxRate)) {
            Text(
                stringResource(R.string.fluidity_screen_max, maxRate),
                color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** La même chose en ligne de réglage (menu en jeu, menu rapide, paramètres). */
@Composable
fun FluidityRow(selected: Fluidity, onSelect: (Fluidity) -> Unit) {
    val maxRate = rememberMaxRefreshRate()
    ChoiceRow(
        stringResource(R.string.fluidity),
        Fluidity.entries.filter { it.fits(maxRate) },
        selected,
        { stringResource(it.label()) },
        subtitle = stringResource(R.string.fluidity_hint),
        onSelect = onSelect,
    )
}
