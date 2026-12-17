package com.reboy.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.reboy.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Une version plus récente de ReBoy, publiée sur GitHub. */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val notes: String,
    val apkUrl: String,
    val apkSize: Long,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    data class Available(val info: UpdateInfo) : UpdateState
    data class Downloading(val info: UpdateInfo, val progress: Float) : UpdateState
    data class ReadyToInstall(val info: UpdateInfo, val apk: File) : UpdateState
    data class Failed(val info: UpdateInfo?, val reason: String) : UpdateState
}

/**
 * Mises à jour intégrées.
 *
 * Chaque envoi sur GitHub compile un APK et le publie dans une « release » (par défaut « dernier-apk »).
 * Le texte de cette release contient `reboy-version-code: N`. Si N est plus grand que la version
 * installée, l'appli propose la mise à jour, télécharge l'APK puis ouvre l'installateur d'Android,
 * qui l'installe par-dessus : même signature, donc rien n'est désinstallé et les données restent.
 */
object UpdateManager {
    private const val PREFS = "reboy_updates"
    private const val KEY_AUTO = "auto_check"
    private const val KEY_DISMISSED = "dismissed_version"
    private const val KEY_NOTIFIED = "notified_version"
    private val VERSION_REGEX = Regex("""reboy-version-code\s*[:=]\s*(\d+)""")

    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    /** true quand une mise à jour a été trouvée et que la fenêtre doit s'afficher d'elle-même. */
    private val _prompt = MutableStateFlow(false)
    val prompt: StateFlow<Boolean> = _prompt.asStateFlow()

    val installedVersionCode: Int get() = BuildConfig.VERSION_CODE

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isAutoCheck(context: Context) = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAutoCheck(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO, enabled).apply()
        UpdateWorker.schedule(context, enabled)
    }

    fun wasNotified(context: Context, versionCode: Int) = prefs(context).getInt(KEY_NOTIFIED, 0) >= versionCode
    fun markNotified(context: Context, versionCode: Int) = prefs(context).edit().putInt(KEY_NOTIFIED, versionCode).apply()

    /** Ouvre la fenêtre de mise à jour (depuis la notification ou les paramètres). */
    fun showPrompt() { _prompt.value = true }

    /** « Plus tard » : on ne redemande plus pour cette version au démarrage. */
    fun dismiss(context: Context) {
        (_state.value as? UpdateState.Available)?.let {
            prefs(context).edit().putInt(KEY_DISMISSED, it.info.versionCode).apply()
        }
        _prompt.value = false
    }

    fun closePrompt() { _prompt.value = false }

    /**
     * Cherche une nouvelle version. [userAsked] = depuis le bouton des paramètres : affiche aussi
     * « à jour » et ignore le « Plus tard » donné auparavant.
     */
    suspend fun check(context: Context, userAsked: Boolean = false): UpdateInfo? {
        val current = _state.value
        if (current is UpdateState.Downloading || current is UpdateState.Checking) return null
        _state.value = UpdateState.Checking
        val info = runCatching { fetchLatest() }.getOrElse {
            _state.value = if (userAsked) UpdateState.Failed(null, it.message ?: it.javaClass.simpleName) else UpdateState.Idle
            return null
        }
        if (info == null || info.versionCode <= installedVersionCode) {
            _state.value = if (userAsked) UpdateState.UpToDate else UpdateState.Idle
            return null
        }
        _state.value = UpdateState.Available(info)
        val dismissed = prefs(context).getInt(KEY_DISMISSED, 0)
        if (userAsked || info.versionCode > dismissed) _prompt.value = true
        return info
    }

    /** Lit la release GitHub suivie. Renvoie null si elle n'existe pas (en cours de publication). */
    suspend fun fetchLatest(): UpdateInfo? = withContext(Dispatchers.IO) {
        val url = URL("https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/tags/${BuildConfig.UPDATE_TAG}")
        val conn = open(url, "application/vnd.github+json")
        try {
            when (conn.responseCode) {
                HttpURLConnection.HTTP_OK -> Unit
                HttpURLConnection.HTTP_NOT_FOUND -> return@withContext null
                else -> error("GitHub ${conn.responseCode}")
            }
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val body = json.optString("body")
            val code = VERSION_REGEX.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: return@withContext null
            val assets = json.optJSONArray("assets") ?: return@withContext null
            val apk = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) } ?: return@withContext null
            // Dépôt privé : l'APK se télécharge par l'API avec le jeton. Dépôt public : lien direct.
            val apkUrl = if (BuildConfig.UPDATE_TOKEN.isNotEmpty()) apk.optString("url") else apk.optString("browser_download_url")
            val name = Regex("""reboy-version-name\s*[:=]\s*(\S+)""").find(body)?.groupValues?.get(1) ?: "0.2.$code"
            // Première ligne du texte = message du dernier changement
            val notes = body.lines().firstOrNull { it.isNotBlank() && !it.startsWith("reboy-") }.orEmpty().trim()
            UpdateInfo(code, name, notes, apkUrl, apk.optLong("size"))
        } finally {
            conn.disconnect()
        }
    }

    /** Télécharge l'APK dans le cache de l'appli, puis lance l'installation. */
    suspend fun downloadAndInstall(context: Context, info: UpdateInfo) {
        if (_state.value is UpdateState.Downloading) return
        _state.value = UpdateState.Downloading(info, 0f)
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val target = File(dir, "ReBoy-${info.versionCode}.apk")
        val result = runCatching {
            withContext(Dispatchers.IO) {
                dir.listFiles()?.filter { it != target }?.forEach { it.delete() }
                val conn = open(URL(info.apkUrl), "application/octet-stream")
                try {
                    if (conn.responseCode != HttpURLConnection.HTTP_OK) error("GitHub ${conn.responseCode}")
                    val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.apkSize
                    val part = File(dir, target.name + ".part")
                    conn.inputStream.use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var done = 0L
                            var lastReported = 0f
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                done += n
                                if (total > 0) {
                                    val p = (done.toFloat() / total).coerceIn(0f, 1f)
                                    if (p - lastReported >= 0.01f) { lastReported = p; _state.value = UpdateState.Downloading(info, p) }
                                }
                            }
                        }
                    }
                    if (!part.renameTo(target)) error("rename")
                } finally {
                    conn.disconnect()
                }
            }
        }
        result.exceptionOrNull()?.let {
            _state.value = UpdateState.Failed(info, it.message ?: it.javaClass.simpleName)
            return
        }
        _state.value = UpdateState.ReadyToInstall(info, target)
        install(context, target)
    }

    /** Android doit autoriser ReBoy à installer des applis (« sources inconnues »), une seule fois. */
    fun canInstall(context: Context) = context.packageManager.canRequestPackageInstalls()

    fun openInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    /** Ouvre l'installateur d'Android : « Mettre à jour cette application ? ». */
    fun install(context: Context, apk: File) {
        if (!canInstall(context)) {
            openInstallPermission(context)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
            .onFailure { _state.value = UpdateState.Failed((_state.value as? UpdateState.ReadyToInstall)?.info, it.message ?: "install") }
    }

    /** Lien de la page GitHub, si l'utilisateur préfère télécharger depuis le navigateur. */
    fun releasePageUrl() = "https://github.com/${BuildConfig.UPDATE_REPO}/releases/tag/${BuildConfig.UPDATE_TAG}"

    /** Ouvre une connexion en suivant les redirections à la main (le jeton ne suit pas la redirection). */
    private fun open(start: URL, accept: String): HttpURLConnection {
        var url = start
        repeat(6) {
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", "ReBoy/${BuildConfig.VERSION_NAME} (Android ${Build.VERSION.SDK_INT})")
                // Le jeton ne part que vers l'API GitHub, jamais vers le serveur de fichiers.
                if (BuildConfig.UPDATE_TOKEN.isNotEmpty() && url.host == "api.github.com") {
                    setRequestProperty("Authorization", "Bearer ${BuildConfig.UPDATE_TOKEN}")
                }
            }
            val code = conn.responseCode
            val location = conn.getHeaderField("Location")
            if (code !in 300..399 || location == null) return conn
            conn.disconnect()
            url = URL(url, location)
        }
        error("redirections")
    }
}
