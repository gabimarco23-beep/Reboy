package com.reboy.ui.saves

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Profile
import com.reboy.data.SaveManager
import com.reboy.files.ReBoyDocumentsProvider
import com.reboy.ui.navigation.rememberApp
import kotlinx.coroutines.launch
import java.io.File

/** Sélecteur de fichier qui s'ouvre directement dans le dossier « À importer » de ReBoy. */
class OpenSaveDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(
            DocumentsContract.EXTRA_INITIAL_URI,
            ReBoyDocumentsProvider.documentUri(ReBoyDocumentsProvider.ROOT_DOC + SaveManager.INBOX),
        )
}

/** Message affiché au joueur après un import. */
fun SaveManager.ImportResult.message(): Int = when (this) {
    SaveManager.ImportResult.OK -> R.string.save_imported
    SaveManager.ImportResult.CONVERTED -> R.string.save_imported_converted
    SaveManager.ImportResult.EMPTY -> R.string.save_import_empty
    SaveManager.ImportResult.TOO_BIG -> R.string.save_import_too_big
    SaveManager.ImportResult.NOT_A_SAVE -> R.string.save_import_state
    SaveManager.ImportResult.NOT_N64 -> R.string.save_import_n64
    SaveManager.ImportResult.FAILED -> R.string.save_import_failed
}

/** Importe [source] comme sauvegarde de [game] et affiche le résultat. */
suspend fun importSave(context: Context, saves: SaveManager, game: Game, profile: Profile, source: Uri) {
    val result = saves.import(game, profile, source)
    val long = result == SaveManager.ImportResult.NOT_A_SAVE || result == SaveManager.ImportResult.NOT_N64
    Toast.makeText(context, result.message(), if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
}

/** Ouvre la feuille de partage d'Android (Google Drive, e-mail, Bluetooth…) pour un fichier du dossier ReBoy. */
fun shareFile(context: Context, file: File, mime: String = "application/octet-stream"): Boolean {
    val uri = ReBoyDocumentsProvider.uriFor(context, file) ?: return false
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, file.name)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val chooser = Intent.createChooser(send, context.getString(R.string.share_with))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return runCatching { context.startActivity(chooser) }.isSuccess
}

/** Ouvre le dossier ReBoy dans l'appli Fichiers, ou affiche son chemin si c'est impossible. */
fun openReBoyFolder(context: Context, saves: SaveManager) {
    if (!ReBoyDocumentsProvider.openInFilesApp(context)) {
        Toast.makeText(context, context.getString(R.string.open_folder_failed, saves.root.path), Toast.LENGTH_LONG).show()
    }
}

/**
 * Demande l'accès aux fichiers du téléphone pour ranger les sauvegardes dans « Stockage interne/ReBoy »
 * (gardé après une désinstallation), puis y déplace ce qui était dans le dossier privé.
 * Renvoie la fonction qui lance la demande.
 */
@Composable
fun rememberKeepSavesRequest(onDone: (Boolean) -> Unit = {}): () -> Unit {
    val app = rememberApp()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val done = rememberUpdatedState(onDone)

    val afterGrant: () -> Unit = {
        val granted = app.saves.hasPublicAccess
        if (granted) {
            scope.launch {
                val moved = app.saves.migrateToPublic()
                app.saves.ensureFolders()
                if (moved > 0) Toast.makeText(context, context.getString(R.string.saves_migrated, moved), Toast.LENGTH_SHORT).show()
                done.value(true)
            }
        } else {
            Toast.makeText(context, R.string.saves_keep_refused, Toast.LENGTH_LONG).show()
            done.value(false)
        }
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { afterGrant() }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { afterGrant() }

    return {
        when {
            app.saves.hasPublicAccess -> afterGrant()
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                val perApp = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                val general = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                if (runCatching { settingsLauncher.launch(perApp) }.isFailure) {
                    runCatching { settingsLauncher.launch(general) }
                }
            }
            else -> permissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
    }
}
