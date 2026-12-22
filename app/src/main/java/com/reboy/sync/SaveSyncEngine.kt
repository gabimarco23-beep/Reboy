package com.reboy.sync

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** La même sauvegarde a avancé des deux côtés : seul le joueur peut choisir. */
data class SaveConflict(
    /** « gba/Jeu - Profil.sav » */
    val path: String,
    val phoneHash: String,
    val pcHash: String,
    val phoneDate: Long,
    val pcDate: Long,
) {
    val name: String get() = path.substringAfter('/').removeSuffix(".sav")
    val key: String get() = "$path $phoneHash $pcHash"
}

class SyncResult(
    val fromPc: List<String>,
    val toPc: List<String>,
    val conflicts: List<SaveConflict>,
    /** Sauvegardes qui attendent la fin d'une partie, d'un côté ou de l'autre. */
    val waiting: List<String>,
)

/**
 * Compare les sauvegardes du téléphone et du PC, et copie dans un sens ou dans l'autre.
 *
 * [known] retient, pour chaque sauvegarde, la version que les deux appareils avaient en commun la
 * dernière fois. Si un seul côté a changé depuis, il gagne ; si les deux ont changé, c'est un conflit.
 * Une sauvegarde n'est jamais supprimée, et celle qui est remplacée est toujours gardée à part.
 */
class SaveSyncEngine(private val root: () -> File, private val known: MutableMap<String, String>) {

    private class Local(val file: File, val hash: String, val date: Long, val blank: Boolean)

    private enum class Action { NOTHING, SAME, TO_PC, FROM_PC, ASK }

    /** Verrou commun aux écritures et au lancement des jeux : voir [Hold]. */
    private val files = Any()
    private val running = mutableSetOf<String>()
    private val hashes = HashMap<String, Triple<Long, Long, Local>>()

    /** Tant qu'une partie est ouverte, sa sauvegarde n'est pas remplacée sur le téléphone. */
    inner class Hold {
        private var path: String? = null
        private var closed = false

        fun open(save: String) = synchronized(files) {
            if (!closed) {
                path?.let(running::remove)
                path = save
                running += save
            }
        }

        fun close() = synchronized(files) {
            closed = true
            path?.let(running::remove)
            path = null
        }
    }

    val isPlaying: Boolean get() = synchronized(files) { running.isNotEmpty() }

    /** Compare tout et copie ce qui peut l'être sans question. */
    fun run(channel: SyncChannel): SyncResult {
        val answer = channel.ask(JSONObject().put("op", "list"))
        val list = answer.head.getJSONArray("files")
        val pc = (0 until list.length()).map(list::getJSONObject).filter { valid(it.getString("path")) }.associateBy { it.getString("path") }
        val phone = local()
        val fromPc = mutableListOf<String>()
        val toPc = mutableListOf<String>()
        val conflicts = mutableListOf<SaveConflict>()
        val waiting = mutableListOf<String>()
        for (path in (phone.keys + pc.keys).sorted()) {
            val here = phone[path]
            val there = pc[path]
            val hereHash = here?.hash.orEmpty()
            val thereHash = there?.getString("hash").orEmpty()
            when (decide(here?.takeIf { !it.blank }?.hash, there?.takeIf { !it.optBoolean("blank") }?.getString("hash"), known[path])) {
                Action.NOTHING -> Unit
                Action.SAME -> known[path] = hereHash
                Action.TO_PC -> if (push(channel, path, here!!, thereHash, aside = null)) toPc += path else waiting += path
                Action.FROM_PC -> if (pull(channel, path, thereHash, hereHash, aside = null)) fromPc += path else waiting += path
                Action.ASK -> conflicts += SaveConflict(path, hereHash, thereHash, here!!.date, there!!.optLong("mtime"))
            }
        }
        return SyncResult(fromPc, toPc, conflicts, waiting)
    }

    /**
     * Applique le choix du joueur ; l'autre version part dans le dossier « conflits » de l'appareil où elle était.
     * Renvoie false si une des deux a encore changé entre-temps : il faut comparer à nouveau.
     */
    fun resolve(channel: SyncChannel, conflict: SaveConflict, keepPhone: Boolean, date: String): Boolean =
        if (keepPhone) {
            val here = local()[conflict.path]
            here != null && here.hash == conflict.phoneHash && push(channel, conflict.path, here, conflict.pcHash, date)
        } else {
            pull(channel, conflict.path, conflict.pcHash, conflict.phoneHash, date)
        }

    private fun decide(here: String?, there: String?, last: String?): Action = when {
        here == null && there == null -> Action.NOTHING
        here == there -> Action.SAME
        here == null -> Action.FROM_PC
        there == null -> Action.TO_PC
        there == last -> Action.TO_PC
        here == last -> Action.FROM_PC
        else -> Action.ASK
    }

    private fun push(channel: SyncChannel, path: String, here: Local, thereHash: String, aside: String?): Boolean {
        val data = here.file.readBytes()
        // Réécrite depuis la comparaison (partie en cours) : ce sera pour le prochain passage
        if (sha256(data).hex() != here.hash) return false
        val ask = JSONObject().put("op", "put").put("path", path).put("hash", here.hash).put("base", thereHash).put("mtime", here.date)
        if (aside != null) ask.put("aside", aside)
        when (val e = channel.ask(ask, data).error) {
            null -> known[path] = here.hash
            "busy", "changed" -> return false
            else -> error("PC : $e")
        }
        return true
    }

    private fun pull(channel: SyncChannel, path: String, thereHash: String, hereHash: String, aside: String?): Boolean {
        if (synchronized(files) { path in running }) return false
        val answer = channel.ask(JSONObject().put("op", "get").put("path", path))
        answer.error?.let { error("PC : $it") }
        if (sha256(answer.body).hex() != thereHash) return false
        val target = File(root(), "saves/$path")
        synchronized(files) {
            if (path in running) return false
            val old = if (target.isFile) target.readBytes() else ByteArray(0)
            if ((if (old.isEmpty()) "" else sha256(old).hex()) != hereHash) return false
            if (!blank(old)) write(if (aside == null) File(target.path + ".bak") else asideFile(path, aside), old)
            write(target, answer.body)
            target.setLastModified(answer.head.optLong("mtime"))
            hashes.remove(path)
        }
        known[path] = thereHash
        return true
    }

    private fun asideFile(path: String, date: String): File {
        val dir = File(root(), "conflits/${path.substringBefore('/')}")
        val stem = path.substringAfter('/').removeSuffix(".sav")
        return generateSequence(1) { it + 1 }
            .map { File(dir, if (it == 1) "$stem (téléphone, $date).sav" else "$stem (téléphone, $date, $it).sav") }
            .first { !it.exists() }
    }

    /** Écrit à côté puis remplace : une coupure ne laisse jamais une sauvegarde à moitié écrite. */
    private fun write(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.path + ".sync.tmp")
        FileOutputStream(tmp).use { it.write(data); it.fd.sync() }
        if (!tmp.renameTo(target)) {
            tmp.delete()
            error("écriture impossible : ${target.name}")
        }
    }

    private fun local(): Map<String, Local> {
        val out = HashMap<String, Local>()
        for (console in CONSOLES) {
            for (f in File(root(), "saves/$console").listFiles().orEmpty()) {
                val path = "$console/${f.name}"
                val size = f.length()
                if (!valid(path) || !f.isFile || size == 0L || size > MAX_SIZE) continue
                val date = f.lastModified()
                val cached = hashes[path]?.takeIf { it.first == date && it.second == size && it.third.file == f }?.third
                out[path] = cached ?: f.readBytes().let { Local(f, sha256(it).hex(), date, blank(it)) }.also { hashes[path] = Triple(date, size, it) }
            }
        }
        return out
    }

    companion object {
        val CONSOLES = listOf("gba", "gbc", "nds")
        private const val MAX_SIZE = 16L * 1024 * 1024

        /** Mêmes règles que le PC : aucun nom ne peut sortir du dossier des sauvegardes. */
        fun valid(path: String): Boolean {
            val console = path.substringBefore('/', "")
            val name = path.substringAfter('/')
            val stem = name.removeSuffix(".sav")
            return console in CONSOLES && stem != name && stem.isNotEmpty() && !stem.startsWith('.') &&
                stem.codePointCount(0, stem.length) <= 120 && name.none { it.isISOControl() || it in "\\/:*?\"<>|" }
        }

        /** Cartouche encore vierge (que des 0 ou que des FF) : elle ne remplace jamais une vraie sauvegarde. */
        fun blank(d: ByteArray): Boolean =
            d.isEmpty() || ((d[0] == 0.toByte() || d[0] == 0xFF.toByte()) && d.all { it == d[0] })
    }
}
