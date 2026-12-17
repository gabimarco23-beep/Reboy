package com.reboy.update

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch

/** Fenêtre « Mise à jour disponible » : télécharger et installer, ou plus tard. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val show by UpdateManager.prompt.collectAsStateWithLifecycle()
    val state by UpdateManager.state.collectAsStateWithLifecycle()
    if (!show) return

    // Ouvert depuis la notification avant que la vérification soit faite : on la lance.
    LaunchedEffect(Unit) {
        if (UpdateManager.state.value is UpdateState.Idle) UpdateManager.check(context, userAsked = true)
    }

    val s = state
    val info = when (s) {
        is UpdateState.Available -> s.info
        is UpdateState.Downloading -> s.info
        is UpdateState.ReadyToInstall -> s.info
        is UpdateState.Failed -> s.info
        else -> null
    }

    AlertDialog(
        onDismissRequest = { if (s !is UpdateState.Downloading) UpdateManager.dismiss(context) },
        containerColor = ReBoyColors.Surface,
        title = {
            Text(
                when (s) {
                    is UpdateState.Checking, UpdateState.Idle -> stringResource(R.string.update_checking)
                    is UpdateState.UpToDate -> stringResource(R.string.update_up_to_date)
                    is UpdateState.Failed -> stringResource(R.string.update_failed)
                    else -> stringResource(R.string.update_available_title)
                },
            )
        },
        text = {
            Column {
                if (info != null) {
                    Text(stringResource(R.string.update_versions, com.reboy.BuildConfig.VERSION_NAME, info.versionName))
                    if (info.notes.isNotBlank()) {
                        Spacer(Modifier.padding(4.dp))
                        Text(
                            info.notes,
                            color = ReBoyColors.Muted,
                            modifier = Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                        )
                    }
                    Spacer(Modifier.padding(4.dp))
                    Text(stringResource(R.string.update_keeps_data), color = ReBoyColors.Muted)
                }
                when (s) {
                    is UpdateState.Downloading -> {
                        Spacer(Modifier.padding(6.dp))
                        LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth())
                        Text("${(s.progress * 100).toInt()} %", color = ReBoyColors.Muted)
                    }
                    is UpdateState.Failed -> {
                        Spacer(Modifier.padding(4.dp))
                        Text(stringResource(R.string.update_failed_hint, s.reason), color = ReBoyColors.Muted)
                    }
                    is UpdateState.ReadyToInstall -> if (!UpdateManager.canInstall(context)) {
                        Spacer(Modifier.padding(4.dp))
                        Text(stringResource(R.string.update_allow_install), color = ReBoyColors.Muted)
                    }
                    is UpdateState.UpToDate -> Text(stringResource(R.string.update_up_to_date_text, com.reboy.BuildConfig.VERSION_NAME))
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (s) {
                is UpdateState.Available -> TextButton(onClick = { scope.launch { UpdateManager.downloadAndInstall(context, s.info) } }) {
                    Text(stringResource(R.string.update_install))
                }
                is UpdateState.ReadyToInstall -> TextButton(onClick = { UpdateManager.install(context, s.apk) }) {
                    Text(stringResource(R.string.update_install))
                }
                is UpdateState.Failed -> if (s.info != null) {
                    TextButton(onClick = { scope.launch { UpdateManager.downloadAndInstall(context, s.info) } }) {
                        Text(stringResource(R.string.update_retry))
                    }
                } else {
                    TextButton(onClick = { UpdateManager.closePrompt() }) { Text(stringResource(android.R.string.ok)) }
                }
                is UpdateState.Downloading, UpdateState.Checking, UpdateState.Idle -> Unit
                is UpdateState.UpToDate -> TextButton(onClick = { UpdateManager.closePrompt() }) { Text(stringResource(android.R.string.ok)) }
            }
        },
        dismissButton = {
            if (s is UpdateState.Available || s is UpdateState.Failed || s is UpdateState.ReadyToInstall) {
                Column {
                    // Autre chemin : la page GitHub dans le navigateur
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateManager.releasePageUrl())))
                        }
                    }) { Text(stringResource(R.string.update_open_github)) }
                    TextButton(onClick = { UpdateManager.dismiss(context) }) { Text(stringResource(R.string.update_later)) }
                }
            }
        },
    )
}
