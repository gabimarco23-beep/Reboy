package com.reboy.ui.components

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.reboy.R
import com.reboy.core.Platform
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch
import java.io.File

/**
 * Sélecteur de dossier de jeux pour GBA, GBC, NDS et RPG Maker.
 *
 * Quand ReBoy dispose de l'accès à tous les fichiers (MANAGE_EXTERNAL_STORAGE), ouvre un
 * explorateur intégré basé sur [File] : il contourne les blocages de DocumentsUI /
 * ExternalStorageProvider (comme sur Android 17 / One UI 9.0).
 * Sinon, propose d'autoriser l'accès ou d'utiliser le sélecteur Android classique en secours.
 */
@Composable
fun rememberGameFolderPicker(): (Platform) -> Unit {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pickFor by remember { mutableStateOf<Platform?>(null) }
    var showBrowser by remember { mutableStateOf(false) }
    var showAccessDialog by remember { mutableStateOf(false) }

    val safPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val platform = pickFor
        if (uri != null && platform != null) scope.launch { app.library.addFolder(platform, uri) }
    }

    val afterPermissionResult: () -> Unit = {
        if (app.saves.hasPublicAccess && pickFor != null) {
            showAccessDialog = false
            showBrowser = true
        }
    }
    val allFilesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        afterPermissionResult()
    }
    val legacyPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        afterPermissionResult()
    }

    val launchAllFilesSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
            val general = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
            if (runCatching { allFilesLauncher.launch(perApp) }.isFailure) {
                runCatching { allFilesLauncher.launch(general) }
            }
        } else {
            legacyPermLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }

    if (showAccessDialog && pickFor != null) {
        AlertDialog(
            onDismissRequest = { showAccessDialog = false },
            containerColor = ReBoyColors.Surface,
            title = { Text(stringResource(R.string.folder_access_title), color = Color.White) },
            text = {
                Text(stringResource(R.string.folder_access_text), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodyMedium)
            },
            confirmButton = {
                TextButton(onClick = launchAllFilesSettings) {
                    Text(stringResource(R.string.folder_access_grant), color = Color.White)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showAccessDialog = false
                        safPicker.launch(null)
                    },
                ) {
                    Text(stringResource(R.string.folder_access_saf_fallback), color = ReBoyColors.Muted)
                }
            },
        )
    }

    val activePlatform = pickFor
    if (showBrowser && activePlatform != null) {
        LocalFolderBrowserDialog(
            platform = activePlatform,
            onSelect = { dir ->
                showBrowser = false
                scope.launch { app.library.addFolderPath(activePlatform, dir) }
            },
            onUseAndroidPicker = {
                showBrowser = false
                safPicker.launch(null)
            },
            onDismiss = { showBrowser = false },
        )
    }

    return { platform ->
        pickFor = platform
        if (app.saves.hasPublicAccess) {
            showBrowser = true
        } else {
            showAccessDialog = true
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalFolderBrowserDialog(
    platform: Platform,
    onSelect: (File) -> Unit,
    onUseAndroidPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val root = remember { Environment.getExternalStorageDirectory() }
    var currentDir by remember { mutableStateOf(root) }

    val entries = remember(currentDir) {
        runCatching { currentDir.listFiles()?.toList() }.getOrNull()
    }
    val subdirs = remember(entries) {
        entries.orEmpty()
            .filter { it.isDirectory && !it.name.startsWith('.') }
            .sortedBy { it.name.lowercase() }
    }
    val hasRpgmMarker = remember(entries, platform) {
        platform == Platform.RPGM && entries.orEmpty().any {
            it.isFile && it.name.equals(Platform.RPGM_MARKER, ignoreCase = true)
        }
    }
    val directGameCount = remember(entries, platform) {
        if (platform == Platform.RPGM) {
            if (hasRpgmMarker) 1 else 0
        } else {
            entries.orEmpty().count { it.isFile && Platform.forFileName(it.name) == platform }
        }
    }

    val isAtRoot = currentDir.absolutePath == root.absolutePath
    val internalStorageLabel = stringResource(R.string.folder_browser_internal)
    val displayPath = remember(currentDir, root, internalStorageLabel) {
        val rel = currentDir.absolutePath.removePrefix(root.absolutePath).trimStart('/')
        if (rel.isEmpty()) internalStorageLabel else "$internalStorageLabel / ${rel.replace("/", " / ")}"
    }

    val goUp: () -> Unit = {
        val parent = currentDir.parentFile
        if (parent != null && parent.absolutePath.startsWith(root.absolutePath)) {
            currentDir = parent
        }
    }

    BackHandler(enabled = !isAtRoot) { goUp() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 560.dp)
                .fillMaxHeight(0.82f)
                .background(ReBoyColors.Surface, shape)
                .border(1.dp, ReBoyColors.Line, shape)
                .padding(16.dp),
        ) {
            // En-tête
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (!isAtRoot) {
                    IconButton(onClick = goUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
                    }
                } else {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = Color.White, modifier = Modifier.padding(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.folder_browser_title, platform.displayName),
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        displayPath,
                        style = MaterialTheme.typography.bodySmall,
                        color = ReBoyColors.Muted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // Aperçu de détection dans le dossier courant
            if (hasRpgmMarker || directGameCount > 0) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (hasRpgmMarker) stringResource(R.string.folder_browser_rpgm_found)
                        else pluralStringResource(R.plurals.folder_browser_games_here, directGameCount, directGameCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            HorizontalDivider(color = ReBoyColors.Line)

            // Liste des sous-dossiers
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when {
                    entries == null -> {
                        Text(
                            stringResource(R.string.folder_browser_unreadable),
                            color = ReBoyColors.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.align(Alignment.Center).padding(16.dp),
                        )
                    }
                    subdirs.isEmpty() -> {
                        Text(
                            stringResource(R.string.folder_browser_no_subfolders),
                            color = ReBoyColors.Muted,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.align(Alignment.Center).padding(16.dp),
                        )
                    }
                    else -> {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                        ) {
                            items(subdirs, key = { it.absolutePath }) { dir ->
                                val rowShape = RoundedCornerShape(10.dp)
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .reboyFocus(rowShape)
                                        .clickable { currentDir = dir }
                                        .padding(horizontal = 10.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(Icons.Filled.Folder, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                                    Spacer(Modifier.width(12.dp))
                                    Text(
                                        dir.name,
                                        color = Color.White,
                                        style = MaterialTheme.typography.bodyLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = ReBoyColors.Muted,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = ReBoyColors.Line)
            Spacer(Modifier.height(10.dp))

            // Actions (wrap proprement sur les écrans étroits pour éviter de couper le bouton principal)
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(stringResource(R.string.cancel), color = ReBoyColors.Muted, maxLines = 1, softWrap = false)
                }
                TextButton(
                    onClick = onUseAndroidPicker,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(stringResource(R.string.folder_access_saf_fallback), color = ReBoyColors.Muted, maxLines = 1, softWrap = false)
                }
                Button(
                    onClick = { onSelect(currentDir) },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(stringResource(R.string.folder_browser_use), maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * Sélecteur de fichier `.zip` (ex. pilote GPU Turnip pour la 3DS).
 * Utilise le navigateur interne quand MANAGE_EXTERNAL_STORAGE est accordé (contourne les bugs
 * de DocumentsUI sur Android 17), avec repli sur le sélecteur Android.
 */
@Composable
fun rememberZipFilePicker(title: String, onPicked: (Uri) -> Unit): () -> Unit {
    val app = rememberApp()
    var showBrowser by remember { mutableStateOf(false) }

    val safPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onPicked(uri)
    }

    if (showBrowser) {
        LocalFileBrowserDialog(
            title = title,
            extension = "zip",
            onSelect = { file ->
                showBrowser = false
                onPicked(Uri.fromFile(file))
            },
            onUseAndroidPicker = {
                showBrowser = false
                safPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
            },
            onDismiss = { showBrowser = false },
        )
    }

    return {
        if (app.saves.hasPublicAccess) showBrowser = true
        else safPicker.launch(arrayOf("application/zip", "application/x-zip-compressed", "*/*"))
    }
}

/** Sélecteur de dossier local (ex. import du dossier `sdmc` d'Azahar) sans passer par DocumentsUI. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun rememberAnyFolderPicker(title: String, onPicked: (File) -> Unit): () -> Unit {
    val app = rememberApp()
    val context = LocalContext.current
    var showBrowser by remember { mutableStateOf(false) }

    if (showBrowser) {
        val root = remember { Environment.getExternalStorageDirectory() }
        val defaultDir = remember { File(root, "Download").takeIf { it.isDirectory } ?: root }
        var currentDir by remember { mutableStateOf(defaultDir) }
        val subdirs = remember(currentDir) {
            runCatching {
                currentDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith('.') }?.sortedBy { it.name.lowercase() }
            }.getOrNull().orEmpty()
        }
        val relPath = remember(currentDir, root) {
            if (currentDir == root) context.getString(R.string.folder_browser_internal)
            else context.getString(R.string.folder_browser_internal) + " / " + currentDir.relativeTo(root).path
        }
        AlertDialog(
            onDismissRequest = { showBrowser = false },
            containerColor = ReBoyColors.Surface,
            title = {
                Column {
                    Text(title, color = Color.White, style = MaterialTheme.typography.titleMedium)
                    Text(relPath, color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            text = {
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    if (currentDir != root && currentDir.parentFile != null) {
                        item {
                            Row(
                                Modifier.fillMaxWidth().clickable { currentDir = currentDir.parentFile!! }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = ReBoyColors.Muted)
                                Spacer(Modifier.width(12.dp))
                                Text("..", color = Color.White)
                            }
                        }
                    }
                    items(subdirs) { dir ->
                        Row(
                            Modifier.fillMaxWidth().clickable { currentDir = dir }.padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Filled.Folder, null, tint = Color.White)
                            Spacer(Modifier.width(12.dp))
                            Text(dir.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { showBrowser = false }) { Text(stringResource(R.string.cancel), color = ReBoyColors.Muted) }
                    TextButton(onClick = {
                        val picked = currentDir
                        showBrowser = false
                        onPicked(picked)
                    }) { Text(stringResource(R.string.folder_browser_use), color = Color.White) }
                }
            },
        )
    }

    return {
        if (app.saves.hasPublicAccess) showBrowser = true
        else Toast.makeText(context, R.string.saves_keep_refused, Toast.LENGTH_SHORT).show()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LocalFileBrowserDialog(
    title: String,
    extension: String,
    onSelect: (File) -> Unit,
    onUseAndroidPicker: () -> Unit,
    onDismiss: () -> Unit,
) {
    val root = remember { Environment.getExternalStorageDirectory() }
    val defaultDir = remember { File(root, "Download").takeIf { it.isDirectory } ?: root }
    var currentDir by remember { mutableStateOf(defaultDir) }

    val entries = remember(currentDir) {
        runCatching { currentDir.listFiles()?.toList() }.getOrNull()
    }
    val subdirs = remember(entries) {
        entries.orEmpty()
            .filter { it.isDirectory && !it.name.startsWith('.') }
            .sortedBy { it.name.lowercase() }
    }
    val files = remember(entries, extension) {
        entries.orEmpty()
            .filter { it.isFile && it.extension.equals(extension, ignoreCase = true) }
            .sortedBy { it.name.lowercase() }
    }

    val isAtRoot = currentDir.absolutePath == root.absolutePath
    val internalStorageLabel = stringResource(R.string.folder_browser_internal)
    val displayPath = remember(currentDir, root, internalStorageLabel) {
        val rel = currentDir.absolutePath.removePrefix(root.absolutePath).trimStart('/')
        if (rel.isEmpty()) internalStorageLabel else "$internalStorageLabel / ${rel.replace("/", " / ")}"
    }

    val goUp: () -> Unit = {
        val parent = currentDir.parentFile
        if (parent != null && parent.absolutePath.startsWith(root.absolutePath)) {
            currentDir = parent
        }
    }

    BackHandler(enabled = !isAtRoot) { goUp() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(16.dp)
        Column(
            Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 560.dp)
                .fillMaxHeight(0.82f)
                .background(ReBoyColors.Surface, shape)
                .border(1.dp, ReBoyColors.Line, shape)
                .padding(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                if (!isAtRoot) {
                    IconButton(onClick = goUp) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = Color.White)
                    }
                } else {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = Color.White, modifier = Modifier.padding(10.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(displayPath, style = MaterialTheme.typography.bodySmall, color = ReBoyColors.Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(color = ReBoyColors.Line)

            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (subdirs.isEmpty() && files.isEmpty()) {
                    Text(
                        stringResource(R.string.folder_browser_no_subfolders),
                        color = ReBoyColors.Muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.align(Alignment.Center).padding(16.dp),
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    ) {
                        items(files, key = { "f:" + it.absolutePath }) { file ->
                            val rowShape = RoundedCornerShape(10.dp)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .reboyFocus(rowShape)
                                    .clickable { onSelect(file) }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.CheckCircle, contentDescription = null, tint = Color(0xFF4ADE80), modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    file.name,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                        items(subdirs, key = { "d:" + it.absolutePath }) { dir ->
                            val rowShape = RoundedCornerShape(10.dp)
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .reboyFocus(rowShape)
                                    .clickable { currentDir = dir }
                                    .padding(horizontal = 10.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Folder, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    dir.name,
                                    color = Color.White,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = ReBoyColors.Muted)
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = ReBoyColors.Line)
            Spacer(Modifier.height(10.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
            ) {
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.cancel), color = ReBoyColors.Muted, maxLines = 1, softWrap = false)
                }
                TextButton(onClick = onUseAndroidPicker) {
                    Text(stringResource(R.string.folder_access_saf_fallback), color = ReBoyColors.Muted, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}
