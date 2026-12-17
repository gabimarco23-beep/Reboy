package com.reboy.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.reboy.core.Game
import com.reboy.core.Profile
import com.reboy.util.safeFileName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Sauvegardes physiques sur le téléphone (Android/data/com.reboy.emulator/files/saves).
 *
 * - Sauvegarde du jeu : « <Nom du jeu> - <Profil>.sav »
 * - Sauvegardes rapides : « <Nom du jeu> - <Profil>.state<N> » + une image d'aperçu .png
 *
 * L'export et l'import passent par le sélecteur de fichiers d'Android, qui propose aussi
 * Google Drive quand l'appli Drive est installée : le joueur choisit où il veut.
 */
class SaveManager(context: Context) {
    private val appContext = context.applicationContext

    private val root: File
        get() = appContext.getExternalFilesDir(null) ?: appContext.filesDir

    private fun baseName(game: Game, profile: Profile) = "${game.title} - ${profile.name}".safeFileName()

    private fun dir(name: String, game: Game) = File(root, "$name/${game.platform.id}").apply { mkdirs() }

    fun saveFile(game: Game, profile: Profile): File = File(dir("saves", game), "${baseName(game, profile)}.sav")

    fun stateFile(game: Game, profile: Profile, slot: Int): File =
        File(dir("states", game), "${baseName(game, profile)}.state$slot")

    fun stateThumbnail(game: Game, profile: Profile, slot: Int): File =
        File(dir("states", game), "${baseName(game, profile)}.state$slot.png")

    fun screenshotDir(): File = File(root, "screenshots").apply { mkdirs() }

    /** Nom proposé au joueur quand il exporte. */
    fun exportName(game: Game, profile: Profile) = "${baseName(game, profile)}.sav"

    suspend fun writeThumbnail(file: File, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        runCatching { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    /** Copie la sauvegarde vers l'endroit choisi (fichier sur le téléphone, Google Drive…). */
    suspend fun export(game: Game, profile: Profile, target: Uri): Boolean = withContext(Dispatchers.IO) {
        val source = saveFile(game, profile)
        if (!source.exists()) return@withContext false
        runCatching {
            appContext.contentResolver.openOutputStream(target, "w")?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } != null
        }.getOrDefault(false)
    }

    /** Remplace la sauvegarde du jeu pour ce profil par un fichier choisi par le joueur. */
    suspend fun import(game: Game, profile: Profile, source: Uri): Boolean = withContext(Dispatchers.IO) {
        val target = saveFile(game, profile)
        runCatching {
            if (target.exists()) target.copyTo(File(target.path + ".bak"), overwrite = true)
            appContext.contentResolver.openInputStream(source)?.use { input ->
                target.outputStream().use { input.copyTo(it) }
            } != null
        }.getOrDefault(false)
    }

    fun hasSave(game: Game, profile: Profile) = saveFile(game, profile).exists()
}
