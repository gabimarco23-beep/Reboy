package com.reboy.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.reboy.core.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Ce que le moteur doit utiliser comme BIOS. */
sealed interface BiosChoice {
    /** BIOS libre fourni par le moteur lui-même (mGBA, SameBoy, melonDS) : on peut jouer dès l'installation. */
    data object BuiltIn : BiosChoice

    /** Fichier BIOS fourni par le joueur, extrait de sa propre console. */
    data class Custom(val file: File) : BiosChoice
}

/**
 * Gestion des BIOS. ReBoy ne fournit aucun BIOS de Nintendo : par défaut chaque moteur
 * utilise son propre BIOS libre. Le joueur peut en choisir un autre dans les paramètres.
 */
class BiosManager(context: Context) {
    private val appContext = context.applicationContext

    private fun dir(platform: Platform) = File(appContext.filesDir, "bios/${platform.id}").apply { mkdirs() }

    fun choice(platform: Platform, settings: ConsoleSettings): BiosChoice {
        if (settings.biosMode == BiosMode.BUILT_IN) return BiosChoice.BuiltIn
        val file = settings.customBiosName?.let { File(dir(platform), it) }
        return if (file != null && file.exists()) BiosChoice.Custom(file) else BiosChoice.BuiltIn
    }

    /** Copie le fichier choisi dans l'appli et renvoie son nom, ou null en cas d'échec. */
    suspend fun importCustom(platform: Platform, source: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val name = displayName(source) ?: "bios_${platform.id}.bin"
            dir(platform).listFiles()?.forEach { it.delete() }
            appContext.contentResolver.openInputStream(source)?.use { input ->
                File(dir(platform), name).outputStream().use { input.copyTo(it) }
            } ?: return@runCatching null
            name
        }.getOrNull()
    }

    private fun displayName(uri: Uri): String? =
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
}
