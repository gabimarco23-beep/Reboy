package com.reboy.ui.settings

import android.view.KeyEvent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.input.InputHub
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.label
import com.reboy.ui.theme.ReBoyColors

/** Liste des boutons de la console avec la touche de manette attribuée à chacun. */
@Composable
fun KeyMappingList(platform: Platform, keyMap: Map<EmuButton, Int>, onChange: (EmuButton, Int) -> Unit) {
    val context = LocalContext.current
    var capturing by remember { mutableStateOf<EmuButton?>(null) }
    Column {
        platform.buttons.forEach { button ->
            ActionRow(
                title = button.label(platform),
                subtitle = InputHub.keyLabel(context, keyMap[button] ?: KeyEvent.KEYCODE_UNKNOWN),
                onClick = { capturing = button },
            )
        }
    }
    capturing?.let { button ->
        KeyCaptureDialog(
            name = button.label(platform),
            onKey = { onChange(button, it); capturing = null },
            onClear = { onChange(button, KeyEvent.KEYCODE_UNKNOWN); capturing = null },
            onDismiss = { capturing = null },
        )
    }
}

/**
 * « Appuie sur une touche » : la prochaine touche de la manette ou du clavier est attribuée.
 * La boîte de dialogue a sa propre fenêtre : on lit donc les touches directement dans son contenu.
 */
@Composable
private fun KeyCaptureDialog(name: String, onKey: (Int) -> Unit, onClear: () -> Unit, onDismiss: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ReBoyColors.Surface,
        title = { Text(stringResource(R.string.map_button_title, name)) },
        text = {
            Box(
                Modifier
                    .focusRequester(focus)
                    .onPreviewKeyEvent { e ->
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                            val code = e.nativeKeyEvent.keyCode
                            if (code == KeyEvent.KEYCODE_BACK) onDismiss() else onKey(code)
                        }
                        true
                    }
                    .focusable(),
            ) {
                Text(stringResource(R.string.map_button_hint), color = ReBoyColors.Muted)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = Color.White) } },
        dismissButton = { TextButton(onClick = onClear) { Text(stringResource(R.string.clear_key), color = Color.White) } },
    )
}
