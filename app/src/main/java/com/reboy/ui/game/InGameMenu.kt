package com.reboy.ui.game

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Profile
import com.reboy.data.GeneralSettings
import com.reboy.data.VibrationStrength
import com.reboy.remote.RemoteSession
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.components.StepperRow
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.components.label
import com.reboy.ui.components.reboyFocus
import com.reboy.ui.components.rememberUriImage
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.settings.ConsoleSettingsContent
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private enum class Panel { MAIN, SAVE, LOAD, CONSOLE, QUICK, REMOTE }

private const val SLOT_COUNT = 10

/** Menu en jeu : la partie est en pause tant qu'il est ouvert. */
@Composable
fun InGameMenu(
    game: Game,
    profile: Profile,
    general: GeneralSettings,
    remote: RemoteSession,
    showRemote: Boolean = true,
    onResume: () -> Unit,
    onSaveState: (Int) -> Unit,
    onLoadState: (Int) -> Unit,
    onScreenshot: () -> Unit,
    onEditPad: () -> Unit,
    onReset: () -> Unit,
    onQuit: () -> Unit,
) {
    var panel by remember { mutableStateOf(Panel.MAIN) }
    BackHandler(enabled = panel != Panel.MAIN) { panel = Panel.MAIN }

    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.82f)).safeDrawingPadding()) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(24.dp)) {
            // Écran étroit (téléphone en portrait) : une seule colonne, le sous-panneau remplace la liste.
            val narrow = maxWidth < 640.dp
            val mainList: @Composable (Modifier) -> Unit = { mod ->
                Column(mod.fillMaxHeight().verticalScroll(rememberScrollState()).focusGroup()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        ReBoyLogo(size = 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(game.title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1)
                            Text("${game.platform.displayName} · ${profile.name}", color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    val first = remember { FocusRequester() }
                    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
                    Box(Modifier.focusRequester(first)) {
                        ActionRow(stringResource(R.string.resume), icon = Icons.Filled.PlayArrow, onClick = onResume)
                    }
                    ActionRow(stringResource(R.string.quick_save), icon = Icons.Filled.Save) { panel = Panel.SAVE }
                    ActionRow(stringResource(R.string.quick_load), icon = Icons.Filled.Download) { panel = Panel.LOAD }
                    ActionRow(stringResource(R.string.configure_console, game.platform.displayName), icon = Icons.Filled.SportsEsports) { panel = Panel.CONSOLE }
                    ActionRow(stringResource(R.string.quick_settings), icon = Icons.Filled.Tune) { panel = Panel.QUICK }
                    val remoteState by remote.state.collectAsStateWithLifecycle()
                    if (showRemote) ActionRow(
                        stringResource(R.string.remote_title),
                        subtitle = (remoteState as? RemoteSession.State.Connected)?.let { stringResource(R.string.remote_connected, it.pcName) }
                            ?: stringResource(R.string.remote_menu_subtitle),
                        icon = Icons.Filled.Cast,
                    ) { panel = Panel.REMOTE }
                    ActionRow(stringResource(R.string.pad_edit), icon = Icons.Filled.OpenWith, onClick = onEditPad)
                    ActionRow(stringResource(R.string.screenshot), icon = Icons.Filled.CameraAlt, onClick = onScreenshot)
                    ActionRow(stringResource(R.string.restart_game), icon = Icons.Filled.RestartAlt, onClick = onReset)
                    ActionRow(stringResource(R.string.quit_to_library), icon = Icons.AutoMirrored.Filled.ExitToApp, onClick = onQuit)
                }
            }
            val subPanel: @Composable (Modifier) -> Unit = { mod ->
                Box(mod.fillMaxHeight()) {
                    when (panel) {
                        Panel.MAIN -> Text(
                            stringResource(R.string.paused),
                            style = MaterialTheme.typography.displaySmall,
                            color = Color.White.copy(alpha = 0.3f),
                            modifier = Modifier.align(Alignment.Center),
                        )
                        Panel.SAVE -> SlotGrid(game, profile, title = stringResource(R.string.quick_save), onPick = { onSaveState(it); panel = Panel.MAIN })
                        Panel.LOAD -> SlotGrid(game, profile, title = stringResource(R.string.quick_load), onPick = onLoadState)
                        Panel.CONSOLE -> Column(Modifier.widthIn(max = 640.dp).verticalScroll(rememberScrollState()).focusGroup()) {
                            Text(stringResource(R.string.configure_console, game.platform.displayName), style = MaterialTheme.typography.titleLarge, color = Color.White)
                            Text(stringResource(R.string.applied_live), color = ReBoyColors.Muted)
                            ConsoleSettingsContent(game.platform)
                        }
                        Panel.QUICK -> QuickSettings(general)
                        Panel.REMOTE -> RemotePanel(remote, general, game.platform.isDualScreen)
                    }
                }
            }

            if (narrow) {
                if (panel == Panel.MAIN) {
                    mainList(Modifier.fillMaxWidth())
                } else {
                    Column(Modifier.fillMaxSize()) {
                        val back = remember { FocusRequester() }
                        LaunchedEffect(panel) { runCatching { back.requestFocus() } }
                        Box(Modifier.focusRequester(back)) {
                            ActionRow(stringResource(R.string.back), icon = Icons.AutoMirrored.Filled.ArrowBack) { panel = Panel.MAIN }
                        }
                        Spacer(Modifier.height(8.dp))
                        subPanel(Modifier.fillMaxWidth().weight(1f))
                    }
                }
            } else {
                Row(Modifier.fillMaxSize()) {
                    mainList(Modifier.width(320.dp))
                    Spacer(Modifier.width(24.dp))
                    subPanel(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SlotGrid(game: Game, profile: Profile, title: String, onPick: (Int) -> Unit) {
    val app = rememberApp()
    var refresh by remember { mutableIntStateOf(0) }
    Column {
        Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(12.dp))
        LazyVerticalGrid(
            columns = GridCells.Adaptive(170.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items((1..SLOT_COUNT).toList()) { slot ->
                val state = app.saves.stateFile(game, profile, slot)
                val thumb = app.saves.stateThumbnail(game, profile, slot)
                val image by rememberUriImage(if (thumb.exists()) Uri.fromFile(thumb) else null, 320, key = thumb.lastModified() + refresh)
                val shape = RoundedCornerShape(10.dp)
                Column(
                    Modifier
                        .reboyFocus(shape)
                        .background(ReBoyColors.Surface, shape)
                        .clickable { onPick(slot); refresh++ }
                        .padding(8.dp),
                ) {
                    Box(Modifier.fillMaxWidth().aspectRatio(game.platform.frameWidth.toFloat() / game.platform.frameHeight).background(Color.Black, RoundedCornerShape(6.dp))) {
                        image?.let { Image(it, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.slot_n, slot), color = Color.White)
                    Text(
                        if (state.exists()) DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(state.lastModified()))
                        else stringResource(R.string.slot_empty),
                        color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickSettings(general: GeneralSettings) {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).focusGroup()) {
        Text(stringResource(R.string.quick_settings), style = MaterialTheme.typography.titleLarge, color = Color.White)
        Spacer(Modifier.height(12.dp))
        StepperRow(stringResource(R.string.volume), general.masterVolume, 0..100, step = 10, format = { "$it %" }) { v ->
            scope.launch { app.settings.updateGeneral { it.copy(masterVolume = v) } }
        }
        ToggleRow(stringResource(R.string.mute), general.muted) { m -> scope.launch { app.settings.updateGeneral { it.copy(muted = m) } } }
        ToggleRow(stringResource(R.string.vibration), general.vibration) { v -> scope.launch { app.settings.updateGeneral { it.copy(vibration = v) } } }
        if (general.vibration) ChoiceRow(stringResource(R.string.vibration_strength), VibrationStrength.entries, general.vibrationStrength, { stringResource(it.label()) }) { v ->
            scope.launch { app.settings.updateGeneral { it.copy(vibrationStrength = v) } }
        }
        FluidityRow(general.fluidity) { f -> scope.launch { app.settings.updateGeneral { it.copy(fluidity = f) } } }
        ToggleRow(stringResource(R.string.show_fps), general.showFps) { s -> scope.launch { app.settings.updateGeneral { it.copy(showFps = s) } } }
    }
}
