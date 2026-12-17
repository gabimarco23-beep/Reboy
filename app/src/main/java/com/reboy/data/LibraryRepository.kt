package com.reboy.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.documentfile.provider.DocumentFile
import com.reboy.core.Game
import com.reboy.core.Platform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Context.libraryStore: DataStore<Preferences> by preferencesDataStore(name = "reboy_library")

/** Infos qu'on garde sur un jeu en plus du fichier lui-même. */
private data class GameMeta(
    val coverUri: String? = null,
    val favorite: Boolean = false,
    val lastPlayed: Long = 0L,
    val playTimeMs: Long = 0L,
)

/** Fichier trouvé pendant le scan d'un dossier. */
private data class ScannedFile(val uri: Uri, val name: String, val platform: Platform)

/**
 * Bibliothèque de jeux : un ou plusieurs dossiers par console, scannés par extension
 * (.gba / .gb .gbc / .nds). Pour RPG Maker, chaque dossier contenant Game.ini est un jeu. Les jaquettes sont ajoutées à la main par le joueur.
 */
class LibraryRepository(context: Context, scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val store = appContext.libraryStore
    private val metaKey = stringPreferencesKey("meta")
    private fun foldersKey(p: Platform) = stringSetPreferencesKey("folders_${p.id}")

    private val scanned = MutableStateFlow<List<ScannedFile>>(emptyList())
    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    fun folders(platform: Platform): Flow<Set<String>> = store.data.map { it[foldersKey(platform)] ?: emptySet() }

    private val meta: Flow<Map<String, GameMeta>> = store.data.map { parseMeta(it[metaKey]) }

    /** Tous les jeux, triés par nom. */
    val games: StateFlow<List<Game>> = combine(scanned, meta) { files, metas ->
        files.map { f ->
            val id = f.uri.toString()
            val m = metas[id] ?: GameMeta()
            Game(
                id = id,
                uri = f.uri,
                title = if (f.platform == Platform.RPGM) prettyFolderTitle(f.name) else prettyTitle(f.name),
                fileName = f.name,
                platform = f.platform,
                coverUri = m.coverUri?.let(Uri::parse),
                favorite = m.favorite,
                lastPlayed = m.lastPlayed,
                playTimeMs = m.playTimeMs,
            )
        }.sortedBy { it.title.lowercase() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        scope.launch { refresh() }
    }

    fun game(id: String): Game? = games.value.firstOrNull { it.id == id }

    suspend fun addFolder(platform: Platform, treeUri: Uri) {
        runCatching {
            appContext.contentResolver.takePersistableUriPermission(
                treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        store.edit { it[foldersKey(platform)] = (it[foldersKey(platform)] ?: emptySet()) + treeUri.toString() }
        refresh()
    }

    suspend fun removeFolder(platform: Platform, treeUri: String) {
        store.edit { it[foldersKey(platform)] = (it[foldersKey(platform)] ?: emptySet()) - treeUri }
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(
                Uri.parse(treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
        refresh()
    }

    /** Rescanne tous les dossiers de toutes les consoles. */
    suspend fun refresh() {
        _scanning.value = true
        try {
            val result = withContext(Dispatchers.IO) {
                Platform.entries.flatMap { platform ->
                    folders(platform).first().flatMap { scanFolder(Uri.parse(it), platform) }
                }.distinctBy { it.uri.toString() }
            }
            scanned.value = result
        } finally {
            _scanning.value = false
        }
    }

    private fun scanFolder(treeUri: Uri, platform: Platform): List<ScannedFile> {
        val root = DocumentFile.fromTreeUri(appContext, treeUri) ?: return emptyList()
        val found = mutableListOf<ScannedFile>()
        fun walk(dir: DocumentFile, depth: Int) {
            val files = dir.listFiles()
            if (platform == Platform.RPGM) {
                // Fan game RPG Maker : le dossier entier est le jeu, on n'explore pas ses milliers d'images
                if (files.any { it.isFile && it.name.equals(Platform.RPGM_MARKER, ignoreCase = true) }) {
                    found += ScannedFile(dir.uri, dir.name ?: "RPG Maker", platform)
                    return
                }
                files.forEach { if (it.isDirectory && depth < 3) walk(it, depth + 1) }
                return
            }
            files.forEach { file ->
                val name = file.name ?: return@forEach
                if (file.isDirectory && depth < 3) walk(file, depth + 1)
                else if (file.isFile && Platform.forFileName(name) == platform) {
                    found += ScannedFile(file.uri, name, platform)
                }
            }
        }
        runCatching { walk(root, 0) }
        return found
    }

    suspend fun setFavorite(gameId: String, favorite: Boolean) = editMeta(gameId) { it.copy(favorite = favorite) }

    suspend fun setCover(gameId: String, imageUri: Uri?) {
        imageUri?.let {
            runCatching { appContext.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        editMeta(gameId) { it.copy(coverUri = imageUri?.toString()) }
    }

    suspend fun recordSession(gameId: String, durationMs: Long) = editMeta(gameId) {
        it.copy(lastPlayed = System.currentTimeMillis(), playTimeMs = it.playTimeMs + durationMs.coerceAtLeast(0))
    }

    private suspend fun editMeta(gameId: String, transform: (GameMeta) -> GameMeta) {
        store.edit { prefs ->
            val all = parseMeta(prefs[metaKey]).toMutableMap()
            all[gameId] = transform(all[gameId] ?: GameMeta())
            prefs[metaKey] = writeMeta(all)
        }
    }

    private fun parseMeta(json: String?): Map<String, GameMeta> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val o = JSONObject(json)
            o.keys().asSequence().associateWith { key ->
                val m = o.getJSONObject(key)
                GameMeta(
                    coverUri = if (m.has("cover") && !m.isNull("cover")) m.getString("cover") else null,
                    favorite = m.optBoolean("fav"),
                    lastPlayed = m.optLong("last"),
                    playTimeMs = m.optLong("time"),
                )
            }
        }.getOrDefault(emptyMap())
    }

    private fun writeMeta(all: Map<String, GameMeta>): String = JSONObject().apply {
        all.forEach { (id, m) ->
            put(id, JSONObject().apply {
                m.coverUri?.let { put("cover", it) }
                put("fav", m.favorite); put("last", m.lastPlayed); put("time", m.playTimeMs)
            })
        }
    }.toString()

    companion object {
        /** Dossier « Pokemon_Solar_Eclipse (v1.2) » → « Pokemon Solar Eclipse » (pas d'extension à retirer). */
        fun prettyFolderTitle(folder: String): String = prettyTitle("$folder.dir")

        /** « Pokemon - Emeraude (France).gba » → « Pokemon - Emeraude » */
        fun prettyTitle(fileName: String): String =
            fileName.substringBeforeLast('.')
                .replace(Regex("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]"), "")
                .replace('_', ' ')
                .trim()
                .ifBlank { fileName }
    }
}
