package com.reboy.ui.game

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cable
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.data.GeneralSettings
import com.reboy.remote.RemoteDiscovery
import com.reboy.remote.RemoteProtocol
import com.reboy.remote.RemoteSession
import com.reboy.remote.RemoteTarget
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.SectionHeader
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lien de téléchargement du logiciel PC (compilé automatiquement par GitHub). */
const val REMOTE_PC_DOWNLOAD = "github.com/gabimarco23-beep/reboy/releases/tag/reboy-remote-pc"

fun hasBluetoothPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

/**
 * Panneau « ReBoy Remote » : choisir le PC et la liaison. Dans le menu en jeu (image du jeu sur le PC),
 * ou dans les paramètres avec [onConnect] / [onStop] pour diffuser toute l'interface.
 */
@Composable
fun RemotePanel(
    remote: RemoteSession,
    general: GeneralSettings,
    isDualScreen: Boolean,
    intro: String? = null,
    onConnect: ((RemoteTarget) -> Unit)? = null,
    onStop: (() -> Unit)? = null,
    showTitle: Boolean = true,
    /** false quand le panneau est déjà dans une page qui défile (Paramètres) : deux défilements imbriqués font planter Compose. */
    scrollable: Boolean = true,
) {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by remote.state.collectAsStateWithLifecycle()

    fun connect(target: RemoteTarget) {
        if (onConnect != null) return onConnect(target)
        scope.launch {
            withContext(Dispatchers.IO) { remote.connect(context, target) }
            if (remote.isConnected) app.settings.updateGeneral { it.copy(remoteLast = target.serialize()) }
        }
    }

    Column(Modifier.widthIn(max = 640.dp).then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier).focusGroup()) {
        if (showTitle) Text(stringResource(R.string.remote_title), style = MaterialTheme.typography.titleLarge, color = Color.White)
        Text(
            intro ?: stringResource(if (isDualScreen) R.string.remote_intro_nds else R.string.remote_intro),
            color = ReBoyColors.Muted,
        )
        Spacer(Modifier.height(12.dp))

        // ---- État ----
        Row(
            Modifier.fillMaxWidth().background(ReBoyColors.SurfaceHigh, RoundedCornerShape(12.dp)).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (val s = state) {
                RemoteSession.State.Off -> Text(stringResource(R.string.remote_off), color = ReBoyColors.Muted)
                is RemoteSession.State.Connecting -> {
                    CircularProgressIndicator(Modifier.padding(end = 12.dp).width(20.dp).height(20.dp), color = Color.White, strokeWidth = 2.dp)
                    Text(stringResource(R.string.remote_connecting, s.target.label), color = Color.White)
                }
                is RemoteSession.State.Connected -> {
                    Icon(Icons.Filled.CastConnected, null, tint = Color(0xFF4ADE80))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(stringResource(R.string.remote_connected, s.pcName), color = Color.White)
                        Text(remoteStats(s), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                        Text(stringResource(R.string.remote_resume_hint), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                is RemoteSession.State.Failed -> Text(stringResource(R.string.remote_failed, s.target.label, s.message), color = Color(0xFFFBBF24))
            }
        }
        if (state is RemoteSession.State.Connected) {
            ActionRow(stringResource(R.string.remote_stop), icon = Icons.Filled.LinkOff) {
                if (onStop != null) return@ActionRow onStop()
                remote.disconnect()
                scope.launch { app.settings.updateGeneral { it.copy(remoteLast = null) } }
            }
        }
        ToggleRow(stringResource(R.string.remote_audio_on_pc), general.remoteAudioOnPc) { on ->
            scope.launch { app.settings.updateGeneral { it.copy(remoteAudioOnPc = on) } }
        }

        // ---- Wi-Fi et câble USB ----
        SectionHeader(stringResource(R.string.remote_section_network))
        var refresh by remember { mutableIntStateOf(0) }
        var scanning by remember { mutableStateOf(true) }
        var found by remember { mutableStateOf<List<RemoteTarget.Network>>(emptyList()) }
        LaunchedEffect(refresh) {
            scanning = true
            found = withContext(Dispatchers.IO) { runCatching { RemoteDiscovery.scan() }.getOrDefault(emptyList()) }
            scanning = false
        }
        for (pc in found) {
            ActionRow(
                pc.pcName,
                subtitle = "${pc.host} · " + stringResource(if (pc.viaUsb) R.string.remote_via_usb_tethering else R.string.remote_via_wifi),
                icon = if (pc.viaUsb) Icons.Filled.Usb else Icons.Filled.Wifi,
            ) { connect(pc) }
        }
        if (!scanning && found.isEmpty()) {
            Text(stringResource(R.string.remote_none_found), color = ReBoyColors.Muted, modifier = Modifier.padding(4.dp))
        }
        ActionRow(
            stringResource(if (scanning) R.string.remote_scanning else R.string.remote_scan_again),
            icon = Icons.Filled.Refresh,
        ) { if (!scanning) refresh++ }
        ActionRow(
            stringResource(R.string.remote_usb_adb),
            subtitle = stringResource(R.string.remote_usb_adb_hint),
            icon = Icons.Filled.Cable,
        ) { connect(RemoteTarget.UsbAdb) }
        var manual by remember { mutableStateOf("") }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
            OutlinedTextField(
                value = manual,
                onValueChange = { manual = it.trim() },
                label = { Text(stringResource(R.string.remote_manual_ip)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(enabled = manual.isNotBlank(), onClick = {
                val host = manual.substringBefore(':')
                val port = manual.substringAfter(':', "").toIntOrNull() ?: RemoteProtocol.TCP_PORT
                connect(RemoteTarget.Network(host, port, host))
            }) { Text(stringResource(R.string.remote_connect)) }
        }

        // ---- Bluetooth ----
        SectionHeader(stringResource(R.string.remote_section_bluetooth))
        var btAllowed by remember { mutableStateOf(hasBluetoothPermission(context)) }
        val askBt = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { btAllowed = it }
        if (!btAllowed) {
            ActionRow(stringResource(R.string.remote_bt_allow), icon = Icons.Filled.Bluetooth) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) askBt.launch(Manifest.permission.BLUETOOTH_CONNECT)
            }
        } else {
            val devices = remember(btAllowed) { pairedComputers(context) }
            if (devices.isEmpty()) {
                Text(stringResource(R.string.remote_bt_none), color = ReBoyColors.Muted, modifier = Modifier.padding(4.dp))
            }
            for (d in devices) {
                ActionRow(d.name, subtitle = d.address, icon = Icons.Filled.Computer) { connect(d) }
            }
        }
        Text(stringResource(R.string.remote_bt_hint), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(4.dp))

        SectionHeader(stringResource(R.string.remote_section_pc))
        Text(stringResource(R.string.remote_pc_download, REMOTE_PC_DOWNLOAD), color = ReBoyColors.Muted, modifier = Modifier.padding(4.dp))
        Spacer(Modifier.height(24.dp))
    }
}

/** Appareils jumelés, ordinateurs en premier. */
@SuppressLint("MissingPermission")
private fun pairedComputers(context: Context): List<RemoteTarget.Bluetooth> {
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return runCatching {
        adapter.bondedDevices.orEmpty()
            .sortedBy { if (it.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER) 0 else 1 }
            .map { RemoteTarget.Bluetooth(it.address, it.name ?: it.address) }
    }.getOrDefault(emptyList())
}

@Composable
private fun remoteStats(s: RemoteSession.State.Connected): String {
    val link = when (val t = s.target) {
        is RemoteTarget.Network -> stringResource(if (t.viaUsb) R.string.remote_via_usb_tethering else R.string.remote_via_wifi)
        RemoteTarget.UsbAdb -> stringResource(R.string.remote_usb_adb)
        is RemoteTarget.Bluetooth -> "Bluetooth"
    }
    val delay = if (s.rttMs >= 0) " · " + stringResource(R.string.remote_delay, (s.rttMs + 1) / 2) else ""
    return "$link · ${s.fps} i/s$delay"
}

/** GBA / GBC en mode Remote : à la place de l'image, un rappel que le jeu s'affiche sur le PC. */
@Composable
fun RemoteBanner(state: RemoteSession.State.Connected, modifier: Modifier = Modifier) {
    Column(modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.CastConnected, null, tint = Color.White.copy(alpha = 0.6f))
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.remote_on_pc, state.pcName), color = Color.White.copy(alpha = 0.7f), textAlign = TextAlign.Center)
        Text(remoteStats(state), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
    }
}
