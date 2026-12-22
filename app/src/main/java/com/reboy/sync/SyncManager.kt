package com.reboy.sync

import android.app.Activity
import android.app.Application
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import com.reboy.R
import com.reboy.data.SaveManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Où en est la synchronisation avec le PC. */
data class SyncStatus(
    /** Nom du PC associé ; null = aucun. */
    val pc: String? = null,
    val phase: Phase = Phase.WAITING,
    /** Dernière synchronisation réussie depuis le lancement de l'appli (0 = aucune). */
    val lastSync: Long = 0,
    /** Sauvegardes en attente de la fin d'une partie. */
    val waiting: Int = 0,
) {
    enum class Phase { WAITING, SYNCING, OK, PC_NOT_FOUND, PC_FORGOT_US, FAILED }
}

/**
 * Sauvegardes partagées avec ReBoy PC sur le réseau local : à l'ouverture de l'appli, avant et après
 * chaque partie, puis régulièrement tant que l'appli est affichée. Voir docs/sync-protocol.md.
 */
class SyncManager(private val app: Application, private val saves: SaveManager, private val scope: CoroutineScope) {
    /** Hors des copies de sauvegarde d'Android : la clé d'association ne doit pas quitter ce téléphone. */
    private val storeFile = File(app.noBackupFilesDir, "sync.json")
    private val known = ConcurrentHashMap<String, String>()
    private val engine = SaveSyncEngine({ saves.root }, known)
    private val turn = Mutex()
    private var phoneId = SyncProtocol.randomBytes(16).hex()

    @Volatile private var pc: PairedPc? = null

    private val _status = MutableStateFlow(SyncStatus())
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _conflicts = MutableStateFlow<List<SaveConflict>>(emptyList())
    val conflicts: StateFlow<List<SaveConflict>> = _conflicts.asStateFlow()

    /** Conflits que le joueur a remis à plus tard. */
    private val _later = MutableStateFlow<Set<String>>(emptySet())
    val later: StateFlow<Set<String>> = _later.asStateFlow()

    /** Sauvegarde du jeu en train de s'ouvrir, qui attend peut-être une réponse du joueur. */
    private val _launching = MutableStateFlow<String?>(null)
    val launching: StateFlow<String?> = _launching.asStateFlow()

    private val visible = MutableStateFlow(false)

    init {
        load()
        _status.value = SyncStatus(pc = pc?.name)
        watchVisibility()
        scope.launch {
            visible.collectLatest { shown ->
                while (shown) {
                    // Pendant une partie, rien ne tourne en plus : la synchro se fait à la pause et à la fin
                    if (pc != null && !engine.isPlaying) sync()
                    delay(if (_status.value.phase == SyncStatus.Phase.OK) 20_000 else 60_000)
                }
            }
        }
    }

    // ---------- Association ----------

    suspend fun search(): List<FoundPc> = withContext(Dispatchers.IO) { runCatching { SyncProtocol.discover() }.getOrDefault(emptyList()) }

    enum class PairResult { OK, WRONG_CODE, NOT_PAIRING, NOT_FOUND }

    suspend fun pair(host: String, port: Int, code: String): PairResult {
        val result = turn.withLock {
            withContext(Dispatchers.IO) {
                try {
                    val paired = SyncProtocol.pair(host, port, phoneId, phoneName(), code)
                    // Un autre PC : ce qu'on savait du précédent ne vaut plus rien
                    if (paired.id != pc?.id) known.clear()
                    pc = paired
                    store()
                    _conflicts.value = emptyList()
                    _later.value = emptySet()
                    _status.value = SyncStatus(pc = paired.name)
                    PairResult.OK
                } catch (e: SyncRefused) {
                    if (e.status == SyncProtocol.WRONG_CODE) PairResult.WRONG_CODE else PairResult.NOT_PAIRING
                } catch (e: Exception) {
                    Log.w(TAG, "Association : $e")
                    PairResult.NOT_FOUND
                }
            }
        }
        if (result == PairResult.OK) syncSoon()
        return result
    }

    suspend fun forget() = turn.withLock {
        pc = null
        known.clear()
        _conflicts.value = emptyList()
        _status.value = SyncStatus()
        withContext(Dispatchers.IO) { store() }
    }

    // ---------- Synchronisation ----------

    fun syncSoon() {
        if (pc != null) scope.launch { sync() }
    }

    suspend fun sync() = turn.withLock {
        if (pc == null) return@withLock
        _status.update { it.copy(phase = SyncStatus.Phase.SYNCING) }
        withContext(Dispatchers.IO) {
            attempt {
                val r = connect().use(engine::run)
                _conflicts.value = r.conflicts
                _status.update { it.copy(phase = SyncStatus.Phase.OK, lastSync = System.currentTimeMillis(), waiting = r.waiting.size) }
                announce(r.fromPc)
            }
            store()
        }
    }

    /** Applique le choix du joueur. Renvoie false si le PC ne répond pas. */
    suspend fun resolve(conflict: SaveConflict, keepPhone: Boolean): Boolean {
        val done = turn.withLock {
            withContext(Dispatchers.IO) {
                val date = SimpleDateFormat("yyyy-MM-dd HH'h'mm", Locale.ROOT).format(Date())
                attempt {
                    if (connect().use { engine.resolve(it, conflict, keepPhone, date) }) {
                        _conflicts.update { l -> l.filterNot { it.path == conflict.path } }
                    }
                }.also { store() }
            }
        }
        if (done) sync() // la suite éventuelle, ou un nouveau conflit si une des deux a encore bougé
        return done
    }

    fun postpone(conflict: SaveConflict) = _later.update { it + conflict.key }

    // ---------- Parties ----------

    fun newHold() = engine.Hold()

    /**
     * Avant d'ouvrir un jeu : récupère la dernière version de sa sauvegarde, et attend la réponse du
     * joueur si elle a avancé des deux côtés. Un PC éteint ne retarde presque pas le lancement.
     */
    suspend fun beforeLaunch(hold: SaveSyncEngine.Hold, save: File) {
        val path = "${save.parentFile?.name}/${save.name}"
        if (!SaveSyncEngine.valid(path)) return
        if (pc != null) {
            // Trop lent : le jeu s'ouvre, et la synchro qui continue ne touchera pas à sa sauvegarde
            withTimeoutOrNull(4_000) { scope.async { sync() }.await() }
            if (_conflicts.value.any { it.path == path }) {
                _later.update { l -> l.filterNot { it.startsWith("$path ") }.toSet() }
                _launching.value = path
                try {
                    combine(_conflicts, _later) { c, l -> c.none { it.path == path && it.key !in l } }.first { it }
                } finally {
                    _launching.value = null
                }
            }
        }
        hold.open(path)
    }

    // ---------- Détails ----------

    private fun connect(): SyncChannel = reach { pc, timeout -> SyncProtocol.connect(pc, phoneId, timeout) }

    /** Liaison du mode ReboyRemote. Bloquant. */
    fun connectPad(): SecureLink = reach { pc, timeout -> SyncProtocol.connectPad(pc, phoneId, timeout) }

    private fun <T> reach(open: (PairedPc, Int) -> T): T {
        val target = pc ?: error("aucun PC")
        return try {
            open(target, 800)
        } catch (e: SyncRefused) {
            throw e
        } catch (e: java.io.IOException) {
            // Le PC a peut-être changé d'adresse
            val found = SyncProtocol.discover(wanted = target.id).firstOrNull { it.id == target.id } ?: throw e
            val moved = target.copy(name = found.name, host = found.host, port = found.port)
            pc = moved
            open(moved, 2_000)
        }
    }

    private inline fun attempt(block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Synchronisation : $e")
        val phase = when {
            e is SyncRefused && e.status == SyncProtocol.UNKNOWN_DEVICE -> SyncStatus.Phase.PC_FORGOT_US
            e is java.net.SocketException || e is java.net.SocketTimeoutException -> SyncStatus.Phase.PC_NOT_FOUND
            else -> SyncStatus.Phase.FAILED
        }
        _status.update { it.copy(phase = phase) }
        false
    }

    private suspend fun announce(fromPc: List<String>) {
        if (fromPc.isEmpty() || !visible.value) return
        val names = fromPc.map { it.substringAfter('/').removeSuffix(".sav") }
        withContext(Dispatchers.Main) {
            val text = if (names.size == 1) app.getString(R.string.sync_received_one, names[0]) else app.getString(R.string.sync_received_many, names.size)
            Toast.makeText(app, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun phoneName(): String {
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar(Char::uppercase)
        return if (Build.MODEL.orEmpty().startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
    }

    private fun load() {
        runCatching {
            if (!storeFile.isFile) return
            val o = JSONObject(storeFile.readText())
            phoneId = o.getString("phone")
            o.optJSONObject("known")?.let { k -> k.keys().forEach { known[it] = k.getString(it) } }
            pc = o.optJSONObject("pc")?.let { PairedPc(it.getString("id"), it.getString("name"), it.getString("key"), it.getString("host"), it.getInt("port")) }
        }.onFailure { Log.w(TAG, "Association illisible : $it") }
    }

    private fun store() {
        val o = JSONObject().put("phone", phoneId).put("known", JSONObject(known.toMap()))
        pc?.let { o.put("pc", JSONObject().put("id", it.id).put("name", it.name).put("key", it.key).put("host", it.host).put("port", it.port)) }
        runCatching {
            val tmp = File(storeFile.path + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(storeFile)
        }.onFailure { Log.w(TAG, "Association non enregistrée : $it") }
    }

    private fun watchVisibility() {
        var started = 0
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { started++; visible.value = true }
            override fun onActivityStopped(activity: Activity) { started--; visible.value = started > 0 }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
    }

    private companion object {
        const val TAG = "ReBoySync"
    }
}
