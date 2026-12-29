package com.reboy.ui.settings

import java.util.UUID
import java.io.File
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.foundation.horizontalScroll
import androidx.activity.result.PickVisualMediaRequest
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Platform
import com.reboy.core.Profile
import com.reboy.data.BackgroundStyle
import com.reboy.data.GeneralSettings
import com.reboy.data.StartInterface
import com.reboy.data.VibrationStrength
import com.reboy.ui.components.ActionRow
import com.reboy.ui.cast.CastSetupContent
import androidx.compose.material.icons.filled.Cast
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.InfoRow
import com.reboy.ui.components.ProfileAvatar
import com.reboy.ui.components.SectionHeader
import com.reboy.ui.components.StepperRow
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.components.label
import com.reboy.ui.components.rememberGameFolderPicker
import com.reboy.ui.components.reboyFocus
import com.reboy.ui.game.FluidityRow
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import com.reboy.util.AppLanguage
import kotlinx.coroutines.launch
import android.widget.Toast
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FileDownload
import com.reboy.core.Game
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.saves.OpenSaveDocument
import com.reboy.ui.sync.SyncSection
import com.reboy.ui.saves.importSave
import com.reboy.ui.saves.openReBoyFolder
import com.reboy.ui.saves.rememberKeepSavesRequest

/**
 * Paramètres. Même contenu dans l'interface simple et dans le mode ReBoy ([immersive] = fond transparent).
 * Sections : général, profils, bibliothèque, sauvegardes, GBA, GBC, NDS, jeu, à propos.
 */
@Composable
fun SettingsScreen(initialSection: String, gameId: String?, immersive: Boolean, onBack: () -> Unit) {
    var section by rememberSaveable(initialSection, gameId) { mutableStateOf(initialSection) }
    val goBack: () -> Unit = { if (section.isNotEmpty() && section != initialSection) section = "" else onBack() }
    BackHandler(onBack = goBack)

    val app = rememberApp()
    val games by app.library.games.collectAsStateWithLifecycle()
    val game = gameId?.let { id -> games.firstOrNull { it.id == id } }

    val title = when (section) {
        "general" -> stringResource(R.string.settings_general)
        "profiles" -> stringResource(R.string.profiles)
        "library" -> stringResource(R.string.library)
        "saves" -> stringResource(R.string.saves)
        "about" -> stringResource(R.string.about)
        "cast" -> stringResource(R.string.cast_title)
        "game" -> game?.title ?: stringResource(R.string.game_settings)
        else -> Platform.fromId(section)?.let { stringResource(R.string.settings_console, it.displayName) }
            ?: stringResource(R.string.settings)
    }

    Box(
        Modifier
            .fillMaxSize()
            .then(if (immersive) Modifier else Modifier.background(Color.Black).safeDrawingPadding()),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White) }
                // En mode ReBoy, la barre du haut affiche déjà « Paramètres » : pas de second titre à la racine.
                if (!(immersive && section.isEmpty())) {
                    Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White)
                }
            }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .widthIn(max = 760.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 8.dp)
                        .focusGroup(),
                ) {
                    when (section) {
                        "general" -> GeneralSection()
                        "profiles" -> ProfilesSection()
                        "library" -> LibrarySection()
                        "saves" -> SavesSection()
                        "about" -> AboutSection()
                        "cast" -> CastSetupContent()
                        "game" -> if (game != null) GameSettingsContent(game) else Text(stringResource(R.string.game_not_found), color = ReBoyColors.Muted)
                        else -> {
                            val platform = Platform.fromId(section)
                            if (platform != null) ConsoleSettingsContent(platform) else RootSection(onOpen = { section = it })
                        }
                    }
                    Spacer(Modifier.padding(24.dp))
                }
            }
        }
    }
}

@Composable
private fun RootSection(onOpen: (String) -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    SectionHeader(stringResource(R.string.settings_general))
    Box(Modifier.focusRequester(first)) {
        ActionRow(stringResource(R.string.settings_general), stringResource(R.string.settings_general_hint), Icons.Filled.Tune) { onOpen("general") }
    }
    ActionRow(stringResource(R.string.background), stringResource(R.string.background_choose_image), Icons.Filled.Wallpaper) { onOpen("general") }
    ActionRow(stringResource(R.string.profiles), stringResource(R.string.profiles_hint), Icons.Filled.Person) { onOpen("profiles") }
    ActionRow(stringResource(R.string.library), stringResource(R.string.library_hint), Icons.Filled.FolderOpen) { onOpen("library") }
    ActionRow(stringResource(R.string.saves), stringResource(R.string.saves_hint), Icons.Filled.Save) { onOpen("saves") }
    val pad = rememberApp().pad
    ActionRow(stringResource(R.string.pad_mode_title), stringResource(R.string.pad_mode_hint), Icons.Filled.Gamepad) { pad.start() }
    ActionRow(stringResource(R.string.cast_title), stringResource(R.string.cast_hint), Icons.Filled.Cast) { onOpen("cast") }
    SectionHeader(stringResource(R.string.consoles))
    Platform.entries.forEach { p ->
        ActionRow(stringResource(R.string.settings_console, p.displayName), stringResource(if (p == Platform.WIIU) R.string.wiiu_hint else R.string.console_hint), Icons.Filled.SportsEsports) { onOpen(p.id) }
    }
    SectionHeader("")
    ActionRow(stringResource(R.string.about), null, Icons.Filled.Info) { onOpen("about") }
}

@Composable
private fun GeneralSection() {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val g by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val update: ((GeneralSettings) -> GeneralSettings) -> Unit = { t -> scope.launch { app.settings.updateGeneral(t) } }
    val context = LocalContext.current
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            update { it.copy(background = BackgroundStyle.CUSTOM_IMAGE, customBackgroundUri = uri.toString()) }
        }
    }

    SectionHeader(stringResource(R.string.section_sound))
    StepperRow(stringResource(R.string.volume), g.masterVolume, 0..100, step = 5, format = { "$it %" }) { v -> update { it.copy(masterVolume = v) } }
    ToggleRow(stringResource(R.string.mute), g.muted) { v -> update { it.copy(muted = v) } }
    ToggleRow(stringResource(R.string.ui_sounds), g.uiSounds) { v -> update { it.copy(uiSounds = v) } }
    ToggleRow(stringResource(R.string.play_in_background), g.playInBackground) { v -> update { it.copy(playInBackground = v) } }

    SectionHeader(stringResource(R.string.section_display))
    ChoiceRow(stringResource(R.string.settings_language), AppLanguage.entries, AppLanguage.current(), { stringResource(it.label) }) { AppLanguage.apply(it) }
    ChoiceRow(stringResource(R.string.settings_start_interface), StartInterface.entries, g.startInterface, { stringResource(it.label()) }) { v -> update { it.copy(startInterface = v) } }
    ChoiceRow(stringResource(R.string.background), BackgroundStyle.entries, g.background, { stringResource(it.label()) }) { v ->
        if (v == BackgroundStyle.CUSTOM_IMAGE && g.customBackgroundUri == null) imagePicker.launch(arrayOf("image/*", "video/*"))
        else update { it.copy(background = v) }
    }
    ActionRow(stringResource(R.string.background_choose_image), icon = Icons.Filled.Wallpaper) { imagePicker.launch(arrayOf("image/*", "video/*")) }
    FluidityRow(g.fluidity) { f -> update { it.copy(fluidity = f) } }
    ToggleRow(stringResource(R.string.show_fps), g.showFps) { v -> update { it.copy(showFps = v) } }

    SectionHeader(stringResource(R.string.section_controllers))
    ToggleRow(stringResource(R.string.vibration), g.vibration, stringResource(R.string.vibration_hint)) { v -> update { it.copy(vibration = v) } }
    if (g.vibration) ChoiceRow(stringResource(R.string.vibration_strength), VibrationStrength.entries, g.vibrationStrength, { stringResource(it.label()) }) { v -> update { it.copy(vibrationStrength = v) } }
    ToggleRow(stringResource(R.string.auto_virtual_pad), g.autoVirtualPad, stringResource(R.string.auto_virtual_pad_hint)) { v -> update { it.copy(autoVirtualPad = v) } }
}

@Composable
private fun ProfilesSection() {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val g by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val profiles by app.settings.profiles.collectAsStateWithLifecycle(emptyList())
    var editing by remember { mutableStateOf<Profile?>(null) }
    var creating by remember { mutableStateOf(false) }

    SectionHeader(stringResource(R.string.profiles_active))
    profiles.forEach { p ->
        val shape = RoundedCornerShape(12.dp)
        val active = p.id == g.activeProfileId || (profiles.none { it.id == g.activeProfileId } && p == profiles.first())
        Row(
            Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .reboyFocus(shape)
                .background(if (active) Color.White.copy(alpha = 0.12f) else ReBoyColors.Surface, shape)
                .clickable { scope.launch { app.settings.updateGeneral { it.copy(activeProfileId = p.id) } } }
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ProfileAvatar(p.avatar, photo = p.photo)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, color = Color.White, style = MaterialTheme.typography.titleMedium)
                if (active) Text(stringResource(R.string.profile_in_use), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { editing = p }) { Text(stringResource(R.string.edit), color = Color.White) }
        }
    }
    ActionRow(stringResource(R.string.profile_add), icon = Icons.Filled.Add) { creating = true }

    if (creating || editing != null) {
        ProfileDialog(
            initial = editing,
            canDelete = editing != null && profiles.size > 1,
            onSave = { name, avatar, photo ->
                scope.launch {
                    val e = editing
                    if (e != null) app.settings.updateProfile(e.copy(name = name, avatar = avatar, photo = photo))
                    else app.settings.addProfile(name, avatar, photo)
                }
                creating = false; editing = null
            },
            onDelete = { editing?.let { p -> scope.launch { app.settings.deleteProfile(p.id) } }; editing = null },
            onDismiss = { creating = false; editing = null },
        )
    }
}

@Composable
private fun ProfileDialog(
    initial: Profile?,
    canDelete: Boolean,
    onSave: (String, Int, String?) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var avatar by remember { mutableIntStateOf(initial?.avatar ?: 0) }
    var photo by remember { mutableStateOf(initial?.photo) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Photo de la galerie : copiée dans l'appli pour rester disponible même si l'original est supprimé
    val photoPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            photo = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(context.filesDir, "avatars").apply { mkdirs() }
                    val out = File(dir, "${UUID.randomUUID()}.img")
                    context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                    out.absolutePath
                }.getOrNull()
            } ?: photo
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ReBoyColors.Surface,
        title = { Text(stringResource(if (initial == null) R.string.profile_add else R.string.profile_edit)) },
        text = {
            Column {
                OutlinedTextField(name, { name = it.take(24) }, label = { Text(stringResource(R.string.profile_name)) }, singleLine = true)
                Spacer(Modifier.padding(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProfileAvatar(avatar, size = 56.dp, photo = photo)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        TextButton(onClick = {
                            photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                        }) { Text(stringResource(R.string.profile_photo_choose), color = Color.White) }
                        if (photo != null) {
                            TextButton(onClick = { photo = null }) { Text(stringResource(R.string.profile_photo_remove), color = ReBoyColors.Muted) }
                        }
                    }
                }
                Spacer(Modifier.padding(4.dp))
                Text(stringResource(R.string.profile_avatar), color = ReBoyColors.Muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState())) {
                    (0 until Profile.AVATAR_COUNT).forEach { i ->
                        Box(
                            Modifier
                                .background(if (i == avatar) Color.White.copy(alpha = 0.3f) else Color.Transparent, RoundedCornerShape(50))
                                .clickable { avatar = i; photo = null }
                                .padding(3.dp),
                        ) { ProfileAvatar(i, size = 30.dp) }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name, avatar, photo) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save), color = Color.White) }
        },
        dismissButton = {
            Row {
                if (canDelete) TextButton(onClick = onDelete) { Icon(Icons.Filled.Delete, null, tint = Color.White); Text(stringResource(R.string.delete), color = Color.White) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel), color = Color.White) }
            }
        },
    )
}

@Composable
private fun LibrarySection() {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val addFolder = rememberGameFolderPicker()
    val games by app.library.games.collectAsStateWithLifecycle()

    Platform.onPhone.forEach { platform ->
        val folders by app.library.folders(platform).collectAsStateWithLifecycle(emptySet())
        val count = games.count { it.platform == platform }
        SectionHeader("${platform.displayName} · ${pluralStringResource(R.plurals.games_count, count, count)}")
        folders.forEach { folder ->
            val label = com.reboy.data.LibraryRepository.folderLabel(folder)
            ActionRow(label, stringResource(R.string.folder_remove_hint), Icons.Filled.Delete) {
                scope.launch { app.library.removeFolder(platform, folder) }
            }
        }
        ActionRow(stringResource(R.string.add_folder_for, platform.displayName), icon = Icons.Filled.Add) {
            addFolder(platform)
        }
    }
    SectionHeader("")
    ActionRow(stringResource(R.string.rescan), icon = Icons.Filled.Refresh) { scope.launch { app.library.refresh() } }
}

@Composable
private fun SavesSection() {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val g by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val profile = rememberActiveProfile()
    val games by app.library.games.collectAsStateWithLifecycle()

    // L'état de l'accès aux fichiers peut changer quand le joueur revient des réglages d'Android
    var keepVersion by remember { mutableIntStateOf(0) }
    val keeping = remember(keepVersion) { app.saves.usesPublicFolder }
    val folderPath = remember(keepVersion) { app.saves.root.path }
    val requestKeep = rememberKeepSavesRequest { keepVersion++ }

    var chooseGame by remember { mutableStateOf(false) }
    var importFor by remember { mutableStateOf<Game?>(null) }
    val importer = rememberLauncherForActivityResult(OpenSaveDocument()) { uri ->
        val game = importFor
        if (uri != null && game != null) scope.launch { importSave(context, app.saves, game, profile, uri) }
    }
    val exportAll = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) scope.launch {
            val n = app.saves.exportAll(uri)
            val msg = if (n < 0) context.getString(R.string.save_export_failed) else context.getString(R.string.export_all_done, n)
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    ToggleRow(stringResource(R.string.auto_save_on_exit), g.autoSaveOnExit, stringResource(R.string.auto_save_on_exit_hint)) { v ->
        scope.launch { app.settings.updateGeneral { it.copy(autoSaveOnExit = v) } }
    }

    SyncSection()

    SectionHeader(stringResource(R.string.saves_folder))
    ToggleRow(
        stringResource(R.string.saves_keep_title),
        keeping,
        stringResource(if (keeping) R.string.saves_keep_hint_on else R.string.saves_keep_hint_off),
    ) { on -> if (on && !keeping) requestKeep() }
    InfoRow(stringResource(R.string.saves_folder_path), folderPath)
    ActionRow(stringResource(R.string.open_folder), stringResource(R.string.open_folder_hint), Icons.Filled.FolderOpen) {
        openReBoyFolder(context, app.saves)
    }

    SectionHeader(stringResource(R.string.saves))
    ActionRow(stringResource(R.string.import_for_game), stringResource(R.string.import_for_game_hint), Icons.Filled.FileDownload) {
        if (games.isEmpty()) Toast.makeText(context, R.string.no_games, Toast.LENGTH_SHORT).show() else chooseGame = true
    }
    ActionRow(stringResource(R.string.export_all), stringResource(R.string.export_all_hint), Icons.Filled.CloudUpload) {
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
        exportAll.launch("ReBoy-sauvegardes-$date.zip")
    }
    Spacer(Modifier.padding(6.dp))
    Text(stringResource(R.string.saves_export_hint), color = ReBoyColors.Muted, modifier = Modifier.padding(horizontal = 4.dp))

    SectionHeader(stringResource(R.string.saves_formats_title))
    Text(stringResource(R.string.saves_formats_text), color = ReBoyColors.Muted, modifier = Modifier.padding(horizontal = 4.dp))

    if (chooseGame) {
        AlertDialog(
            onDismissRequest = { chooseGame = false },
            containerColor = ReBoyColors.Surface,
            title = { Text(stringResource(R.string.choose_game), color = Color.White) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    Platform.onPhone.forEach { platform ->
                        val list = games.filter { it.platform == platform }.sortedBy { it.title.lowercase() }
                        if (list.isNotEmpty()) {
                            SectionHeader(platform.displayName)
                            list.forEach { game ->
                                ActionRow(game.title, icon = Icons.Filled.SportsEsports) {
                                    chooseGame = false
                                    importFor = game
                                    importer.launch(arrayOf("*/*"))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chooseGame = false }) { Text(stringResource(R.string.cancel), color = Color.White) } },
        )
    }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var autoCheck by remember { mutableStateOf(com.reboy.update.UpdateManager.isAutoCheck(context)) }
    InfoRow(stringResource(R.string.app_name), com.reboy.BuildConfig.VERSION_NAME)
    SectionHeader(stringResource(R.string.update_section))
    ActionRow(stringResource(R.string.update_check_now), null, Icons.Filled.Refresh) {
        com.reboy.update.UpdateManager.showPrompt()
        scope.launch { com.reboy.update.UpdateManager.check(context, userAsked = true) }
    }
    ToggleRow(stringResource(R.string.update_auto), autoCheck, stringResource(R.string.update_auto_hint)) { v ->
        autoCheck = v
        com.reboy.update.UpdateManager.setAutoCheck(context, v)
    }
    InfoRow(stringResource(R.string.license), "GPL-3.0")
    SectionHeader(stringResource(R.string.engines))
    Platform.onPhone.forEach { p ->
        val spec = com.reboy.emulator.CoreRegistry.engineFor(p)
        InfoRow(p.displayName, spec?.let { "${it.displayName} (${it.license})" } ?: stringResource(R.string.engine_missing, p.plannedEngine))
    }
    SectionHeader("")
    Text(stringResource(R.string.about_text), color = ReBoyColors.Muted, modifier = Modifier.padding(horizontal = 4.dp))
}
