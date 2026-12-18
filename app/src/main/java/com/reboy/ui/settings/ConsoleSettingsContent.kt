package com.reboy.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.data.BiosMode
import com.reboy.data.ConsoleSettings
import com.reboy.data.GameOverrides
import com.reboy.data.NdsLanguage
import com.reboy.data.NdsLayout
import com.reboy.data.ScaleMode
import com.reboy.data.VideoFilter
import com.reboy.emulator.CoreRegistry
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.InfoRow
import com.reboy.ui.components.SectionHeader
import com.reboy.ui.components.StepperRow
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.components.label
import com.reboy.ui.navigation.rememberApp
import kotlinx.coroutines.launch

/** Paramètres d'une console (touches, image, son, BIOS). Utilisé dans Paramètres et dans le menu en jeu. */
@Composable
fun ConsoleSettingsContent(platform: Platform) {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by app.settings.console(platform).collectAsStateWithLifecycle(ConsoleSettings())
    val update: ((ConsoleSettings) -> ConsoleSettings) -> Unit = { t -> scope.launch { app.settings.updateConsole(platform, t) } }

    val biosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val name = app.bios.importCustom(platform, uri)
            if (name != null) update { it.copy(biosMode = BiosMode.CUSTOM, customBiosName = name) }
            else Toast.makeText(context, R.string.bios_import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    Column {
        SectionHeader(stringResource(R.string.engine))
        val spec = CoreRegistry.engineFor(platform)
        InfoRow(
            stringResource(R.string.engine),
            if (spec != null) stringResource(R.string.engine_details, spec.displayName, spec.license)
            else stringResource(R.string.engine_missing, platform.plannedEngine),
        )

        SectionHeader(stringResource(R.string.section_controls))
        KeyMappingList(platform, s.keyMap) { button, code -> update { it.copy(keyMap = it.keyMap + (button to code)) } }
        StepperRow(stringResource(R.string.pad_opacity), s.padOpacity, 10..100, step = 10, format = { "$it %" }) { v -> update { it.copy(padOpacity = v) } }
        ToggleRow(stringResource(R.string.pad_overlay), s.padOverlay, subtitle = stringResource(R.string.pad_overlay_hint)) { v -> update { it.copy(padOverlay = v) } }
        StepperRow(stringResource(R.string.pad_size), s.padSize, 60..160, step = 10, format = { "$it %" }) { v -> update { it.copy(padSize = v) } }

        SectionHeader(stringResource(R.string.section_video))
        ChoiceRow(stringResource(R.string.scale), ScaleMode.entries, s.scale, { stringResource(it.label()) }) { v -> update { it.copy(scale = v) } }
        ChoiceRow(stringResource(R.string.filter), VideoFilter.entries, s.filter, { stringResource(it.label()) }) { v -> update { it.copy(filter = v) } }
        if (platform == Platform.GBA || platform == Platform.GBC) {
            ToggleRow(stringResource(R.string.color_correction), s.colorCorrection) { v -> update { it.copy(colorCorrection = v) } }
            ToggleRow(stringResource(R.string.frame_blending), s.frameBlending, subtitle = stringResource(R.string.frame_blending_hint)) { v -> update { it.copy(frameBlending = v) } }
        }
        if (platform.isDualScreen) {
            ChoiceRow(stringResource(R.string.nds_layout_portrait), NdsLayout.entries, s.ndsLayout, { stringResource(it.label()) }) { v -> update { it.copy(ndsLayout = v) } }
            ChoiceRow(stringResource(R.string.nds_layout_landscape), NdsLayout.entries, s.ndsLayoutLandscape, { stringResource(it.label()) }) { v -> update { it.copy(ndsLayoutLandscape = v) } }
            ToggleRow(stringResource(R.string.nds_swap_screens), s.ndsSwapScreens) { v -> update { it.copy(ndsSwapScreens = v) } }
            ChoiceRow(stringResource(R.string.nds_language), NdsLanguage.entries, s.ndsLanguage, { stringResource(it.label()) }) { v -> update { it.copy(ndsLanguage = v) } }
        }
        StepperRow(stringResource(R.string.frame_skip), s.frameSkip, 0..3) { v -> update { it.copy(frameSkip = v) } }
        StepperRow(stringResource(R.string.fast_forward_speed), s.fastForwardSpeed, 2..8, format = { "×$it" }) { v -> update { it.copy(fastForwardSpeed = v) } }

        SectionHeader(stringResource(R.string.section_sound))
        StepperRow(stringResource(R.string.console_volume), s.volume, 0..100, step = 10, format = { "$it %" }) { v -> update { it.copy(volume = v) } }

        if (platform != Platform.RPGM && platform != Platform.N3DS) {
        SectionHeader(stringResource(R.string.bios))
        ChoiceRow(
            stringResource(R.string.bios),
            BiosMode.entries,
            s.biosMode,
            { stringResource(it.label()) },
            subtitle = if (s.biosMode == BiosMode.CUSTOM) s.customBiosName ?: stringResource(R.string.bios_none_chosen)
            else stringResource(R.string.bios_builtin_hint),
        ) { v ->
            if (v == BiosMode.CUSTOM && s.customBiosName == null) biosPicker.launch(arrayOf("*/*"))
            else update { it.copy(biosMode = v) }
        }
        ActionRow(stringResource(R.string.bios_choose_file), icon = Icons.Filled.Memory) { biosPicker.launch(arrayOf("*/*")) }
        }

        SectionHeader("")
        ActionRow(stringResource(R.string.reset_defaults), icon = Icons.Filled.RestartAlt) { scope.launch { app.settings.resetConsole(platform) } }
    }
}

/** Réglages propres à un jeu : chaque valeur peut rester « comme la console ». */
@Composable
fun GameSettingsContent(game: Game) {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val o by app.settings.game(game.id).collectAsStateWithLifecycle(GameOverrides())
    val console by app.settings.console(game.platform).collectAsStateWithLifecycle(ConsoleSettings())
    val update: ((GameOverrides) -> GameOverrides) -> Unit = { t -> scope.launch { app.settings.updateGame(game.id, t) } }
    val inherit = stringResource(R.string.same_as_console)

    Column {
        SectionHeader(stringResource(R.string.section_video))
        ChoiceRow(stringResource(R.string.scale), listOf<ScaleMode?>(null) + ScaleMode.entries, o.scale, { it?.let { v -> stringResource(v.label()) } ?: inherit }) { v -> update { it.copy(scale = v) } }
        ChoiceRow(stringResource(R.string.filter), listOf<VideoFilter?>(null) + VideoFilter.entries, o.filter, { it?.let { v -> stringResource(v.label()) } ?: inherit }) { v -> update { it.copy(filter = v) } }
        if (game.platform.isDualScreen) {
            ChoiceRow(stringResource(R.string.nds_layout), listOf<NdsLayout?>(null) + NdsLayout.entries, o.ndsLayout, { it?.let { v -> stringResource(v.label()) } ?: inherit }) { v -> update { it.copy(ndsLayout = v) } }
        }

        SectionHeader(stringResource(R.string.section_sound))
        StepperRow(stringResource(R.string.game_volume), o.volume ?: 100, 0..100, step = 10, format = { "$it %" }) { v -> update { it.copy(volume = v) } }

        SectionHeader(stringResource(R.string.section_controls))
        ToggleRow(stringResource(R.string.custom_keys_for_game), o.keyMap != null) { on ->
            update { it.copy(keyMap = if (on) console.keyMap else null) }
        }
        o.keyMap?.let { map ->
            KeyMappingList(game.platform, map) { button, code -> update { it.copy(keyMap = (it.keyMap ?: console.keyMap) + (button to code)) } }
        }

        SectionHeader("")
        ActionRow(stringResource(R.string.reset_game_settings), icon = Icons.Filled.RestartAlt) { update { GameOverrides() } }
    }
}
