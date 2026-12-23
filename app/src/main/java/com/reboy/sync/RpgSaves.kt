package com.reboy.sync

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction

/**
 * Sauvegardes d'un jeu RPG Maker vues comme un seul fichier, pour les partager avec le PC.
 *
 * Le jeu en écrit plusieurs dans `saves/rpgm/« Jeu - Profil »/mkxp-z/Saves/<titre>/`. Mises bout à bout dans
 * un ordre fixe, elles ont la même empreinte sur les deux appareils. Format : voir docs/sync-protocol.md.
 * Même code sur le PC : `reboy-pc/src/rpgsave.rs`.
 */
object RpgSaves {
    private val MAGIC = "RBRP1".toByteArray()
    private const val DEPTH = 4
    private val EXTENSIONS = listOf("rxdata", "rvdata", "rvdata2")

    /** Même ordre que le PC : celui des octets UTF-8, qui n'est pas toujours celui des caractères Java. */
    private val byBytes = Comparator<String> { a, b ->
        val x = a.toByteArray()
        val y = b.toByteArray()
        val i = (0 until minOf(x.size, y.size)).firstOrNull { x[it] != y[it] }
        if (i == null) x.size - y.size else (x[i].toInt() and 0xFF) - (y[i].toInt() and 0xFF)
    }

    /** Sauvegardes du jeu dont [dir] est le dossier « Jeu - Profil », par leur chemin « Titre-/Game.rxdata ». */
    fun files(dir: File): Map<String, File> {
        val out = sortedMapOf<String, File>(byBytes)
        fun walk(folder: File, start: String) {
            for (f in folder.listFiles().orEmpty()) {
                val name = start + f.name
                if (f.isDirectory) {
                    if (name.split('/').size < DEPTH) walk(f, "$name/")
                } else if (valid(name)) {
                    out[name] = f
                }
            }
        }
        walk(base(dir), "")
        return out
    }

    fun pack(files: Map<String, File>): ByteArray = join(files.mapValues { it.value.readBytes() })

    /**
     * Met les sauvegardes de [data] à la place de celles de [dir], avec [write]. Les anciennes vont dans [aside],
     * sinon à côté en « .bak ».
     */
    fun unpack(dir: File, data: ByteArray, aside: File?, date: Long, write: (File, ByteArray) -> Unit) {
        val new = split(data) ?: error("sauvegarde RPG Maker abîmée")
        val old = files(dir)
        if (aside != null) old.forEach { (name, f) -> write(File(aside, name), f.readBytes()) }
        for ((name, content) in new) {
            val target = File(base(dir), name)
            if (target.isFile) {
                val before = target.readBytes()
                if (before.contentEquals(content)) continue
                if (aside == null) write(File(target.path + ".bak"), before)
            }
            write(target, content)
            target.setLastModified(date)
        }
        val kept = new.keys.map { it.lowercase() }.toSet()
        for ((name, f) in old) {
            if (name.lowercase() !in kept && !f.renameTo(File(f.path + ".bak"))) error("écriture impossible : $name")
        }
    }

    private fun base(dir: File) = File(dir, "mkxp-z/Saves")

    /** Aucun nom ne peut sortir du dossier des sauvegardes, ni être refusé par Windows. */
    fun valid(name: String): Boolean {
        val parts = name.split('/')
        return parts.size in 2..DEPTH && name.toByteArray().size <= 1000 &&
            parts.last().substringAfterLast('.', "").lowercase() in EXTENSIONS &&
            parts.all { p ->
                p.isNotEmpty() && !p.startsWith('.') && !p.endsWith('.') && !p.endsWith(' ') && p.none { it.isISOControl() || it in "\\:*?\"<>|" }
            }
    }

    private fun join(files: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC)
        for ((name, data) in files) {
            val n = name.toByteArray()
            out.write(ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(n.size.toShort()).array())
            out.write(n)
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
            out.write(data)
        }
        return out.toByteArray()
    }

    /** `null` si [data] est abîmé, ou n'est pas écrit exactement comme le ferait [join]. */
    fun split(data: ByteArray): Map<String, ByteArray>? = runCatching {
        val input = DataInputStream(ByteArrayInputStream(data))
        fun take(n: Int): ByteArray {
            require(n in 0..input.available())
            return ByteArray(n).also(input::readFully)
        }
        require(take(MAGIC.size).contentEquals(MAGIC))
        val files = sortedMapOf<String, ByteArray>(byBytes)
        val seen = HashSet<String>()
        while (input.available() > 0) {
            val size = ByteBuffer.wrap(take(2)).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
            val name = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(take(size))).toString()
            // Windows ne distingue pas les majuscules : deux noms trop proches s'écraseraient
            require(valid(name) && seen.add(name.lowercase()))
            files[name] = take(ByteBuffer.wrap(take(4)).order(ByteOrder.LITTLE_ENDIAN).int)
        }
        files.takeIf { it.isNotEmpty() && join(it).contentEquals(data) }
    }.getOrNull()
}
