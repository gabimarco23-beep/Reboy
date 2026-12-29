package com.reboy.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.net.Uri
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.util.shortHash
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.Normalizer
import org.json.JSONObject

/**
 * Jaquettes automatiques, sans rien faire :
 * 1. jaquette officielle en ligne (base libretro-thumbnails), trouvée par le nom du fichier
 *    ou, pour la NDS, par le vrai titre lu dans la cartouche ;
 * 2. sinon, pour la NDS, l'icône du jeu intégrée à la cartouche (celle du menu de la console).
 * Les images sont gardées dans l'appli ; une jaquette choisie à la main n'est jamais remplacée.
 */
class CoverFetcher(context: Context, private val library: LibraryRepository, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "covers").apply { mkdirs() }
    private val prefs = appContext.getSharedPreferences("reboy_covers", Context.MODE_PRIVATE)
    private val attempted = mutableSetOf<String>()
    private val listings = mutableMapOf<String, List<String>?>()

    fun start() {
        scope.launch(Dispatchers.IO) {
            library.games.collect { games ->
                val done = prefs.getStringSet(KEY_DONE, emptySet()).orEmpty()
                for (game in games) {
                    if (game.coverUri != null || game.id in done || !attempted.add(game.id)) continue
                    runCatching { fetch(game) }
                }
            }
        }
    }

    private suspend fun fetch(game: Game) {
        val nds = if (game.platform == Platform.NDS) readNdsBanner(game) else null
        var networkOk = false

        val names = buildList {
            add(game.fileName.substringBeforeLast('.'))
            nds?.title?.let { add(it) }
        }
        for (system in systemsFor(game)) {
            val listing = listing(system) ?: continue
            networkOk = true
            val match = bestMatch(names, listing) ?: continue
            val bytes = thumbUrls(system, match).firstNotNullOfOrNull { download(it) } ?: continue
            if (save(game, bytes)) return markDone(game)
        }

        val icon = nds?.icon
        if (icon != null) {
            val out = ByteArrayOutputStream()
            icon.compress(Bitmap.CompressFormat.PNG, 100, out)
            if (save(game, out.toByteArray())) return markDone(game)
        }
        // Sans réseau on réessaiera au prochain lancement ; sinon on n'insiste pas
        if (networkOk) markDone(game)
    }

    private fun markDone(game: Game) {
        val done = prefs.getStringSet(KEY_DONE, emptySet()).orEmpty()
        prefs.edit().putStringSet(KEY_DONE, done + game.id).apply()
    }

    private suspend fun save(game: Game, bytes: ByteArray): Boolean {
        if (BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) return false
        val file = File(dir, "${game.id.shortHash()}.png")
        file.writeBytes(bytes)
        library.setCover(game.id, Uri.fromFile(file))
        return true
    }

    // ---------- Jaquettes en ligne ----------

    private fun systemsFor(game: Game): List<String> = when (game.platform) {
        Platform.GBA -> listOf("Nintendo - Game Boy Advance")
        Platform.NDS -> listOf("Nintendo - Nintendo DS")
        Platform.N3DS -> listOf("Nintendo - Nintendo 3DS")
        Platform.N64 -> listOf("Nintendo - Nintendo 64")
        Platform.WIIU -> emptyList() // ses jeux sont sur le PC
        Platform.RPGM -> emptyList() // fan games : pas de catalogue de jaquettes, le joueur en choisit une
        Platform.GBC -> if (game.fileName.endsWith(".gb", ignoreCase = true)) {
            listOf("Nintendo - Game Boy", "Nintendo - Game Boy Color")
        } else {
            listOf("Nintendo - Game Boy Color", "Nintendo - Game Boy")
        }
    }

    /** Liste des jaquettes disponibles pour une console (téléchargée une fois puis gardée 30 jours). */
    private fun listing(system: String): List<String>? {
        listings[system]?.let { return it }
        val cache = File(dir, "list_${system.shortHash()}.txt")
        val fresh = cache.exists() && System.currentTimeMillis() - cache.lastModified() < 30L * 24 * 3600 * 1000
        val names = if (fresh) {
            cache.readLines().filter { it.isNotBlank() }
        } else {
            val online = listingFromSite(system) ?: listingFromGitHub(system)
            if (online.isNullOrEmpty()) {
                if (cache.exists()) cache.readLines().filter { it.isNotBlank() } else null
            } else {
                online.also { cache.writeText(it.joinToString("\n")) }
            }
        }
        if (names != null) listings[system] = names
        return names
    }

    /** Page d'index du site libretro (liste HTML des fichiers). */
    private fun listingFromSite(system: String): List<String>? {
        val html = download("$BASE/${enc(system)}/Named_Boxarts/")?.toString(Charsets.UTF_8) ?: return null
        return Regex("href=\"([^\"]+)\\.png\"").findAll(html)
            .map { URLDecoder.decode(it.groupValues[1].replace("+", "%2B"), "UTF-8").substringAfterLast('/') }
            .toList()
            .takeIf { it.isNotEmpty() }
    }

    /** Secours : le même catalogue sur GitHub (dépôt libretro-thumbnails, dossier Named_Boxarts). */
    private fun listingFromGitHub(system: String): List<String>? {
        val repo = githubRepo(system)
        val root = download("https://api.github.com/repos/libretro-thumbnails/$repo/git/trees/master")
            ?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return null
        val tree = root.getJSONArray("tree")
        val sha = (0 until tree.length()).map { tree.getJSONObject(it) }
            .firstOrNull { it.optString("path") == "Named_Boxarts" }?.optString("sha") ?: return null
        val boxarts = download("https://api.github.com/repos/libretro-thumbnails/$repo/git/trees/$sha")
            ?.let { JSONObject(it.toString(Charsets.UTF_8)) } ?: return null
        val files = boxarts.getJSONArray("tree")
        return (0 until files.length()).map { files.getJSONObject(it).optString("path") }
            .filter { it.endsWith(".png") }
            .map { it.removeSuffix(".png") }
            .takeIf { it.isNotEmpty() }
    }

    private fun githubRepo(system: String) = system.replace(" ", "_")

    private fun thumbUrls(system: String, name: String) = listOf(
        "$BASE/${enc(system)}/Named_Boxarts/${enc(name)}.png",
        "https://raw.githubusercontent.com/libretro-thumbnails/${githubRepo(system)}/master/Named_Boxarts/${enc(name)}.png",
    )

    /**
     * Trouve la jaquette qui correspond le mieux : même titre une fois les accents, la ponctuation
     * et les mentions entre parenthèses retirés ; les versions FR / EU / US passent en premier.
     */
    private fun bestMatch(names: List<String>, listing: List<String>): String? {
        val byKey = listing.groupBy { key(it) }
        for (name in names) {
            val k = key(name)
            if (k.isBlank()) continue
            byKey[k]?.let { return preferRegion(it) }
        }
        // Sinon, un titre qui commence pareil (ex. « Pokemon Emerald » → « Pokemon - Emerald Version »)
        for (name in names) {
            val k = key(name)
            if (k.length < 6) continue
            val hits = listing.filter { key(it).startsWith(k) || k.startsWith(key(it)) && key(it).length >= 6 }
            if (hits.isNotEmpty()) return preferRegion(hits.sortedBy { (key(it).length - k.length).let { d -> if (d < 0) -d else d } }.take(6))
        }
        return null
    }

    private fun preferRegion(candidates: List<String>): String {
        val order = listOf("France", "Europe", "USA", "World")
        return candidates.minByOrNull { c ->
            val i = order.indexOfFirst { c.contains(it) }
            (if (i < 0) order.size else i) * 10 + (if (c.contains("Beta") || c.contains("Proto") || c.contains("Demo")) 5 else 0)
        } ?: candidates.first()
    }

    private fun key(s: String): String {
        val noTags = s.replace(Regex("\\s*[\\(\\[][^\\)\\]]*[\\)\\]]"), "")
        val ascii = Normalizer.normalize(noTags, Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")
        return ascii.lowercase().replace("&", "and").replace(Regex("[^a-z0-9]"), "")
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun download(url: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "ReBoy")
        try {
            if (conn.responseCode != 200) null else conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    // ---------- Bannière NDS (titre + icône 32 × 32) ----------

    private class NdsBanner(val title: String?, val icon: Bitmap?)

    private fun readNdsBanner(game: Game): NdsBanner? = runCatching {
        val stream = if (game.uri.scheme == "file") {
            game.uri.path?.let { java.io.File(it).inputStream() }
        } else {
            appContext.contentResolver.openInputStream(game.uri)
        }
        stream?.use { input ->
            val header = input.readExactly(0x200) ?: return@use null
            val offset = (header[0x68].toInt() and 0xFF) or ((header[0x69].toInt() and 0xFF) shl 8) or
                ((header[0x6A].toInt() and 0xFF) shl 16) or ((header[0x6B].toInt() and 0xFF) shl 24)
            if (offset < 0x200) return@use null
            input.skipFully((offset - 0x200).toLong())
            val banner = input.readExactly(0x840) ?: return@use null
            NdsBanner(readTitle(banner, 0x340), decodeIcon(banner))
        }
    }.getOrNull()

    /** Titre anglais de la bannière (UTF-16), première ligne seulement. */
    private fun readTitle(b: ByteArray, at: Int): String? {
        val sb = StringBuilder()
        var i = at
        while (i + 1 < at + 0x100) {
            val c = ((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)).toChar()
            if (c == '\u0000' || c == '\n') break
            sb.append(c)
            i += 2
        }
        return sb.toString().trim().ifBlank { null }
    }

    /** Icône 32 × 32 en 16 couleurs (tuiles 8 × 8), agrandie en gros pixels sur fond transparent. */
    private fun decodeIcon(b: ByteArray): Bitmap {
        val palette = IntArray(16) { i ->
            val c = (b[0x220 + i * 2].toInt() and 0xFF) or ((b[0x221 + i * 2].toInt() and 0xFF) shl 8)
            val r = (c and 31) shl 3
            val g = ((c shr 5) and 31) shl 3
            val bl = ((c shr 10) and 31) shl 3
            if (i == 0) 0 else (0xFF shl 24) or (r shl 16) or (g shl 8) or bl
        }
        val pixels = IntArray(32 * 32)
        for (tile in 0 until 16) {
            val tx = (tile % 4) * 8
            val ty = (tile / 4) * 8
            for (py in 0 until 8) for (px in 0 until 8) {
                val byte = b[0x20 + tile * 32 + py * 4 + px / 2].toInt() and 0xFF
                val index = if (px % 2 == 0) byte and 0x0F else byte shr 4
                pixels[(ty + py) * 32 + tx + px] = palette[index]
            }
        }
        val small = Bitmap.createBitmap(pixels, 32, 32, Bitmap.Config.ARGB_8888)
        val big = Bitmap.createScaledBitmap(small, 192, 192, false)
        val out = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(big, 32f, 32f, Paint().apply { isFilterBitmap = false })
        return out
    }

    private fun InputStream.readExactly(n: Int): ByteArray? {
        val buf = ByteArray(n)
        var read = 0
        while (read < n) {
            val r = read(buf, read, n - read)
            if (r < 0) return null
            read += r
        }
        return buf
    }

    private fun InputStream.skipFully(n: Long) {
        var left = n
        while (left > 0) {
            val s = skip(left)
            if (s <= 0) {
                if (read() < 0) return
                left--
            } else left -= s
        }
    }

    private companion object {
        const val BASE = "https://thumbnails.libretro.com"
        const val KEY_DONE = "done"
    }
}
