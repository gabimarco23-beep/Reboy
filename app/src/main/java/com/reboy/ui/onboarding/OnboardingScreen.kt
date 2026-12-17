package com.reboy.ui.onboarding

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.Platform
import com.reboy.core.Profile
import com.reboy.data.StartInterface
import com.reboy.ui.components.ActionRow
import com.reboy.ui.components.ChoiceRow
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.components.label
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import com.reboy.util.AppLanguage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Assistant du premier lancement : langue, profil, interface, dossiers de jeux. */
@Composable
fun OnboardingScreen(onDone: (StartInterface) -> Unit) {
    val app = rememberApp()
    val scope = rememberCoroutineScope()
    var step by rememberSaveable { mutableIntStateOf(0) }
    var name by rememberSaveable { mutableStateOf("") }
    var start by rememberSaveable { mutableStateOf(StartInterface.SIMPLE) }
    var pickFor by remember { mutableStateOf<Platform?>(null) }
    val games by app.library.games.collectAsStateWithLifecycle()

    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val platform = pickFor
        if (uri != null && platform != null) scope.launch { app.library.addFolder(platform, uri) }
    }

    fun finish() = scope.launch {
        val profiles = app.settings.profiles.first()
        val first = profiles.firstOrNull { it.id == Profile.DEFAULT_ID }
        if (first != null && name.isNotBlank()) app.settings.updateProfile(first.copy(name = name.trim()))
        app.settings.updateGeneral { it.copy(startInterface = start, onboardingDone = true) }
        onDone(start)
    }

    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 560.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ReBoyLogo(size = 64.dp)
            Spacer(Modifier.height(16.dp))
            Text(stringResource(R.string.onboarding_step, step + 1, 4), color = ReBoyColors.Muted)
            Spacer(Modifier.height(24.dp))

            when (step) {
                0 -> {
                    Text(stringResource(R.string.onboarding_language), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    ChoiceRow(
                        title = stringResource(R.string.settings_language),
                        options = AppLanguage.entries,
                        selected = AppLanguage.current(),
                        label = { stringResource(it.label) },
                        onSelect = { AppLanguage.apply(it) },
                    )
                }
                1 -> {
                    Text(stringResource(R.string.onboarding_profile), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = name, onValueChange = { name = it.take(24) },
                        label = { Text(stringResource(R.string.profile_name)) },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
                2 -> {
                    Text(stringResource(R.string.onboarding_interface), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    ChoiceRow(
                        title = stringResource(R.string.settings_start_interface),
                        options = StartInterface.entries,
                        selected = start,
                        label = { stringResource(it.label()) },
                        onSelect = { start = it },
                    )
                }
                else -> {
                    Text(stringResource(R.string.onboarding_folders), style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    Platform.entries.forEach { platform ->
                        val count = games.count { it.platform == platform }
                        ActionRow(
                            title = stringResource(R.string.add_folder_for, platform.displayName),
                            subtitle = pluralStringResource(R.plurals.games_count, count, count),
                            icon = Icons.Filled.CreateNewFolder,
                            onClick = { pickFor = platform; folderPicker.launch(null) },
                        )
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (step > 0) OutlinedButton(onClick = { step-- }) { Text(stringResource(R.string.back)) }
                else Spacer(Modifier)
                Button(
                    onClick = { if (step < 3) step++ else finish() },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                ) { Text(stringResource(if (step < 3) R.string.next else R.string.finish)) }
            }
        }
    }
}
