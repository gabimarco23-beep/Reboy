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

    private class Local(val file: File, val hash: String, val date: Long, val blank: Boolean, val read: () -> ByteArray)

    private enum class Action { NOTHING, SAME, TO_PC, FROM_PC, ASK }

    /** Verrou commun aux écritures et au lancement des jeux : voir [Hold]. */
    private val files = Any()
    private val running = mutableSetOf<String>()
    private val hashes = HashMap<String, Pair<Any, Local>>()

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
        val phone = local(rpgMaker = answer.head.optBoolean("rpgm"), n64 = answer.head.optBoolean("n64"))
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
            val here = local(rpgMaker = true, n64 = true)[conflict.path]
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
        val data = here.read()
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
            val date = answer.head.optLong("mtime")
            if (path.startsWith("$RPGM/")) {
                val dir = File(target.path.removeSuffix(".sav"))
                val old = RpgSaves.files(dir)
                if ((if (old.isEmpty()) "" else sha256(RpgSaves.pack(old)).hex()) != hereHash) return false
                RpgSaves.unpack(dir, answer.body, aside?.let { asideFile(path, it) }, date, ::write)
            } else {
                val old = if (target.isFile) target.readBytes() else ByteArray(0)
                if ((if (old.isEmpty()) "" else sha256(old).hex()) != hereHash) return false
                if (!blank(old)) write(if (aside == null) File(target.path + ".bak") else asideFile(path, aside), old)
                write(target, answer.body)
                target.setLastModified(date)
            }
            hashes.remove(path)
        }
        known[path] = thereHash
        return true
    }

    /** Pour un jeu RPG Maker, c'est un dossier du même nom sans « .sav ». */
    private fun asideFile(path: String, date: String): File {
        val dir = File(root(), "conflits/${path.substringBefore('/')}")
        val stem = path.substringAfter('/').removeSuffix(".sav")
        val end = if (path.startsWith("$RPGM/")) "" else ".sav"
        return generateSequence(1) { it + 1 }
            .map { File(dir, if (it == 1) "$stem (téléphone, $date)$end" else "$stem (téléphone, $date, $it)$end") }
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

    /** [rpgMaker] et [n64] : seulement si le PC sait recevoir ces jeux. */
    private fun local(rpgMaker: Boolean, n64: Boolean): Map<String, Local> {
        val out = HashMap<String, Local>()
        /** Relit seulement ce qui a changé depuis la dernière fois, d'après [stamp]. */
        fun add(path: String, file: File, stamp: Any, date: Long, read: () -> ByteArray) {
            val cached = hashes[path]?.takeIf { it.first == stamp && it.second.file == file }?.second
            out[path] = cached ?: read().let { Local(file, sha256(it).hex(), date, blank(it), read) }.also { hashes[path] = stamp to it }
        }
        for (console in CONSOLES) {
            if (console == N64 && !n64) continue
            for (f in File(root(), "saves/$console").listFiles().orEmpty()) {
                val path = "$console/${f.name}"
                val size = f.length()
                if (!valid(path) || !f.isFile || size == 0L || size > MAX_SIZE) continue
                val date = f.lastModified()
                add(path, f, date to size, date, f::readBytes)
            }
        }
        if (!rpgMaker) return out
        for (dir in File(root(), "saves/$RPGM").listFiles().orEmpty()) {
            val path = "$RPGM/${dir.name}.sav"
            if (!valid(path) || !dir.isDirectory) continue
            val files = RpgSaves.files(dir)
            // Même limite que le PC, noms et tailles compris
            if (files.isEmpty() || files.entries.sumOf { it.value.length() + it.key.toByteArray().size + 6 } + 5 > MAX_SIZE) continue
            val stamp = files.map { (name, f) -> Triple(name, f.lastModified(), f.length()) }
            add(path, dir, stamp, files.values.maxOf { it.lastModified() }) { RpgSaves.pack(RpgSaves.files(dir)) }
        }
        return out
    }

    companion object {
        private const val N64 = "n64"
        val CONSOLES = listOf("gba", "gbc", "nds", N64)

        /** Un jeu RPG Maker est un dossier, partagé comme un seul fichier « rpgm/Jeu - Profil.sav » : voir [RpgSaves]. */
        const val RPGM = "rpgm"
        private const val MAX_SIZE = 16L * 1024 * 1024

        /** Mêmes règles que le PC : aucun nom ne peut sortir du dossier des sauvegardes. */
        fun valid(path: String): Boolean {
            val console = path.substringBefore('/', "")
            val name = path.substringAfter('/')
            val stem = name.removeSuffix(".sav")
            return (console in CONSOLES || console == RPGM) && stem != name && stem.isNotEmpty() && !stem.startsWith('.') &&
                stem.codePointCount(0, stem.length) <= 120 && name.none { it.isISOControl() || it in "\\/:*?\"<>|" }
        }

        /** Cartouche encore vierge (que des 0 ou que des FF) : elle ne remplace jamais une vraie sauvegarde. */
        fun blank(d: ByteArray): Boolean =
            d.isEmpty() || ((d[0] == 0.toByte() || d[0] == 0xFF.toByte()) && d.all { it == d[0] })
    }
}
