package com.reboy.ui.settings

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.data.AzaharImport
import com.reboy.data.BiosMode
import com.reboy.data.ConsoleSettings
import com.reboy.data.GameOverrides
import com.reboy.data.GpuDriverManager
import com.reboy.data.MAX_N3DS_RESOLUTION
import com.reboy.data.N3dsAudioEmulation
import com.reboy.data.N3dsGraphicsApi
import com.reboy.data.N3dsPreset
import com.reboy.data.N3dsRegion
import com.reboy.data.N3dsRightAnalog
import com.reboy.data.N3dsStereoMode
import com.reboy.data.N3dsTextureFilter
import com.reboy.data.N3dsTextureSampling
import com.reboy.data.NdsLanguage
import com.reboy.data.NdsLayout
import com.reboy.data.PadSkin
import com.reboy.data.ScaleMode
import com.reboy.data.VideoFilter
import com.reboy.emulator.CoreRegistry
import com.reboy.emulator.MotionSensors
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.InfoRow
import com.reboy.ui.components.SectionHeader
import com.reboy.ui.components.StepperRow
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.components.label
import com.reboy.ui.components.rememberAnyFolderPicker
import com.reboy.ui.components.rememberZipFilePicker
import com.reboy.ui.navigation.rememberApp
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Paramètres d'une console (touches, image, son, BIOS). Utilisé dans Paramètres et dans le menu en jeu. */
@Composable
fun ConsoleSettingsContent(platform: Platform) {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by app.settings.console(platform).collectAsStateWithLifecycle(ConsoleSettings())
    val update: ((ConsoleSettings) -> ConsoleSettings) -> Unit = { t -> scope.launch { app.settings.updateConsole(platform, t) } }

    var gpuDrivers by remember(platform) {
        mutableStateOf(if (platform == Platform.N3DS) GpuDriverManager.list(context) else emptyList())
    }
    val importDriverTitle = stringResource(R.string.n3ds_driver_import)
    val importDriverFailed = stringResource(R.string.n3ds_driver_import_failed)
    val importDriverOk = stringResource(R.string.n3ds_driver_import_ok)
    val pickGpuDriver = rememberZipFilePicker(importDriverTitle) { uri ->
        scope.launch {
            val result = withContext(Dispatchers.IO) { GpuDriverManager.importZip(context, uri) }
            result.onSuccess { driver ->
                gpuDrivers = GpuDriverManager.list(context)
                update { it.copy(n3dsGraphicsApi = N3dsGraphicsApi.VULKAN, n3dsCustomDriverId = driver.id) }
                Toast.makeText(context, importDriverOk.format(driver.label), Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, importDriverFailed.format(err.message ?: "?"), Toast.LENGTH_LONG).show()
            }
        }
    }
    val importSdmcTitle = stringResource(R.string.n3ds_import_sdmc)
    val importSdmcOk = stringResource(R.string.n3ds_import_sdmc_ok)
    val importSdmcFailed = stringResource(R.string.n3ds_import_sdmc_failed)
    val pickSdmcFolder = rememberAnyFolderPicker(importSdmcTitle) { dir ->
        scope.launch {
            val count = app.saves.importN3dsSdmcFolder(dir)
            if (count >= 0) Toast.makeText(context, importSdmcOk.format(count), Toast.LENGTH_SHORT).show()
            else Toast.makeText(context, importSdmcFailed, Toast.LENGTH_LONG).show()
        }
    }

    // ---- Reprise des graphismes d'Azahar ----
    var azaharProgress by remember { mutableStateOf<Int?>(null) }
    val importAzahar: (File) -> Unit = { dir ->
        scope.launch {
            azaharProgress = 0
            val message = try {
                val r = AzaharImport.import(context, dir, app.saves, app.settings, app.library.games.value) { azaharProgress = it }
                gpuDrivers = GpuDriverManager.list(context)
                if (r.isEmpty) context.getString(R.string.n3ds_azahar_nothing)
                else context.getString(R.string.n3ds_azahar_ok, r.textureFiles, r.modFiles, r.drivers, r.games)
            } catch (e: CancellationException) {
                throw e
            } catch (_: AzaharImport.NoSpace) {
                context.getString(R.string.n3ds_no_space)
            } catch (e: Exception) {
                context.getString(R.string.n3ds_driver_import_failed, e.message ?: "?")
            } finally {
                azaharProgress = null
            }
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
    val pickAzaharFolder = rememberAnyFolderPicker(stringResource(R.string.n3ds_azahar_pick)) { dir ->
        if (AzaharImport.isAzaharFolder(dir)) importAzahar(dir)
        else Toast.makeText(context, R.string.n3ds_azahar_nothing, Toast.LENGTH_LONG).show()
    }

    val biosPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val name = app.bios.importCustom(platform, uri)
            if (name != null) update { it.copy(biosMode = BiosMode.CUSTOM, customBiosName = name) }
            else Toast.makeText(context, R.string.bios_import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // Les jeux Wii U tournent sur le PC : ici, seulement la manette
    val onPhone = platform != Platform.WIIU
    Column {
        if (onPhone) SectionHeader(stringResource(R.string.engine))
        val spec = CoreRegistry.engineFor(platform)
        if (onPhone) InfoRow(
            stringResource(R.string.engine),
            if (spec != null) stringResource(R.string.engine_details, spec.displayName, spec.license)
            else stringResource(R.string.engine_missing, platform.plannedEngine),
        )

        SectionHeader(stringResource(R.string.section_controls))
        KeyMappingList(platform, s.keyMap) { button, code -> update { it.copy(keyMap = it.keyMap + (button to code)) } }
        StepperRow(stringResource(R.string.pad_opacity), s.padOpacity, 10..100, step = 10, format = { "$it %" }) { v -> update { it.copy(padOpacity = v) } }
        ToggleRow(stringResource(R.string.pad_overlay), s.padOverlay, subtitle = stringResource(R.string.pad_overlay_hint)) { v -> update { it.copy(padOverlay = v) } }
        StepperRow(stringResource(R.string.pad_size), s.padSize, 60..160, step = 10, format = { "$it %" }) { v -> update { it.copy(padSize = v) } }
        ChoiceRow(stringResource(R.string.pad_skin), PadSkin.entries, s.padSkin, { stringResource(it.label()) }) { v -> update { it.copy(padSkin = v) } }

        if (onPhone) {
        SectionHeader(stringResource(R.string.section_video))
        ChoiceRow(stringResource(R.string.scale), ScaleMode.entries, s.scale, { stringResource(it.label()) }) { v -> update { it.copy(scale = v) } }
        ChoiceRow(stringResource(R.string.filter), VideoFilter.entries, s.filter, { stringResource(it.label()) }) { v -> update { it.copy(filter = v) } }
        if (platform == Platform.GBA || platform == Platform.GBC) {
            ToggleRow(stringResource(R.string.color_correction), s.colorCorrection) { v -> update { it.copy(colorCorrection = v) } }
            ToggleRow(stringResource(R.string.frame_blending), s.frameBlending, subtitle = stringResource(R.string.frame_blending_hint)) { v -> update { it.copy(frameBlending = v) } }
        }
        if (platform == Platform.N64) {
            StepperRow(
                stringResource(R.string.n3ds_resolution),
                s.n64ResolutionFactor,
                1..4,
                format = { "${it}× (${320 * it}×${240 * it})" },
                subtitle = stringResource(R.string.n3ds_restart_hint),
            ) { v -> update { it.copy(n64ResolutionFactor = v) } }
        }
        if (platform.isDualScreen) {
            ChoiceRow(stringResource(R.string.nds_layout_portrait), NdsLayout.entries, s.ndsLayout, { stringResource(it.label()) }) { v -> update { it.copy(ndsLayout = v) } }
            ChoiceRow(stringResource(R.string.nds_layout_landscape), NdsLayout.entries, s.ndsLayoutLandscape, { stringResource(it.label()) }) { v -> update { it.copy(ndsLayoutLandscape = v) } }
            ToggleRow(stringResource(R.string.nds_swap_screens), s.ndsSwapScreens) { v -> update { it.copy(ndsSwapScreens = v) } }
            ChoiceRow(stringResource(R.string.nds_language), NdsLanguage.entries, s.ndsLanguage, { stringResource(it.label()) }) { v -> update { it.copy(ndsLanguage = v) } }
        }
        StepperRow(stringResource(R.string.frame_skip), s.frameSkip, 0..3) { v -> update { it.copy(frameSkip = v) } }
        StepperRow(stringResource(R.string.game_speed), s.gameSpeed, 50..200, step = 5, format = { "$it %" }, subtitle = stringResource(R.string.game_speed_hint)) { v -> update { it.copy(gameSpeed = v) } }
        StepperRow(stringResource(R.string.fast_forward_speed), s.fastForwardSpeed, 2..8, format = { "×$it" }) { v -> update { it.copy(fastForwardSpeed = v) } }

        SectionHeader(stringResource(R.string.section_sound))
        StepperRow(stringResource(R.string.console_volume), s.volume, 0..100, step = 10, format = { "$it %" }) { v -> update { it.copy(volume = v) } }
        }

        if (platform == Platform.N3DS) {
            SectionHeader(stringResource(R.string.n3ds_section_graphics))
            val customPreset = stringResource(R.string.n3ds_preset_custom)
            ChoiceRow(
                stringResource(R.string.n3ds_preset),
                N3dsPreset.of(s).let { if (it == null) listOf<N3dsPreset?>(null) + N3dsPreset.entries else N3dsPreset.entries },
                N3dsPreset.of(s),
                { it?.let { p -> stringResource(p.label()) } ?: customPreset },
                subtitle = stringResource(R.string.n3ds_preset_hint),
            ) { p -> if (p != null) update { p.applyTo(it) } }
            ActionRow(
                stringResource(R.string.n3ds_azahar_import),
                subtitle = azaharProgress?.let { stringResource(R.string.n3ds_azahar_progress, it) }
                    ?: stringResource(R.string.n3ds_azahar_import_hint),
                icon = Icons.Filled.Download,
            ) {
                if (azaharProgress == null) scope.launch {
                    AzaharImport.find(app.saves)?.let(importAzahar) ?: pickAzaharFolder()
                }
            }
            ChoiceRow(
                stringResource(R.string.n3ds_graphics_api),
                N3dsGraphicsApi.entries,
                s.n3dsGraphicsApi,
                { stringResource(it.label()) },
                subtitle = stringResource(R.string.n3ds_restart_hint),
            ) { v -> update { it.copy(n3dsGraphicsApi = v) } }
            val systemDriverLabel = stringResource(R.string.n3ds_driver_system)
            val driverOptions = listOf<String?>(null) + gpuDrivers.map { it.id }
            val activeDriver = gpuDrivers.firstOrNull { it.id == s.n3dsCustomDriverId }
            ChoiceRow(
                stringResource(R.string.n3ds_driver_title),
                driverOptions,
                activeDriver?.id,
                { id -> gpuDrivers.firstOrNull { it.id == id }?.label ?: systemDriverLabel },
                subtitle = if (s.n3dsGraphicsApi == N3dsGraphicsApi.VULKAN) {
                    activeDriver?.let { "${it.label}\n${it.libraryName}" } ?: stringResource(R.string.n3ds_driver_system_hint)
                } else {
                    stringResource(R.string.n3ds_driver_vulkan_only)
                },
            ) { id -> update { it.copy(n3dsCustomDriverId = id) } }
            ActionRow(
                stringResource(R.string.n3ds_driver_import),
                subtitle = stringResource(R.string.n3ds_driver_import_hint),
                icon = Icons.Filled.Memory,
            ) { pickGpuDriver() }
            if (activeDriver != null) {
                ActionRow(
                    stringResource(R.string.n3ds_driver_delete),
                    subtitle = activeDriver.label,
                    icon = Icons.Filled.Delete,
                ) {
                    GpuDriverManager.delete(context, activeDriver.id)
                    gpuDrivers = GpuDriverManager.list(context)
                    update { it.copy(n3dsCustomDriverId = null) }
                }
            }
            StepperRow(
                stringResource(R.string.n3ds_resolution),
                s.n3dsResolutionFactor,
                1..MAX_N3DS_RESOLUTION,
                format = { "${it}× (${400 * it}×${240 * it})" },
            ) { v -> update { it.copy(n3dsResolutionFactor = v) } }
            ToggleRow(stringResource(R.string.n3ds_direct_display), s.n3dsDirectDisplay, subtitle = stringResource(R.string.n3ds_direct_display_hint)) { v -> update { it.copy(n3dsDirectDisplay = v) } }
            ToggleRow(stringResource(R.string.n3ds_hw_shader), s.n3dsHwShader, subtitle = stringResource(R.string.n3ds_restart_hint)) { v -> update { it.copy(n3dsHwShader = v) } }
            ToggleRow(stringResource(R.string.n3ds_shader_jit), s.n3dsShaderJit, subtitle = stringResource(R.string.n3ds_restart_hint)) { v -> update { it.copy(n3dsShaderJit = v) } }
            ToggleRow(stringResource(R.string.n3ds_accurate_mul), s.n3dsAccurateMul, subtitle = stringResource(R.string.n3ds_accurate_mul_hint)) { v -> update { it.copy(n3dsAccurateMul = v) } }
            ToggleRow(stringResource(R.string.n3ds_disk_shader_cache), s.n3dsDiskShaderCache, subtitle = stringResource(R.string.n3ds_disk_shader_cache_hint)) { v -> update { it.copy(n3dsDiskShaderCache = v) } }
            ChoiceRow(stringResource(R.string.n3ds_texture_filter), N3dsTextureFilter.entries, s.n3dsTextureFilter, { stringResource(it.label()) }) { v -> update { it.copy(n3dsTextureFilter = v) } }
            ChoiceRow(stringResource(R.string.n3ds_texture_sampling), N3dsTextureSampling.entries, s.n3dsTextureSampling, { stringResource(it.label()) }) { v -> update { it.copy(n3dsTextureSampling = v) } }
            ToggleRow(stringResource(R.string.n3ds_custom_textures), s.n3dsCustomTextures) { v -> update { it.copy(n3dsCustomTextures = v) } }
            ToggleRow(stringResource(R.string.n3ds_dump_textures), s.n3dsDumpTextures) { v -> update { it.copy(n3dsDumpTextures = v) } }

            SectionHeader(stringResource(R.string.n3ds_section_stereo))
            ChoiceRow(stringResource(R.string.n3ds_stereo_mode), N3dsStereoMode.entries, s.n3dsRender3d, { stringResource(it.label()) }) { v -> update { it.copy(n3dsRender3d = v) } }
            StepperRow(stringResource(R.string.n3ds_stereo_depth), s.n3dsFactor3d, 0..100, step = 10, format = { "$it %" }) { v -> update { it.copy(n3dsFactor3d = v) } }

            SectionHeader(stringResource(R.string.n3ds_section_system))
            ToggleRow(stringResource(R.string.n3ds_cpu_jit), s.n3dsCpuJit, subtitle = stringResource(R.string.n3ds_restart_hint)) { v -> update { it.copy(n3dsCpuJit = v) } }
            ToggleRow(stringResource(R.string.n3ds_fast_interp), s.n3dsFastInterp, subtitle = stringResource(R.string.n3ds_fast_interp_hint)) { v -> update { it.copy(n3dsFastInterp = v) } }
            StepperRow(stringResource(R.string.n3ds_cpu_clock), s.n3dsCpuClock, 25..400, step = 25, format = { "$it %" }) { v -> update { it.copy(n3dsCpuClock = v) } }
            ToggleRow(stringResource(R.string.n3ds_new_3ds), s.n3dsNew3ds, subtitle = stringResource(R.string.n3ds_new_3ds_hint)) { v -> update { it.copy(n3dsNew3ds = v) } }
            ChoiceRow(stringResource(R.string.n3ds_region), N3dsRegion.entries, s.n3dsRegion, { stringResource(it.label()) }) { v -> update { it.copy(n3dsRegion = v) } }
            ToggleRow(stringResource(R.string.n3ds_virtual_sd), s.n3dsVirtualSd, subtitle = stringResource(R.string.n3ds_restart_hint)) { v -> update { it.copy(n3dsVirtualSd = v) } }
            ActionRow(
                stringResource(R.string.n3ds_import_sdmc),
                subtitle = stringResource(R.string.n3ds_import_sdmc_hint),
                icon = Icons.Filled.FolderOpen,
            ) { pickSdmcFolder() }

            SectionHeader(stringResource(R.string.n3ds_section_audio))
            ChoiceRow(
                stringResource(R.string.n3ds_audio_emulation),
                N3dsAudioEmulation.entries,
                s.n3dsAudioEmulation,
                { stringResource(it.label()) },
                subtitle = stringResource(R.string.n3ds_restart_hint),
            ) { v -> update { it.copy(n3dsAudioEmulation = v) } }

            SectionHeader(stringResource(R.string.n3ds_section_input))
            ChoiceRow(stringResource(R.string.n3ds_right_analog), N3dsRightAnalog.entries, s.n3dsRightAnalog, { stringResource(it.label()) }) { v -> update { it.copy(n3dsRightAnalog = v) } }
            StepperRow(stringResource(R.string.n3ds_analog_deadzone), s.n3dsAnalogDeadzone, 0..35, step = 5, format = { "$it %" }) { v -> update { it.copy(n3dsAnalogDeadzone = v) } }
            ToggleRow(
                stringResource(R.string.n3ds_motion),
                s.n3dsMotion,
                subtitle = if (MotionSensors.hasGyroscope(context)) null else stringResource(R.string.n3ds_motion_no_gyro),
            ) { v -> update { it.copy(n3dsMotion = v) } }
            ChoiceRow(
                stringResource(R.string.n3ds_motion_sensitivity),
                listOf(10, 25, 50, 75, 100, 125, 150, 200),
                s.n3dsMotionSensitivity,
                { "$it %" },
            ) { v -> update { it.copy(n3dsMotionSensitivity = v) } }
        }

        if (onPhone && platform != Platform.RPGM && platform != Platform.N3DS && platform != Platform.N64) {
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
    val context = LocalContext.current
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
        if (game.platform == Platform.N3DS) {
            ChoiceRow(
                stringResource(R.string.n3ds_graphics_api),
                listOf<N3dsGraphicsApi?>(null) + N3dsGraphicsApi.entries,
                o.n3dsGraphicsApi,
                { it?.let { v -> stringResource(v.label()) } ?: inherit },
                subtitle = stringResource(R.string.n3ds_restart_hint),
            ) { v -> update { it.copy(n3dsGraphicsApi = v) } }
            ChoiceRow(
                stringResource(R.string.n3ds_resolution),
                listOf<Int?>(null) + (1..MAX_N3DS_RESOLUTION),
                o.n3dsResolutionFactor,
                { it?.let { r -> "${r}× (${400 * r}×${240 * r})" } ?: inherit },
                subtitle = stringResource(R.string.n3ds_restart_hint),
            ) { v -> update { it.copy(n3dsResolutionFactor = v) } }
            ChoiceRow(
                stringResource(R.string.n3ds_cpu_clock),
                listOf<Int?>(null, 50, 75, 100, 125, 150, 200, 300, 400),
                o.n3dsCpuClock,
                { it?.let { c -> "$c %" } ?: inherit },
            ) { v -> update { it.copy(n3dsCpuClock = v) } }
            var installing by remember { mutableStateOf(false) }
            val pickPack = rememberZipFilePicker(stringResource(R.string.n3ds_pack_install)) { uri ->
                scope.launch {
                    installing = true
                    val message = try {
                        when (val n = AzaharImport.installPack(context, uri, game, app.saves)) {
                            -1 -> context.getString(R.string.n3ds_pack_no_id)
                            0 -> context.getString(R.string.n3ds_pack_empty)
                            else -> context.getString(R.string.n3ds_pack_ok, n)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: AzaharImport.NoSpace) {
                        context.getString(R.string.n3ds_no_space)
                    } catch (e: Exception) {
                        context.getString(R.string.n3ds_driver_import_failed, e.message ?: "?")
                    } finally {
                        installing = false
                    }
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
            ActionRow(
                stringResource(R.string.n3ds_pack_install),
                subtitle = stringResource(if (installing) R.string.n3ds_pack_installing else R.string.n3ds_pack_hint),
                icon = Icons.Filled.Download,
            ) { if (!installing) pickPack() }
        }

        ChoiceRow(
            stringResource(R.string.game_speed),
            listOf<Int?>(null, 50, 75, 90, 100, 110, 125, 150, 175, 200),
            o.gameSpeed,
            { it?.let { v -> "$v %" } ?: inherit },
            subtitle = stringResource(R.string.game_speed_hint),
        ) { v -> update { it.copy(gameSpeed = v) } }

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
