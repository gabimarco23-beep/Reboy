package com.reboy.core

import android.net.Uri

/** Un jeu trouvé dans un dossier de la bibliothèque. [id] = l'adresse (Uri) du fichier. */
data class Game(
    val id: String,
    val uri: Uri,
    val title: String,
    val fileName: String,
    val platform: Platform,
    val coverUri: Uri? = null,
    val favorite: Boolean = false,
    val lastPlayed: Long = 0L,
    val playTimeMs: Long = 0L,
)

/** Profil joueur : chaque sauvegarde est liée à un profil. */
data class Profile(
    val id: String,
    val name: String,
    /** Index d'avatar (motif en pixels) de 0 à [AVATAR_COUNT] - 1. */
    val avatar: Int = 0,
    /** Photo de profil : chemin d'une copie dans le stockage de l'appli, ou null pour l'avatar en pixels. */
    val photo: String? = null,
) {
    companion object {
        const val AVATAR_COUNT = 8
        const val DEFAULT_ID = "default"
    }
}
