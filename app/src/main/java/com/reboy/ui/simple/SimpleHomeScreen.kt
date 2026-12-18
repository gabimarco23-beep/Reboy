package com.reboy.ui.simple

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.data.BackgroundStyle
import com.reboy.data.GeneralSettings
import com.reboy.ui.components.AnimatedBackground
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.ui.components.CartridgeCard
import com.reboy.ui.components.CartridgeShape
import com.reboy.ui.components.GameActionsContent
import com.reboy.ui.components.GameCover
import com.reboy.ui.components.PlatformChip
import com.reboy.ui.components.ProfileAvatar
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.components.formatPlayTime
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.components.rememberGameFolderPicker
import com.reboy.ui.components.reboyFocus
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.PixelTitle
import com.reboy.ui.theme.ReBoyColors
import com.reboy.update.UpdateManager
import com.reboy.update.UpdateState
import android.content.Intent
import android.net.Uri
import androidx.compose.material.icons.filled.SystemUpdate
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Interface simple, pensée pour le tactile : salutation, carte « Continuer », onglets de console
 * et grille de cartouches qui apparaissent en cascade. Toucher = jouer ; appui long = fiche du jeu.
 */
@Composable
fun SimpleHomeScreen(
    onPlay: (Game) -> Unit,
    onOpenSettings: (section: String?, gameId: String?) -> Unit,
    onReBoyMode: () -> Unit,
) {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    val games by app.library.games.collectAsStateWithLifecycle()
    val scanning by app.library.scanning.collectAsStateWithLifecycle()
    val profile = rememberActiveProfile()

    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf<Platform?>(null) }
    val updateState by UpdateManager.state.collectAsStateWithLifecycle()
    val availInfo = when (val us = updateState) {
        is UpdateState.Available -> us.info
        is UpdateState.ReadyToInstall -> us.info
        is UpdateState.Failed -> us.info
        else -> null
    }
    var selected by remember { mutableStateOf<Game?>(null) }

    val addFolder = rememberGameFolderPicker()

    val lastPlayed = games.filter { it.lastPlayed > 0 }.maxByOrNull { it.lastPlayed }
    val list = games
        .filter { filter == null || it.platform == filter }
        .filter { query.isBlank() || it.title.contains(query, ignoreCase = true) }
        .sortedBy { it.title.lowercase() }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
        // Fond choisi par le joueur (image ou vidéo) aussi en mode simple, sinon la grille de points
        if (general.background == BackgroundStyle.CUSTOM_IMAGE && general.customBackgroundUri != null) {
            AnimatedBackground(general.background, general.customBackgroundUri?.let(android.net.Uri::parse))
        } else {
            DotGridBackdrop()
        }

        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val columns = when {
                maxWidth < 380.dp -> 2
                maxWidth < 600.dp -> 3
                maxWidth < 900.dp -> 4
                else -> 6
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 32.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "top", span = { GridItemSpan(maxLineSpan) }) {
                    TopBar(
                        searching = searching,
                        query = query,
                        onQuery = { query = it },
                        onToggleSearch = { searching = !searching; if (!searching) query = "" },
                        onRefresh = { scope.launch { app.library.refresh() } },
                        onReBoyMode = onReBoyMode,
                        onSettings = { onOpenSettings(null, null) },
                        onProfiles = { onOpenSettings("profiles", null) },
                        avatar = profile.avatar,
                        photo = profile.photo,
                    )
                }
                item(key = "scan", span = { GridItemSpan(maxLineSpan) }) {
                    AnimatedVisibility(scanning, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Color.White, trackColor = ReBoyColors.Line)
                    }
                }
                if (availInfo != null) {
                    item(key = "update_banner", span = { GridItemSpan(maxLineSpan) }) {
                        val ctx = LocalContext.current
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(Color(0xFF1D2A3A), RoundedCornerShape(14.dp))
                                .border(1.dp, Color(0xFF42A5F5).copy(alpha = 0.7f), RoundedCornerShape(14.dp))
                                .clickable { UpdateManager.showPrompt() }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Filled.SystemUpdate, null, tint = Color(0xFF80D8FF))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    stringResource(R.string.update_available_title) + " (${availInfo.versionName})",
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    stringResource(R.string.update_open_github),
                                    color = Color(0xFF80D8FF),
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.clickable {
                                        runCatching {
                                            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(UpdateManager.releasePageUrl())))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "hello", span = { GridItemSpan(maxLineSpan) }) {
                    Greeting(profile.name, games.size)
                }
                if (lastPlayed != null && !searching) {
                    item(key = "continue", span = { GridItemSpan(maxLineSpan) }) {
                        ContinueCard(lastPlayed, onPlay = { onPlay(lastPlayed) }, onLongClick = { selected = lastPlayed })
                    }
                }
                item(key = "tabs", span = { GridItemSpan(maxLineSpan) }) {
                    ConsoleTabs(filter, onSelect = { filter = it }, onAdd = filter?.let { p -> { addFolder(p) } })
                }

                if (list.isEmpty()) {
                    val targets = filter?.let { listOf(it) } ?: Platform.entries.filter { p -> games.none { it.platform == p } }
                    targets.forEach { p ->
                        item(key = "empty_${p.id}", span = { GridItemSpan(maxLineSpan) }) { EmptyCategory(p, onAdd = { addFolder(p) }) }
                    }
                } else {
                    itemsIndexed(list, key = { _, g -> "${filter?.id}_${g.id}" }) { index, game ->
                        StaggeredEntrance(index) {
                            CartridgeTile(game, onClick = { onPlay(game) }, onLongClick = { selected = game })
                        }
                    }
                }
            }
        }
    }

    selected?.let { game ->
        val current = games.firstOrNull { it.id == game.id } ?: game
        AlertDialog(
            onDismissRequest = { selected = null },
            containerColor = ReBoyColors.Surface,
            confirmButton = { TextButton(onClick = { selected = null }) { Text(stringResource(R.string.close), color = Color.White) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    GameActionsContent(
                        current,
                        onPlay = { selected = null; onPlay(current) },
                        onGameSettings = { selected = null; onOpenSettings("game", current.id) },
                    )
                }
            },
        )
    }
}

/** Fond : grille de petits points façon écran LCD, qui s'estompe vers le bas. */
@Composable
private fun DotGridBackdrop() {
    Canvas(Modifier.fillMaxSize()) {
        val step = 18.dp.toPx()
        val dot = 1.6.dp.toPx()
        val fadeEnd = size.height * 0.55f
        var y = step / 2
        while (y < fadeEnd) {
            val a = 0.14f * (1f - y / fadeEnd)
            var x = step / 2
            while (x < size.width) {
                drawRect(Color.White.copy(alpha = a), Offset(x, y), Size(dot, dot))
                x += step
            }
            y += step
        }
    }
}

@Composable
private fun TopBar(
    searching: Boolean,
    query: String,
    onQuery: (String) -> Unit,
    onToggleSearch: () -> Unit,
    onRefresh: () -> Unit,
    onReBoyMode: () -> Unit,
    onSettings: () -> Unit,
    onProfiles: () -> Unit,
    avatar: Int,
    photo: String?,
) {
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (searching) {
            Row(
                Modifier
                    .weight(1f)
                    .height(44.dp)
                    .border(1.dp, Color.White, CartridgeShape(cut = 10.dp, corner = 6.dp))
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Search, contentDescription = null, tint = ReBoyColors.Muted, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(stringResource(R.string.search_hint), color = ReBoyColors.Muted)
                    BasicTextField(
                        value = query,
                        onValueChange = onQuery,
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
                        cursorBrush = SolidColor(Color.White),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        } else {
            ReBoyLogo(size = 34.dp)
            Spacer(Modifier.width(10.dp))
            Text("REBOY", style = PixelTitle.copy(fontSize = 18.sp), color = Color.White)
            Spacer(Modifier.weight(1f))
        }
        IconButton(onClick = onToggleSearch) {
            Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search, stringResource(R.string.search), tint = Color.White)
        }
        if (!searching) {
            IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, stringResource(R.string.rescan), tint = Color.White) }
            IconButton(onClick = onReBoyMode) { Icon(Icons.Filled.SportsEsports, stringResource(R.string.interface_reboy), tint = Color.White) }
            IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, stringResource(R.string.settings), tint = Color.White) }
            Box(Modifier.padding(start = 4.dp).clip8().clickable(onClick = onProfiles)) { ProfileAvatar(avatar, size = 32.dp, photo = photo) }
        }
    }
}

private fun Modifier.clip8(): Modifier = this.then(Modifier.border(1.dp, ReBoyColors.Line, RoundedCornerShape(8.dp)))

@Composable
private fun Greeting(name: String, count: Int) {
    Column(Modifier.padding(top = 14.dp, bottom = 6.dp)) {
        Text(
            stringResource(R.string.greeting, name),
            style = MaterialTheme.typography.displaySmall.copy(fontSize = 30.sp),
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).background(Color.White))
            Spacer(Modifier.width(8.dp))
            Text(LocalContext.current.resources.getQuantityString(R.plurals.collection_count, count, count), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Grande carte « Continuer la partie » : jaquette, titre, temps de jeu et bouton lecture rond. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ContinueCard(game: Game, onPlay: () -> Unit, onLongClick: () -> Unit) {
    val shape = CartridgeShape(cut = 26.dp, corner = 16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .height(132.dp)
            .reboyFocus(shape)
            .background(Brush.horizontalGradient(listOf(Color(0xFF1E1E1E), Color(0xFF0A0A0A))), shape)
            .border(1.dp, ReBoyColors.Line, shape)
            .combinedClickable(onClick = onPlay, onLongClick = onLongClick)
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GameCover(game, Modifier.fillMaxHeight().aspectRatio(1f), showTitle = false)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(
                stringResource(R.string.continue_playing).uppercase(),
                style = PixelTitle.copy(fontSize = 11.sp, letterSpacing = 2.sp),
                color = ReBoyColors.Muted,
            )
            Spacer(Modifier.height(4.dp))
            Text(game.title, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlatformChip(game.platform.displayName, small = true)
                if (game.playTimeMs > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(formatPlayTime(game.playTimeMs), style = MaterialTheme.typography.labelSmall, color = ReBoyColors.Muted)
                }
            }
        }
        Box(Modifier.size(52.dp).background(Color.White, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.play), tint = Color.Black, modifier = Modifier.size(30.dp))
        }
    }
}

/** Onglets TOUT / GBA / GBC / NDS avec un repère blanc qui glisse sous l'onglet choisi. */
@Composable
private fun ConsoleTabs(filter: Platform?, onSelect: (Platform?) -> Unit, onAdd: (() -> Unit)?) {
    val options = listOf<Platform?>(null) + Platform.entries
    val density = LocalDensity.current
    val positions = remember { mutableStateOf(mapOf<Int, Pair<Dp, Dp>>()) }
    val index = options.indexOf(filter)
    val target = positions.value[index]
    val x by animateDpAsState(target?.first ?: 0.dp, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "x")
    val w by animateDpAsState(target?.second ?: 0.dp, spring(dampingRatio = 0.7f, stiffness = Spring.StiffnessMediumLow), label = "w")

    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).horizontalScroll(rememberScrollState())) {
            if (target != null) {
                Box(
                    Modifier
                        .offset(x = x)
                        .width(w)
                        .height(36.dp)
                        .background(Color.White, RoundedCornerShape(6.dp)),
                )
            }
            Row {
                options.forEachIndexed { i, p ->
                    val sel = i == index
                    Box(
                        Modifier
                            .height(36.dp)
                            .onGloballyPositioned { c ->
                                val pos = with(density) { c.positionInParent().x.toDp() }
                                val width = with(density) { c.size.width.toDp() }
                                if (positions.value[i] != pos to width) positions.value = positions.value + (i to (pos to width))
                            }
                            .clickable { onSelect(p) }
                            .padding(horizontal = 14.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            p?.displayName ?: stringResource(R.string.all_consoles).uppercase(),
                            style = PixelTitle.copy(fontSize = 13.sp),
                            color = if (sel) Color.Black else Color.White,
                        )
                    }
                }
            }
        }
        if (onAdd != null) {
            IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, stringResource(R.string.add_folder), tint = Color.White) }
        }
    }
}

/** Chaque carte monte et apparaît avec un petit décalage selon sa place dans la grille. */
@Composable
private fun StaggeredEntrance(index: Int, content: @Composable () -> Unit) {
    val anim = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay((index.coerceAtMost(12) * 35).toLong())
        anim.animateTo(1f, tween(380, easing = FastOutSlowInEasing))
    }
    Box(
        Modifier.graphicsLayer {
            alpha = anim.value
            translationY = (1f - anim.value) * 40.dp.toPx()
            val s = 0.92f + 0.08f * anim.value
            scaleX = s
            scaleY = s
        },
    ) { content() }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CartridgeTile(game: Game, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = CartridgeShape(cut = 14.dp, corner = 8.dp)
    Column {
        CartridgeCard(
            game,
            Modifier
                .fillMaxWidth()
                .reboyFocus(shape, zoom = 1.04f)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            compact = true,
        )
        Spacer(Modifier.height(6.dp))
        Text(game.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}

@Composable
private fun EmptyCategory(platform: Platform, onAdd: () -> Unit) {
    val shape = CartridgeShape(cut = 16.dp, corner = 10.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .reboyFocus(shape)
            .border(1.dp, ReBoyColors.Line, shape)
            .clickable(onClick = onAdd)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).border(1.dp, Color.White, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.CreateNewFolder, contentDescription = null, tint = Color.White)
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(stringResource(R.string.add_folder_for, platform.displayName), color = Color.White)
            Text(
                stringResource(R.string.extensions_hint, platform.extensions.joinToString(" ") { ".$it" }),
                style = MaterialTheme.typography.bodySmall,
                color = ReBoyColors.Muted,
            )
        }
    }
}
