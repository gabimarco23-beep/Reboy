package com.reboy.ui.reboy

import android.net.Uri
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import com.reboy.input.InputHub
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Settings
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

    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var sideMenu by rememberSaveable { mutableStateOf(false) }
    var quickMenu by rememberSaveable { mutableStateOf(false) }
    var detail by remember { mutableStateOf<Game?>(null) }
    var settingsSection by rememberSaveable { mutableStateOf("") }
    var settingsGameId by rememberSaveable { mutableStateOf<String?>(null) }
    var libraryPlatform by rememberSaveable { mutableStateOf(Platform.GBA) }

    // Start / Select / L / R passent par InputHub : ils marchent même quand aucun élément de l'écran
    // n'a le focus (au retour d'une partie, après un toucher…). Dans l'onglet Paramètres, on laisse
    // les touches à l'écran, pour pouvoir les attribuer dans « Touches ».
    val libraryState = rememberUpdatedState(Triple(tab, detail, libraryPlatform))
    DisposableEffect(tab) {
        if (tab == Tab.SETTINGS) return@DisposableEffect onDispose { }
        val handler: (android.view.KeyEvent) -> Boolean = { e ->
            val (curTab, curDetail, curPlatform) = libraryState.value
            val isDown = e.action == android.view.KeyEvent.ACTION_DOWN && e.repeatCount == 0
            when (e.keyCode) {
                android.view.KeyEvent.KEYCODE_BUTTON_START, android.view.KeyEvent.KEYCODE_MENU -> {
                    if (isDown) { sideMenu = !sideMenu; quickMenu = false }
                    true
                }
                android.view.KeyEvent.KEYCODE_BUTTON_SELECT -> {
                    if (isDown) { quickMenu = !quickMenu; sideMenu = false }
                    true
                }
                android.view.KeyEvent.KEYCODE_BUTTON_L1, android.view.KeyEvent.KEYCODE_BUTTON_R1 -> {
                    if (curTab == Tab.LIBRARY && curDetail == null) {
                        if (isDown) {
                            val step = if (e.keyCode == android.view.KeyEvent.KEYCODE_BUTTON_R1) 1 else Platform.entries.size - 1
                            libraryPlatform = Platform.entries[(curPlatform.ordinal + step) % Platform.entries.size]
                        }
                        true
                    } else false
                }
                else -> false
            }
        }
        InputHub.interceptor = handler
        onDispose { if (InputHub.interceptor === handler) InputHub.interceptor = null }
    }

    BackHandler {
        when {
            detail != null -> detail = null
            sideMenu -> sideMenu = false
            quickMenu -> quickMenu = false
            tab != Tab.HOME -> tab = Tab.HOME
            else -> sideMenu = true
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { e ->
                if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.ButtonStart, Key.Menu -> { sideMenu = !sideMenu; quickMenu = false; true }
                    Key.ButtonSelect -> { quickMenu = !quickMenu; sideMenu = false; true }
                    Key.ButtonL1 -> if (tab == Tab.LIBRARY && detail == null) {
                        libraryPlatform = Platform.entries[(libraryPlatform.ordinal + Platform.entries.size - 1) % Platform.entries.size]; true
                    } else false
                    Key.ButtonR1 -> if (tab == Tab.LIBRARY && detail == null) {
                        libraryPlatform = Platform.entries[(libraryPlatform.ordinal + 1) % Platform.entries.size]; true
                    } else false
                    else -> false
                }
            },
    ) {
        AnimatedBackground(general.background, general.customBackgroundUri?.let(Uri::parse))

        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            // Barre du haut
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.clickable { sideMenu = true }) { ReBoyLogo(size = 36.dp) }
                Spacer(Modifier.width(14.dp))
                Text(
                    when (tab) {
                        Tab.HOME -> stringResource(R.string.home)
                        Tab.LIBRARY -> stringResource(R.string.library)
                        Tab.SETTINGS -> stringResource(R.string.settings)
                    },
                    style = MaterialTheme.typography.titleLarge, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                StatusCluster(profile)
            }

            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    Tab.HOME -> HomeTab(games, onOpen = { detail = it }, onPlay = onPlay)
                    Tab.LIBRARY -> LibraryTab(games, libraryPlatform, onPlatform = { libraryPlatform = it }, onOpen = { detail = it })
                    Tab.SETTINGS -> SettingsScreen(
                        initialSection = settingsSection,
                        gameId = settingsGameId,
                        immersive = true,
                        onBack = { tab = Tab.HOME; settingsSection = ""; settingsGameId = null },
                    )
                }
            }

            ButtonHints()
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
    }
}

@Composable
private fun HomeTab(games: List<Game>, onOpen: (Game) -> Unit, onPlay: (Game) -> Unit) {
    val lastPlayed = games.filter { it.lastPlayed > 0 }.maxByOrNull { it.lastPlayed }
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(games.isNotEmpty()) { runCatching { firstFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        if (lastPlayed != null) {
            ResumeBanner(lastPlayed, Modifier.focusRequester(firstFocus), onPlay = { onPlay(lastPlayed) })
        }
        Platform.entries.forEachIndexed { index, platform ->
            val list = games.filter { it.platform == platform }
            Text(
                platform.displayName,
                style = PixelTitle.copy(fontSize = MaterialTheme.typography.titleLarge.fontSize),
                color = Color.White,
                modifier = Modifier.padding(start = 32.dp, top = 20.dp, bottom = 10.dp),
            )
            if (list.isEmpty()) {
                Text(stringResource(R.string.no_games_reboy), color = ReBoyColors.Muted, modifier = Modifier.padding(start = 32.dp))
            } else {
                LazyRow(contentPadding = PaddingValues(horizontal = 32.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(list, key = { it.id }) { game ->
                        val focusMod = if (lastPlayed == null && index == platformIndexOfFirst(games) && game == list.first()) {
                            Modifier.focusRequester(firstFocus)
                        } else Modifier
                        BigTile(game, focusMod, onClick = { onOpen(game) })
                    }
                }
            }
        }
    }
}

private fun platformIndexOfFirst(games: List<Game>): Int =
    Platform.entries.indexOfFirst { p -> games.any { it.platform == p } }

@Composable
private fun ResumeBanner(game: Game, modifier: Modifier, onPlay: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier
            .padding(horizontal = 32.dp, vertical = 8.dp)
            .fillMaxWidth()
            .height(170.dp)
            .reboyFocus(shape)
            .background(Color.White.copy(alpha = 0.08f), shape)
            .clickable(onClick = onPlay)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GameCover(game, Modifier.fillMaxHeight().aspectRatio(1f), showTitle = false)
        Spacer(Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.resume).uppercase(), style = MaterialTheme.typography.labelLarge, color = ReBoyColors.Muted)
            Text(game.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(game.platform.displayName, color = ReBoyColors.Muted)
        }
        Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
    }
}

@Composable
private fun BigTile(game: Game, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.width(160.dp)) {
        GameCover(
            game,
            modifier.size(160.dp).reboyFocus(shape, zoom = 1.08f).clickable(onClick = onClick),
        )
        Spacer(Modifier.height(8.dp))
        Text(game.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    Column(Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
        // FlowRow : sur un téléphone en portrait, le tri passe à la ligne au lieu d'être écrasé.
        FlowRow(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("L", color = ReBoyColors.Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterVertically))
            Spacer(Modifier.width(10.dp))
            Platform.entries.forEach { p ->
                val selected = p == platform
                val shape = RoundedCornerShape(20.dp)
                Text(
                    p.displayName,
                    color = if (selected) Color.Black else Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .reboyFocus(shape)
                        .background(if (selected) Color.White else Color.Transparent, shape)
                        .clickable { onPlatform(p) }
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                )
            }
            Text("R", color = ReBoyColors.Muted, style = MaterialTheme.typography.labelLarge, modifier = Modifier.align(Alignment.CenterVertically))
            Spacer(Modifier.width(16.dp))
            Box(Modifier.widthIn(min = 260.dp, max = 320.dp)) {
                ChoiceRow(
                    title = stringResource(R.string.sort),
                    options = LibrarySort.entries,
                    selected = sort,
                    label = {
                        stringResource(
                            when (it) {
                                LibrarySort.NAME -> R.string.sort_name
                                LibrarySort.RECENT -> R.string.sort_recent
                                LibrarySort.FAVORITES -> R.string.sort_favorites
                            },
                        )
                    },
                    onSelect = { sort = it },
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        if (list.isEmpty()) {
            Text(stringResource(R.string.no_games_reboy), color = ReBoyColors.Muted)
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(list, key = { it.id }) { game ->
                    val shape = RoundedCornerShape(12.dp)
                    Column {
                        GameCover(game, Modifier.fillMaxWidth().aspectRatio(1f).reboyFocus(shape, zoom = 1.06f).clickable { onOpen(game) })
                        Spacer(Modifier.height(6.dp))
                        Text(game.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SideMenu(
    current: Tab,
    onSelect: (Tab) -> Unit,
    onProfiles: () -> Unit,
    onExitMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    Box(Modifier.fillMaxSize().clickable(onClick = onDismiss)) {
        Column(
            Modifier
                .fillMaxHeight()
                .width(320.dp)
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
                .width(380.dp)
                .background(Color.Black.copy(alpha = 0.95f))
                .clickable(enabled = false) {}
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .focusGroup(),
        ) {
            Text(stringResource(R.string.quick_menu), style = MaterialTheme.typography.titleLarge, color = Color.White)
            Spacer(Modifier.height(16.dp))
            StepperRow(stringResource(R.string.volume), general.masterVolume, 0..100, step = 10, format = { "$it %" }) { v ->
                scope.launch { app.settings.updateGeneral { it.copy(masterVolume = v) } }
            }
            ToggleRow(stringResource(R.string.mute), general.muted) { m -> scope.launch { app.settings.updateGeneral { it.copy(muted = m) } } }
            StepperRow(stringResource(R.string.brightness), brightness, 10..100, step = 10, format = { "$it %" }) { v ->
                brightness = v
                activity?.window?.let { w -> w.attributes = w.attributes.apply { screenBrightness = v / 100f } }
            }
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
@OptIn(ExperimentalLayoutApi::class)
private fun ButtonHints() {
    // FlowRow : les aides passent sur deux lignes sur un écran étroit au lieu d'écraser « Menu rapide ».
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.End,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Hint("A", stringResource(R.string.hint_select))
        Hint("B", stringResource(R.string.back))
        Hint("START", stringResource(R.string.hint_menu))
        Hint("SELECT", stringResource(R.string.quick_menu))
    }
}

@Composable
private fun Hint(button: String, text: String) {
    Row(Modifier.padding(start = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            button, color = Color.Black, style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.background(Color.White, RoundedCornerShape(10.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
        )
        Spacer(Modifier.width(6.dp))
        Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
    }
}
