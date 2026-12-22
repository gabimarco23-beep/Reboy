package com.reboy.ui.sync

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.sync.FoundPc
import com.reboy.sync.SaveConflict
import com.reboy.sync.SyncManager
import com.reboy.sync.SyncProtocol
import com.reboy.sync.SyncStatus
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.SectionHeader
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/** Paramètres > Sauvegardes : le PC associé et l'état de la synchronisation. */
@Composable
fun SyncSection() {
    val sync = rememberApp().sync
    val scope = rememberCoroutineScope()
    val status by sync.status.collectAsStateWithLifecycle()
    val conflicts by sync.conflicts.collectAsStateWithLifecycle()
    var pairing by remember { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<String?>(null) }

    SectionHeader(stringResource(R.string.sync_title))
    val pc = status.pc
    if (pc == null) {
        ActionRow(stringResource(R.string.sync_pair), stringResource(R.string.sync_pair_hint), Icons.Filled.Computer) { pairing = true }
    } else {
        ActionRow(stringResource(R.string.sync_now), "$pc · ${statusText(status)}", Icons.Filled.Sync) { sync.syncSoon() }
        conflicts.forEach { c ->
            ActionRow(c.name, stringResource(R.string.sync_conflict_row), Icons.Filled.Warning) { chosen = c.path }
        }
        if (status.phase == SyncStatus.Phase.PC_FORGOT_US) {
            ActionRow(stringResource(R.string.sync_pair_again), icon = Icons.Filled.Computer) { pairing = true }
        }
        ActionRow(stringResource(R.string.sync_forget), stringResource(R.string.sync_forget_hint), Icons.Filled.LinkOff) { scope.launch { sync.forget() } }
    }

    if (pairing) PairDialog { pairing = false }
    conflicts.firstOrNull { it.path == chosen }?.let { ConflictDialog(it) { chosen = null } }
}

@Composable
private fun statusText(s: SyncStatus): String = when (s.phase) {
    SyncStatus.Phase.WAITING -> stringResource(R.string.sync_waiting)
    SyncStatus.Phase.SYNCING -> stringResource(R.string.sync_running)
    SyncStatus.Phase.PC_NOT_FOUND -> stringResource(R.string.sync_pc_not_found)
    SyncStatus.Phase.PC_FORGOT_US -> stringResource(R.string.sync_pc_forgot)
    SyncStatus.Phase.FAILED -> stringResource(R.string.sync_failed)
    SyncStatus.Phase.OK -> if (s.waiting > 0) {
        stringResource(R.string.sync_game_open)
    } else {
        stringResource(R.string.sync_done, DateUtils.formatDateTime(LocalContext.current, s.lastSync, DateUtils.FORMAT_SHOW_TIME))
    }
}

/** Associer un PC : le choisir dans la liste (ou taper son adresse), puis taper le code qu'il affiche. */
@Composable
private fun PairDialog(onClose: () -> Unit) {
    val sync = rememberApp().sync
    val scope = rememberCoroutineScope()
    var search by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(true) }
    var found by remember { mutableStateOf<List<FoundPc>>(emptyList()) }
    var target by remember { mutableStateOf<FoundPc?>(null) }
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(search) {
        searching = true
        found = sync.search()
        searching = false
        if (target == null) target = found.singleOrNull()
    }

    val pc = target
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        containerColor = ReBoyColors.Surface,
        title = { Text(stringResource(R.string.sync_pair), color = Color.White) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                if (pc == null) {
                    Text(stringResource(R.string.sync_pair_steps), color = ReBoyColors.Muted)
                    Spacer(Modifier.padding(6.dp))
                    found.forEach { p -> ActionRow(p.name, p.host, Icons.Filled.Computer) { target = p } }
                    if (searching) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 10.dp), color = Color.White)
                    } else {
                        if (found.isEmpty()) Text(stringResource(R.string.sync_none_found), color = Color.White)
                        ActionRow(stringResource(R.string.sync_search_again), icon = Icons.Filled.Refresh) { search++ }
                        OutlinedTextField(
                            address, { address = it.trim() },
                            label = { Text(stringResource(R.string.sync_address)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                } else {
                    Text(stringResource(R.string.sync_enter_code, pc.name), color = ReBoyColors.Muted)
                    Spacer(Modifier.padding(4.dp))
                    OutlinedTextField(
                        code, { v -> code = v.filter { it in '0'..'9' }.take(6); error = null },
                        label = { Text(stringResource(R.string.sync_code)) },
                        singleLine = true,
                        enabled = !busy,
                        isError = error != null,
                        supportingText = error?.let { { Text(stringResource(it)) } },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
        confirmButton = {
            if (pc != null) {
                TextButton(enabled = code.length == 6 && !busy, onClick = {
                    busy = true
                    scope.launch {
                        val result = sync.pair(pc.host, pc.port, code)
                        busy = false
                        error = when (result) {
                            SyncManager.PairResult.OK -> { onClose(); null }
                            SyncManager.PairResult.WRONG_CODE -> R.string.sync_wrong_code
                            SyncManager.PairResult.NOT_PAIRING -> R.string.sync_not_pairing
                            SyncManager.PairResult.NOT_FOUND -> R.string.sync_unreachable
                        }
                    }
                }) { Text(stringResource(R.string.sync_pair_confirm)) }
            } else if (address.isNotEmpty()) {
                TextButton(onClick = { target = FoundPc("", address, address, SyncProtocol.PORT) }) { Text(stringResource(R.string.sync_continue)) }
            }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = {
                if (pc != null) { target = null; code = ""; error = null } else onClose()
            }) { Text(stringResource(if (pc != null) R.string.back else R.string.cancel), color = ReBoyColors.Muted) }
        },
    )
}

/** La même sauvegarde a avancé sur le téléphone et sur le PC : laquelle garder ? */
@Composable
private fun ConflictDialog(conflict: SaveConflict, onLater: () -> Unit) {
    val sync = rememberApp().sync
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember(conflict.key) { mutableStateOf(false) }
    val date = { ms: Long -> DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms)) }
    val choose = { keepPhone: Boolean ->
        if (!busy) {
            busy = true
            scope.launch {
                if (!sync.resolve(conflict, keepPhone)) Toast.makeText(context, R.string.sync_unreachable, Toast.LENGTH_LONG).show()
                busy = false
            }
        }
    }
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnClickOutside = false, dismissOnBackPress = false),
        containerColor = ReBoyColors.Surface,
        title = { Text(stringResource(R.string.sync_conflict_title), color = Color.White) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                Text(conflict.name, color = Color.White)
                Text(stringResource(R.string.sync_conflict_text), color = ReBoyColors.Muted)
                Spacer(Modifier.padding(6.dp))
                ActionRow(stringResource(R.string.sync_keep_phone), date(conflict.phoneDate), Icons.Filled.PhoneAndroid) { choose(true) }
                ActionRow(stringResource(R.string.sync_keep_pc), date(conflict.pcDate), Icons.Filled.Computer) { choose(false) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color.White)
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(enabled = !busy, onClick = onLater) { Text(stringResource(R.string.update_later), color = ReBoyColors.Muted) }
        },
    )
}

/**
 * Pose la question dès qu'un conflit apparaît, sur n'importe quel écran. En jeu ([inGame]), seulement
 * pour le jeu qui est en train de s'ouvrir et qui attend la réponse.
 */
@Composable
fun SyncConflictPrompt(inGame: Boolean) {
    val sync = rememberApp().sync
    val conflicts by sync.conflicts.collectAsStateWithLifecycle()
    val later by sync.later.collectAsStateWithLifecycle()
    val launching by sync.launching.collectAsStateWithLifecycle()
    conflicts.firstOrNull { it.key !in later && (!inGame || it.path == launching) }?.let { c -> ConflictDialog(c) { sync.postpone(c) } }
}
