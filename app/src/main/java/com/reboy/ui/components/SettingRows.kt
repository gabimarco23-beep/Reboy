package com.reboy.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.reboy.ui.theme.ReBoyColors

private val RowShape = RoundedCornerShape(12.dp)

@Composable
fun SectionHeader(text: String, modifier: Modifier = Modifier) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelLarge,
        color = ReBoyColors.Muted,
        modifier = modifier.padding(start = 4.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun RowFrame(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLeft: (() -> Unit)? = null,
    onRight: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .reboyFocus(RowShape)
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionLeft -> onLeft?.let { it(); true } ?: false
                    Key.DirectionRight -> onRight?.let { it(); true } ?: false
                    else -> false
                }
            }
            .background(ReBoyColors.Surface, RowShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) { content() }
}

@Composable
private fun Titles(title: String, subtitle: String?, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
        if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = ReBoyColors.Muted)
    }
}

@Composable
fun ActionRow(title: String, subtitle: String? = null, icon: ImageVector? = null, onClick: () -> Unit) {
    RowFrame(onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = Color.White)
                Spacer(Modifier.width(14.dp))
            }
            Titles(title, subtitle, Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ReBoyColors.Muted)
        }
    }
}

@Composable
fun ToggleRow(title: String, checked: Boolean, subtitle: String? = null, onChange: (Boolean) -> Unit) {
    RowFrame(onClick = { onChange(!checked) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Titles(title, subtitle, Modifier.weight(1f))
            Switch(
                checked = checked,
                onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.Black, checkedTrackColor = Color.White,
                    uncheckedThumbColor = ReBoyColors.Muted, uncheckedTrackColor = ReBoyColors.SurfaceHigh,
                    uncheckedBorderColor = ReBoyColors.Line,
                ),
            )
        }
    }
}

/** Choix parmi plusieurs valeurs : A/toucher = suivant, gauche/droite = précédent/suivant. */
@Composable
fun <T> ChoiceRow(
    title: String,
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    subtitle: String? = null,
    onSelect: (T) -> Unit,
) {
    val index = options.indexOf(selected).coerceAtLeast(0)
    val next = { onSelect(options[(index + 1) % options.size]) }
    val prev = { onSelect(options[(index - 1 + options.size) % options.size]) }
    RowFrame(onClick = next, onLeft = prev, onRight = next) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Titles(title, subtitle, Modifier.weight(1f))
            // Flèches cliquables : « < » revient au choix précédent, « > » passe au suivant.
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = ReBoyColors.Muted,
                modifier = Modifier.clickable(onClick = prev),
            )
            Text(
                label(selected),
                style = MaterialTheme.typography.titleSmall,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 6.dp).widthIn(max = 145.dp),
            )
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ReBoyColors.Muted,
                modifier = Modifier.clickable(onClick = next),
            )
        }
    }
}

/** Valeur numérique réglable par pas (volume, vitesse…). Gauche/droite pour ajuster. */
@Composable
fun StepperRow(
    title: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    format: (Int) -> String = { it.toString() },
    subtitle: String? = null,
    onChange: (Int) -> Unit,
) {
    val inc = { onChange((value + step).coerceAtMost(range.last)) }
    val dec = { onChange((value - step).coerceAtLeast(range.first)) }
    val cycle = { onChange(if (value >= range.last) range.first else (value + step).coerceAtMost(range.last)) }
    RowFrame(onClick = cycle, onLeft = dec, onRight = inc) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Titles(title, subtitle, Modifier.weight(1f))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = null, tint = ReBoyColors.Muted,
                    modifier = Modifier.clickable(onClick = dec),
                )
                Text(format(value), style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.padding(horizontal = 6.dp))
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ReBoyColors.Muted,
                    modifier = Modifier.clickable(onClick = inc),
                )
            }
            Spacer(Modifier.height(10.dp))
            val fraction = if (range.last == range.first) 1f else (value - range.first).toFloat() / (range.last - range.first)
            Box(Modifier.fillMaxWidth().height(4.dp).background(ReBoyColors.SurfaceHigh, RoundedCornerShape(2.dp))) {
                Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Color.White, RoundedCornerShape(2.dp)))
            }
        }
    }
}

/** Ligne d'information non modifiable (version, moteur…). */
@Composable
fun InfoRow(title: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(title, style = MaterialTheme.typography.bodyMedium, color = ReBoyColors.Muted)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}
