package com.reboy.ui.reboy

import android.net.Uri
import android.view.KeyEvent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.reboy.input.InputHub
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ExitToApp
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Gamepad
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.data.GeneralSettings
import com.reboy.ui.components.AnimatedBackground
import com.reboy.ui.components.CartridgeCard
import com.reboy.ui.components.CartridgeShape
import androidx.compose.foundation.border
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.GameActionsContent
import com.reboy.ui.components.GameCover
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.components.StepperRow
import com.reboy.ui.components.ToggleRow
import com.reboy.ui.components.findActivity
import com.reboy.ui.components.label
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.components.reboyFocus
import com.reboy.ui.game.FluidityRow
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.settings.SettingsScreen
import com.reboy.ui.theme.PixelTitle
import com.reboy.ui.theme.ReBoyColors
import com.reboy.data.BackgroundStyle
import kotlinx.coroutines.launch

private enum class Tab { HOME, LIBRARY, SETTINGS }
private enum class LibrarySort { NAME, RECENT, FAVORITES }

/**
 * Mode ReBoy : interface plein écran pensée pour la manette.
 * Start = menu principal, Select = menu rapide, L/R = changer de console dans la bibliothèque.
 */
@Composable
fun ReBoyModeScreen(onPlay: (Game) -> Unit, onExitMode: () -> Unit) {
    val app = rememberApp()
    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val games by app.library.games.collectAsStateWithLifecycle()
    val profile = rememberActiveProfile()
    val context = LocalContext.current
    val gamepad = remember { InputHub.isGamepadConnected(context) }

    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var sideMenu by rememberSaveable { mutableStateOf(false) }
    var quickMenu by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Game?>(null) }
    var settingsSection by rememberSaveable { mutableStateOf("") }
    var settingsGameId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryPlatform by rememberSaveable { mutableStateOf(Platform.GBA) }
    // Accueil : une seule rangée avec tous les jeux (pas d'onglets), L / R sautent de 5 jeux
    val homeFilter: Platform? = null
    var homeJump by remember { mutableStateOf(0 to 0) }
    var focusedGame by remember { mutableStateOf<Game?>(null) }
    var intro by remember { mutableStateOf(!BootIntro.shown) }
    val homeFilters = remember { listOf<Platform?>(null) + Platform.onPhone }

    BackHandler {
        when {
            detail != null -> detail = null
            sideMenu -> sideMenu = false
            quickMenu -> quickMenu = false
            tab != Tab.HOME -> tab = Tab.HOME
            else -> sideMenu = true
        }
    }

    // Start / Select / L / R captés au niveau de l'activité : ils marchent même sans focus (après un toucher)
    DisposableEffect(Unit) {
        InputHub.shortcuts = handler@{ e ->
            val code = e.keyCode
            val handled = code == KeyEvent.KEYCODE_BUTTON_START || code == KeyEvent.KEYCODE_MENU ||
                code == KeyEvent.KEYCODE_BUTTON_SELECT ||
                ((code == KeyEvent.KEYCODE_BUTTON_L1 || code == KeyEvent.KEYCODE_BUTTON_R1) && detail == null && tab != Tab.SETTINGS)
            if (!handled || intro) return@handler false
            if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0) return@handler true
            when (code) {
                KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_MENU -> { sideMenu = !sideMenu; quickMenu = false }
                KeyEvent.KEYCODE_BUTTON_SELECT -> { quickMenu = !quickMenu; sideMenu = false }
                else -> {
                    val step = if (code == KeyEvent.KEYCODE_BUTTON_L1) -1 else 1
                    if (tab == Tab.HOME) {
                        homeJump = step * 5 to homeJump.second + 1
                    } else if (tab == Tab.LIBRARY) {
                        val all = Platform.onPhone
                        libraryPlatform = all[(libraryPlatform.ordinal + step + all.size) % all.size]
                    }
                }
            }
            true
        }
        onDispose { InputHub.shortcuts = null }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        val short = maxHeight < 480.dp
        AnimatedBackground(general.background, general.customBackgroundUri?.let(Uri::parse))
        if (tab == Tab.HOME) CoverBackdrop(focusedGame?.coverUri)

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            // Barre du haut (le titre est masqué dans Paramètres, qui a déjà le sien)
            Row(Modifier.fillMaxWidth().padding(horizontal = if (compact) 14.dp else 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clickable { sideMenu = true }) { ReBoyLogo(size = if (compact) 32.dp else 36.dp) }
                Spacer(Modifier.width(12.dp))
                if (tab != Tab.SETTINGS) {
                    Text(
                        when (tab) {
                            Tab.HOME -> stringResource(R.string.home)
                            else -> stringResource(R.string.library)
                        },
                        style = MaterialTheme.typography.titleLarge, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.weight(1f))
                StatusCluster(profile, compact = compact)
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    Tab.HOME -> ConsoleHome(
                        games = games,
                        filter = homeFilter,
                        onFilter = {},
                        onPlay = onPlay,
                        onDetails = { detail = it },
                        onAddGames = { settingsSection = "library"; settingsGameId = null; tab = Tab.SETTINGS },
                        onFocusedGame = { focusedGame = it },
                        dock = listOf(
                            DockItem(Icons.AutoMirrored.Filled.ViewList, stringResource(R.string.library)) { tab = Tab.LIBRARY },
                            DockItem(Icons.Filled.Person, stringResource(R.string.profiles)) {
                                settingsSection = "profiles"; settingsGameId = null; tab = Tab.SETTINGS
                            },
                            DockItem(Icons.Filled.Tune, stringResource(R.string.quick_menu)) { quickMenu = true },
                            DockItem(Icons.Filled.Settings, stringResource(R.string.settings)) {
                                settingsSection = ""; settingsGameId = null; tab = Tab.SETTINGS
                            },
                            DockItem(Icons.AutoMirrored.Filled.ExitToApp, stringResource(R.string.interface_simple), onExitMode),
                        ),
                        takeFocus = detail == null && !sideMenu && !quickMenu && !intro,
                        short = short,
                        compact = compact,
                        jump = homeJump,
                    )
                    Tab.LIBRARY -> LibraryTab(games, libraryPlatform, onPlatform = { libraryPlatform = it }, onOpen = { detail = it })
                    Tab.SETTINGS -> SettingsScreen(
                        initialSection = settingsSection,
                        gameId = settingsGameId,
                        immersive = true,
                        onBack = { tab = Tab.HOME; settingsSection = ""; settingsGameId = null },
                    )
                }
            }

            if (!short && (!compact || gamepad)) ButtonHints(tab)
        }

        // Fiche du jeu
        AnimatedVisibility(visible = detail != null, enter = fadeIn(), exit = fadeOut()) {
            val game = detail?.let { d -> games.firstOrNull { it.id == d.id } ?: d }
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.8f)).clickable { detail = null }, contentAlignment = Alignment.Center) {
                if (game != null) {
                    Column(
                        Modifier
                            .widthIn(max = 620.dp)
                            .fillMaxWidth(0.9f)
                            .background(ReBoyColors.Surface, RoundedCornerShape(16.dp))
                            .clickable(enabled = false) {}
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp)
                            .focusGroup(),
                    ) {
                        GameActionsContent(
                            game,
                            onPlay = { detail = null; onPlay(game) },
                            onGameSettings = {
                                detail = null
                                settingsSection = "game"; settingsGameId = game.id; tab = Tab.SETTINGS
                            },
                        )
                    }
                }
            }
        }

        // Menu principal (gauche)
        AnimatedVisibility(
            visible = sideMenu,
            enter = slideInHorizontally { -it } + fadeIn(),
            exit = slideOutHorizontally { -it } + fadeOut(),
        ) {
            SideMenu(
                current = tab,
                onSelect = { tab = it; sideMenu = false; if (it == Tab.SETTINGS) { settingsSection = ""; settingsGameId = null } },
                onProfiles = { settingsSection = "profiles"; settingsGameId = null; tab = Tab.SETTINGS; sideMenu = false },
                onExitMode = onExitMode,
                onCast = { settingsSection = "cast"; settingsGameId = null; tab = Tab.SETTINGS; sideMenu = false },
                onDismiss = { sideMenu = false },
            )
        }

        // Menu rapide (droite)
        AnimatedVisibility(
            visible = quickMenu,
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            QuickMenu(general = general, onDismiss = { quickMenu = false })
        }

        // Démarrage : le R se construit en cubes
        AnimatedVisibility(visible = intro, enter = fadeIn(), exit = fadeOut()) {
            PixelBootIntro(onDone = { BootIntro.shown = true; intro = false })
        }
    }
}

@Composable
private fun LibraryTab(games: List<Game>, platform: Platform, onPlatform: (Platform) -> Unit, onOpen: (Game) -> Unit) {
    var sort by rememberSaveable { mutableStateOf(LibrarySort.NAME) }
    val list = games.filter { it.platform == platform }.let { l ->
        when (sort) {
            LibrarySort.NAME -> l.sortedBy { it.title.lowercase() }
            LibrarySort.RECENT -> l.sortedByDescending { it.lastPlayed }
            LibrarySort.FAVORITES -> l.filter { it.favorite }
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
    val pad = if (maxWidth < 600.dp) 14.dp else 32.dp
    Column(Modifier.fillMaxSize().padding(horizontal = pad)) {
        // Consoles (L / R) puis tri, chacun sur sa ligne pour tenir en portrait
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Text("L", color = ReBoyColors.Muted, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(10.dp))
            Platform.onPhone.forEach { p ->
                PillChip(p.displayName, p == platform) { onPlatform(p) }
            }
            Text("R", color = ReBoyColors.Muted, style = MaterialTheme.typography.labelLarge)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sort), color = ReBoyColors.Muted, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
            Spacer(Modifier.width(10.dp))
            LibrarySort.entries.forEach { option ->
                val label = stringResource(
                    when (option) {
                        LibrarySort.NAME -> R.string.sort_name
                        LibrarySort.RECENT -> R.string.sort_recent
                        LibrarySort.FAVORITES -> R.string.sort_favorites
                    },
                )
                PillChip(label, option == sort, small = true) { sort = option }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) {
            Text(stringResource(R.string.no_games_reboy), color = ReBoyColors.Muted)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(118.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(list, key = { it.id }) { game ->
                    val shape = CartridgeShape(cut = 14.dp, corner = 8.dp)
                    Column {
                        CartridgeCard(game, Modifier.fillMaxWidth().reboyFocus(shape, zoom = 1.05f).clickable { onOpen(game) }, compact = true)
                        Spacer(Modifier.height(6.dp))
                        Text(game.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun PillChip(text: String, selected: Boolean, small: Boolean = false, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Text(
        text,
        color = if (selected) Color.Black else Color.White,
        style = if (small) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .padding(end = 8.dp)
            .reboyFocus(shape)
            .background(if (selected) Color.White else Color.Transparent, shape)
            .border(1.dp, if (selected) Color.White else ReBoyColors.Line, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = if (small) 14.dp else 18.dp, vertical = if (small) 6.dp else 8.dp),
    )
}

@Composable
private fun SideMenu(
    current: Tab,
    onSelect: (Tab) -> Unit,
    onProfiles: () -> Unit,
    onExitMode: () -> Unit,
    onCast: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().clickable(onClick = onDismiss)) {
        Column(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.86f)
                .widthIn(max = 320.dp)
                .background(Color.Black.copy(alpha = 0.95f))
                .clickable(enabled = false) {}
                .safeDrawingPadding()
                .padding(20.dp)
                .focusGroup(),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ReBoyLogo(size = 44.dp)
                Spacer(Modifier.width(12.dp))
                Text("REBOY", style = PixelTitle, color = Color.White)
            }
            Spacer(Modifier.height(28.dp))
            MenuItem(Icons.Filled.Home, stringResource(R.string.home), current == Tab.HOME, Modifier.focusRequester(focus)) { onSelect(Tab.HOME) }
            MenuItem(Icons.AutoMirrored.Filled.ViewList, stringResource(R.string.library), current == Tab.LIBRARY) { onSelect(Tab.LIBRARY) }
            MenuItem(Icons.Filled.Settings, stringResource(R.string.settings), current == Tab.SETTINGS) { onSelect(Tab.SETTINGS) }
            MenuItem(Icons.Filled.Person, stringResource(R.string.profiles), false, onClick = onProfiles)
            val pad = rememberApp().pad
            MenuItem(Icons.Filled.Gamepad, stringResource(R.string.pad_mode_title), false) { onDismiss(); pad.start() }
            MenuItem(Icons.Filled.Cast, stringResource(R.string.cast_title), false, onClick = onCast)
            Spacer(Modifier.weight(1f))
            MenuItem(Icons.AutoMirrored.Filled.ExitToApp, stringResource(R.string.exit_reboy_mode), false, onClick = onExitMode)
            MenuItem(Icons.Filled.PowerSettingsNew, stringResource(R.string.quit_app), false) { context.findActivity()?.finishAffinity() }
        }
    }
}

@Composable
private fun MenuItem(icon: ImageVector, text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .reboyFocus(shape)
            .background(if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Color.White)
        Spacer(Modifier.width(16.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.titleMedium)
    }
}

/** Menu rapide : volume, luminosité, fond, FPS. */
@Composable
fun QuickMenu(general: GeneralSettings, onDismiss: () -> Unit, extra: @Composable () -> Unit = {}) {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current.findActivity()
    var brightness by remember {
        mutableStateOf(activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0 }?.let { (it * 100).toInt() } ?: 70)
    }
    Box(Modifier.fillMaxSize().clickable(onClick = onDismiss), contentAlignment = Alignment.CenterEnd) {
        Column(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(0.9f)
                .widthIn(max = 380.dp)
                .background(Color.Black.copy(alpha = 0.95f))
                .clickable(enabled = false) {}
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .focusGroup(),
        ) {
            Text(stringResource(R.string.quick_menu), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(16.dp))
            // Sélection posée sur la première ligne dès l'ouverture (navigation à la manette)
            val firstRow = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { firstRow.requestFocus() } }
            Box(Modifier.focusRequester(firstRow)) {
                StepperRow(stringResource(R.string.volume), general.masterVolume, 0..100, step = 10, format = { "$it %" }) { v ->
                    scope.launch { app.settings.updateGeneral { it.copy(masterVolume = v) } }
                }
            }
            ToggleRow(stringResource(R.string.mute), general.muted) { m -> scope.launch { app.settings.updateGeneral { it.copy(muted = m) } } }
            StepperRow(stringResource(R.string.brightness), brightness, 10..100, step = 10, format = { "$it %" }) { v ->
                brightness = v
                activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = v / 100f } }
            }
            FluidityRow(general.fluidity) { f -> scope.launch { app.settings.updateGeneral { it.copy(fluidity = f) } } }
            ToggleRow(stringResource(R.string.show_fps), general.showFps) { s -> scope.launch { app.settings.updateGeneral { it.copy(showFps = s) } } }
            ChoiceRow(
                title = stringResource(R.string.background),
                options = BackgroundStyle.entries,
                selected = general.background,
                label = { stringResource(it.label()) },
                onSelect = { b -> scope.launch { app.settings.updateGeneral { it.copy(background = b) } } },
            )
            extra()
        }
    }
}

@Composable
private fun ButtonHints(tab: Tab) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (tab == Tab.HOME) {
            Hint("A", stringResource(R.string.play))
            Hint("Y", stringResource(R.string.hint_options))
            Hint("L/R", stringResource(R.string.hint_jump))
        } else {
            Hint("A", stringResource(R.string.hint_select))
        }
        Hint("B", stringResource(R.string.back))
        Hint("START", stringResource(R.string.hint_menu))
        Hint("SELECT", stringResource(R.string.quick_menu))
    }
}

@Composable
private fun Hint(button: String, text: String) {
    Row(Modifier.padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            button, color = Color.Black, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false,
            modifier = Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
    }
}
