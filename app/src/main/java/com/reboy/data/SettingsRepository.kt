package com.reboy.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.reboy.core.Platform
import com.reboy.core.Profile
import com.reboy.util.shortHash
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "reboy_settings")

/** Stocke les réglages : général, par console, par jeu, et les profils joueurs. */
class SettingsRepository(context: Context) {
    private val store = context.applicationContext.settingsStore

    private val generalKey = stringPreferencesKey("general")
    private val profilesKey = stringPreferencesKey("profiles")
    private fun consoleKey(p: Platform) = stringPreferencesKey("console_${p.id}")
    private fun gameKey(gameId: String) = stringPreferencesKey("game_${gameId.shortHash()}")

    val general: Flow<GeneralSettings> =
        store.data.map { GeneralSettings.fromJson(it[generalKey]) }.distinctUntilChanged()

    fun console(platform: Platform): Flow<ConsoleSettings> =
        store.data.map { ConsoleSettings.fromJson(it[consoleKey(platform)], platform) }.distinctUntilChanged()

    fun game(gameId: String): Flow<GameOverrides> =
        store.data.map { GameOverrides.fromJson(it[gameKey(gameId)]) }.distinctUntilChanged()

    suspend fun currentGeneral(): GeneralSettings = general.first()

    suspend fun updateGeneral(transform: (GeneralSettings) -> GeneralSettings) {
        store.edit { it[generalKey] = transform(GeneralSettings.fromJson(it[generalKey])).toJson() }
    }

    suspend fun updateConsole(platform: Platform, transform: (ConsoleSettings) -> ConsoleSettings) {
        val key = consoleKey(platform)
        store.edit { it[key] = transform(ConsoleSettings.fromJson(it[key], platform)).toJson() }
    }

    suspend fun resetConsole(platform: Platform) {
        store.edit { it.remove(consoleKey(platform)) }
    }

    suspend fun updateGame(gameId: String, transform: (GameOverrides) -> GameOverrides) {
        val key = gameKey(gameId)
        store.edit {
            val next = transform(GameOverrides.fromJson(it[key]))
            if (next.isEmpty) it.remove(key) else it[key] = next.toJson()
        }
    }

    // ---------- Profils ----------

    val profiles: Flow<List<Profile>> = store.data.map { prefs ->
        parseProfiles(prefs[profilesKey]).ifEmpty { listOf(Profile(Profile.DEFAULT_ID, "Joueur 1")) }
    }.distinctUntilChanged()

    suspend fun addProfile(name: String, avatar: Int, photo: String? = null): Profile {
        val profile = Profile(UUID.randomUUID().toString(), name.trim().ifBlank { "Joueur" }, avatar, photo)
        store.edit { it[profilesKey] = writeProfiles(currentProfiles(it) + profile) }
        return profile
    }

    suspend fun updateProfile(profile: Profile) {
        store.edit { prefs ->
            prefs[profilesKey] = writeProfiles(currentProfiles(prefs).map { if (it.id == profile.id) profile else it })
        }
    }

    suspend fun deleteProfile(id: String) {
        store.edit { prefs ->
            val remaining = currentProfiles(prefs).filterNot { it.id == id }
            prefs[profilesKey] = writeProfiles(remaining.ifEmpty { listOf(Profile(Profile.DEFAULT_ID, "Joueur 1")) })
            val general = GeneralSettings.fromJson(prefs[generalKey])
            if (general.activeProfileId == id) {
                prefs[generalKey] = general.copy(activeProfileId = remaining.firstOrNull()?.id ?: Profile.DEFAULT_ID).toJson()
            }
        }
    }

    private fun currentProfiles(prefs: Preferences): List<Profile> =
        parseProfiles(prefs[profilesKey]).ifEmpty { listOf(Profile(Profile.DEFAULT_ID, "Joueur 1")) }

    private fun parseProfiles(json: String?): List<Profile> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Profile(
                    o.getString("id"), o.getString("name"), o.optInt("avatar", 0),
                    o.optString("photo").takeIf { it.isNotBlank() && it != "null" },
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun writeProfiles(list: List<Profile>): String = JSONArray().apply {
        list.forEach { put(
                JSONObject().put("id", it.id).put("name", it.name).put("avatar", it.avatar)
                    .put("photo", it.photo ?: JSONObject.NULL),
            ) }
    }.toString()
}
