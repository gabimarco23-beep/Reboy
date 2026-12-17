package com.reboy.ui.components

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Profile
import com.reboy.data.GeneralSettings
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch

/** Profil actif (celui des sauvegardes). */
@Composable
fun rememberActiveProfile(): Profile {
    val app = rememberApp()
    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val profiles by app.settings.profiles.collectAsStateWithLifecycle(emptyList())
    return profiles.firstOrNull { it.id == general.activeProfileId }
        ?: profiles.firstOrNull()
        ?: Profile(Profile.DEFAULT_ID, "Joueur 1")
}

/**
 * Fiche d'un jeu : jouer, favori, jaquette, réglages du jeu, export/import de la sauvegarde.
 * Utilisée par l'interface simple (dans une boîte de dialogue) et par le mode ReBoy (dans un panneau).
 */
@Composable
fun GameActionsContent(game: Game, onPlay: () -> Unit, onGameSettings: () -> Unit) {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val profile = rememberActiveProfile()
    val playFocus = remember { FocusRequester() }

    val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { app.library.setCover(game.id, uri) }
    }
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val ok = app.saves.export(game, profile, uri)
            Toast.makeText(context, if (ok) R.string.save_exported else R.string.save_export_failed, Toast.LENGTH_SHORT).show()
        }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val ok = app.saves.import(game, profile, uri)
            Toast.makeText(context, if (ok) R.string.save_imported else R.string.save_import_failed, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) { runCatching { playFocus.requestFocus() } }

    Column {
        Row {
            GameCover(game, Modifier.width(110.dp).aspectRatio(1f), showTitle = false)
            Spacer(Modifier.width(16.dp))
            Column {
                Text(game.title, style = MaterialTheme.typography.titleLarge, color = Color.White)
                Text(game.platform.displayName, color = ReBoyColors.Muted)
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.play_time, formatPlayTime(game.playTimeMs)), style = MaterialTheme.typography.bodySmall, color = ReBoyColors.Muted)
                Text(stringResource(R.string.profile_label, profile.name), style = MaterialTheme.typography.bodySmall, color = ReBoyColors.Muted)
            }
        }
        Spacer(Modifier.height(12.dp))
        Column(Modifier.padding(top = 4.dp)) {
            Column(Modifier.focusRequester(playFocus)) {
                ActionRow(stringResource(R.string.play), icon = Icons.Filled.PlayArrow, onClick = onPlay)
            }
            ActionRow(
                stringResource(if (game.favorite) R.string.remove_favorite else R.string.add_favorite),
                icon = if (game.favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                onClick = { scope.launch { app.library.setFavorite(game.id, !game.favorite) } },
            )
            ActionRow(stringResource(R.string.change_cover), icon = Icons.Filled.Image, onClick = { coverPicker.launch(arrayOf("image/*")) })
            ActionRow(stringResource(R.string.game_settings), icon = Icons.Filled.Tune, onClick = onGameSettings)
            ActionRow(
                stringResource(R.string.export_save),
                subtitle = stringResource(R.string.export_save_hint),
                icon = Icons.Filled.CloudUpload,
                onClick = {
                    if (app.saves.hasSave(game, profile)) exporter.launch(app.saves.exportName(game, profile))
                    else Toast.makeText(context, R.string.no_save_yet, Toast.LENGTH_SHORT).show()
                },
            )
            ActionRow(stringResource(R.string.import_save), icon = Icons.Filled.FileDownload, onClick = { importer.launch(arrayOf("*/*")) })
        }
    }
}
