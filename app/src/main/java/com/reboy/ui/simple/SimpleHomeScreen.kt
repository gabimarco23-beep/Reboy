package com.reboy.ui.simple

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.ui.components.GameActionsContent
import com.reboy.ui.components.GameCover
import com.reboy.ui.components.ProfileAvatar
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.components.reboyFocus
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch

/**
 * Interface simple : les catégories GBA, GBC et NDS l'une sous l'autre, avec leurs jeux.
 * Toucher = jouer ; appui long = fiche du jeu.
 */
@OptIn(ExperimentalMaterial3Api::class)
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
    var selected by remember { mutableStateOf<Game?>(null) }
    var pickFor by remember { mutableStateOf<Platform?>(null) }

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val platform = pickFor
        if (uri != null && platform != null) scope.launch { app.library.addFolder(platform, uri) }
    }
    val addFolder: (Platform) -> Unit = { pickFor = it; folderPicker.launch(null) }

    val filtered = if (query.isBlank()) games else games.filter { it.title.contains(query, ignoreCase = true) }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black),
                title = {
                    if (searching) {
                        OutlinedTextField(
                            value = query, onValueChange = { query = it },
                            placeholder = { Text(stringResource(R.string.search_hint)) },
                            singleLine = true, modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ReBoyLogo(size = 32.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { searching = !searching; if (!searching) query = "" }) {
                        Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search, stringResource(R.string.search))
                    }
                    IconButton(onClick = { scope.launch { app.library.refresh() } }) {
                        Icon(Icons.Filled.Refresh, stringResource(R.string.rescan))
                    }
                    IconButton(onClick = onReBoyMode) {
                        Icon(Icons.Filled.SportsEsports, stringResource(R.string.interface_reboy))
                    }
                    IconButton(onClick = { onOpenSettings(null, null) }) {
                        Icon(Icons.Filled.Settings, stringResource(R.string.settings))
                    }
                    Box(Modifier.padding(end = 8.dp).clickable { onOpenSettings("profiles", null) }) {
                        ProfileAvatar(profile.avatar, size = 32.dp)
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Color.White)
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                Platform.entries.forEach { platform ->
                    val list = filtered.filter { it.platform == platform }
                    item(key = "header_${platform.id}") {
                        CategoryHeader(platform, list.size, onAdd = { addFolder(platform) })
                    }
                    item(key = "row_${platform.id}") {
                        if (list.isEmpty()) {
                            EmptyCategory(platform, onAdd = { addFolder(platform) })
                        } else {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(list, key = { it.id }) { game ->
                                    GameCard(game, onClick = { onPlay(game) }, onLongClick = { selected = game })
                                }
                            }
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

@Composable
private fun CategoryHeader(platform: Platform, count: Int, onAdd: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 20.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(platform.displayName, style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Spacer(Modifier.width(10.dp))
        Text(pluralStringResource(R.plurals.games_count, count, count), color = ReBoyColors.Muted)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onAdd) { Icon(Icons.Filled.Add, stringResource(R.string.add_folder)) }
    }
}

@Composable
private fun EmptyCategory(platform: Platform, onAdd: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .reboyFocus(shape)
            .background(ReBoyColors.Surface, shape)
            .clickable(onClick = onAdd)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.CreateNewFolder, contentDescription = null, tint = Color.White)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(stringResource(R.string.add_folder_for, platform.displayName), color = Color.White)
            Text(stringResource(R.string.extensions_hint, platform.extensions.joinToString(" ") { ".$it" }), style = MaterialTheme.typography.bodySmall, color = ReBoyColors.Muted)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun GameCard(game: Game, onClick: () -> Unit, onLongClick: () -> Unit) {
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.width(120.dp)) {
        GameCover(
            game,
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .reboyFocus(shape, zoom = 1.04f)
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
        )
        Spacer(Modifier.height(6.dp))
        Text(game.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = Color.White)
    }
}
