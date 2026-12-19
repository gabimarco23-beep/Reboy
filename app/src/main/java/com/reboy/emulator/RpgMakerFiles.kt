package com.reboy.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import com.reboy.core.Platform
import com.reboy.util.shortHash
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Fan games RPG Maker (Pokémon Essentials…) : un jeu contient souvent plus de 20 000 petits fichiers.
 * Sur Android, l'analyse dossier par dossier de PhysFS (« Loading path cache... ») peut prendre
 * 3 à 4 minutes à chaque lancement.
 *
 * On emballe donc le jeu UNE SEULE FOIS dans une archive .mkxpz non compressée (mode STORE, sans
 * perte de vitesse CPU) rangée dans le stockage interne rapide de l'appli (files/rpgmaker/).
 * mkxp-z lit alors l'index du ZIP directement en mémoire : le démarrage passe de ~3 min 30 à ~15 s,
 * tout en gardant la compatibilité majuscules/minuscules et sans toucher aux fichiers d'origine.
 */
internal object RpgMakerFiles {
    private const val TAG = "ReBoyRpgm"
    private const val LARGE_FILE_BYTES = 8L * 1024L * 1024L
    private const val CHUNK_SIZE = 64
    private const val IO_THREADS = 8

    /** Avancement de la préparation en cours (octets traités, octets au total), ou null si inactive. */
    val progress = MutableStateFlow<Pair<Long, Long>?>(null)

    private class SourceEntry(
        val relPath: String,
        val size: Long,
        val open: () -> InputStream?,
    )

    private class PreparedEntry(
        val source: SourceEntry,
        val bytes: ByteArray?,
        val crc: Long,
        val size: Long,
    )

    /** Prépare (une seule fois) l'archive .mkxpz de [folder] et renvoie son chemin à donner à mkxp-z. */
    fun prepare(context: Context, folder: Uri): File = synchronized(this) {
        prepareLocked(context, folder)
    }

    private fun shouldSkip(name: String): Boolean {
        val lower = name.lowercase()
        return lower.endsWith(".exe") ||
            lower.endsWith(".dll") ||
            lower.endsWith(".lnk") ||
            lower.endsWith(".part") ||
            lower == "desktop.ini"
    }

    private fun prepareLocked(context: Context, folder: Uri): File {
        val hash = folder.toString().shortHash()
        // Nettoyage d'une éventuelle ancienne copie décompressée (avant passage en .mkxpz)
        context.getExternalFilesDir("rpgmaker")?.let { oldBase ->
            val oldDir = File(oldBase, hash)
            if (oldDir.isDirectory) runCatching { oldDir.deleteRecursively() }
        }

        val base = File(context.filesDir, "rpgmaker").apply { mkdirs() }
        val pack = File(base, "$hash.mkxpz")
        val marker = File(base, "$hash.mkxpz.ok")
        val tmp = File(base, "$hash.mkxpz.part")

        if (marker.isFile && pack.isFile && pack.length() > 0L && marker.readText().endsWith(CACHE_VERSION)) {
            return pack
        }

        val start = System.currentTimeMillis()
        try {
            val entries = mutableListOf<SourceEntry>()
            if (folder.scheme == "file") {
                val root = folder.path?.let(::File)?.takeIf { it.isDirectory }
                    ?: error("dossier du jeu illisible")
                collectFiles(root, "", entries)
            } else {
                collectTree(context, folder, DocumentsContract.getDocumentId(folder), "", entries)
            }

            if (entries.none { it.relPath.equals(Platform.RPGM_MARKER, ignoreCase = true) }) {
                error("Game.ini introuvable dans ce dossier")
            }

            // Injecte le pont Input.gets pour le clavier virtuel (mkxp-z libretro renvoie "" par défaut)
            val patchedEntries = injectTextInputBridge(entries)
            packStoredArchive(patchedEntries, tmp)
            if (!tmp.renameTo(pack)) {
                pack.delete()
                check(tmp.renameTo(pack)) { "création de l'archive impossible" }
            }
            marker.writeText("$folder|$CACHE_VERSION")
            Log.i(TAG, "Archive .mkxpz prête : ${entries.size} fichiers (${pack.length() / (1024 * 1024)} Mo) en ${(System.currentTimeMillis() - start) / 1000} s")
            return pack
        } catch (t: Throwable) {
            tmp.delete()
            marker.delete()
            throw t
        } finally {
            progress.value = null
        }
    }

    private fun collectFiles(dir: File, prefix: String, out: MutableList<SourceEntry>) {
        val children = dir.listFiles() ?: return
        children.sortBy { it.name }
        for (child in children) {
            val name = child.name
            val rel = if (prefix.isEmpty()) name else "$prefix/$name"
            if (child.isDirectory) {
                collectFiles(child, rel, out)
            } else if (child.isFile && !shouldSkip(name)) {
                out += SourceEntry(rel, child.length()) { child.inputStream() }
            }
        }
    }

    private fun collectTree(
        context: Context,
        treeUri: Uri,
        docId: String,
        prefix: String,
        out: MutableList<SourceEntry>,
    ) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val dirs = mutableListOf<Pair<String, String>>()
        val cursor = context.contentResolver.query(children, columns, null, null, null)
            ?: error("dossier du jeu illisible")
        cursor.use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0) ?: continue
                val name = c.getString(1)?.replace('/', '_') ?: continue
                val rel = if (prefix.isEmpty()) name else "$prefix/$name"
                if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                    dirs += id to rel
                } else if (!shouldSkip(name)) {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id)
                    val size = if (c.isNull(3)) -1L else c.getLong(3)
                    out += SourceEntry(rel, size) { context.contentResolver.openInputStream(uri) }
                }
            }
        }
        dirs.forEach { (id, rel) -> collectTree(context, treeUri, id, rel, out) }
    }

    /**
     * Emballe tous les fichiers en mode STORED (zéro compression, zéro coût CPU à la lecture).
     * Les lectures et calculs CRC32 tournent en parallèle par lots bornés pour garder la RAM basse,
     * puis le fil principal écrit séquentiellement l'unique fichier .mkxpz.
     */
    private fun packStoredArchive(entries: List<SourceEntry>, outFile: File) {
        val total = entries.sumOf { it.size.coerceAtLeast(0L) }
        val done = AtomicLong(0L)
        progress.value = 0L to total

        val pool = Executors.newFixedThreadPool(IO_THREADS)
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(outFile), 1 shl 20)).use { zip ->
                zip.setLevel(Deflater.NO_COMPRESSION)
                val streamBuf = ByteArray(1 shl 17)
                for (chunk in entries.chunked(CHUNK_SIZE)) {
                    val prepared = pool.invokeAll(
                        chunk.map { entry ->
                            Callable { readAndChecksum(entry) }
                        },
                    ).map { it.get() }

                    for (item in prepared) {
                        val ze = ZipEntry(item.source.relPath).apply {
                            method = ZipEntry.STORED
                            size = item.size
                            compressedSize = item.size
                            crc = item.crc
                        }
                        zip.putNextEntry(ze)
                        if (item.bytes != null) {
                            zip.write(item.bytes)
                        } else {
                            item.source.open()?.use { input ->
                                while (true) {
                                    val n = input.read(streamBuf)
                                    if (n <= 0) break
                                    zip.write(streamBuf, 0, n)
                                }
                            } ?: error("fichier illisible : ${item.source.relPath}")
                        }
                        zip.closeEntry()
                        progress.value = done.addAndGet(item.size) to total
                    }
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun readAndChecksum(entry: SourceEntry): PreparedEntry {
        val crc = CRC32()
        if (entry.size in 0L..LARGE_FILE_BYTES) {
            val bytes = entry.open()?.use { it.readBytes() }
                ?: error("fichier illisible : ${entry.relPath}")
            crc.update(bytes)
            return PreparedEntry(entry, bytes, crc.value, bytes.size.toLong())
        }
        val buf = ByteArray(1 shl 17)
        var size = 0L
        entry.open()?.use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
                size += n
            }
        } ?: error("fichier illisible : ${entry.relPath}")
        return PreparedEntry(entry, null, crc.value, size)
    }

    /**
     * Injecte `reboy_text_input.rb` et le déclare dans `mkxp.json` (`preloadScript`) :
     * mkxp-z libretro laisse `Input.gets` vide (`return ""`) alors que `Input.raw_key_states`
     * reçoit bien toutes les touches de notre clavier virtuel via `RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK`.
     */
    private fun injectTextInputBridge(entries: List<SourceEntry>): List<SourceEntry> {
        val out = entries.toMutableList()
        val mkxpIdx = out.indexOfFirst { it.relPath.equals("mkxp.json", ignoreCase = true) }
        val patchedJson: ByteArray = if (mkxpIdx >= 0) {
            val orig = out[mkxpIdx].open()?.use { it.readBytes() }?.toString(Charsets.UTF_8) ?: "{}"
            patchMkxpJsonPreload(orig, TEXT_INPUT_SCRIPT).toByteArray(Charsets.UTF_8)
        } else {
            "{\n    \"preloadScript\": [\"$TEXT_INPUT_SCRIPT\"]\n}\n".toByteArray(Charsets.UTF_8)
        }
        if (mkxpIdx >= 0) {
            out[mkxpIdx] = SourceEntry(out[mkxpIdx].relPath, patchedJson.size.toLong()) { patchedJson.inputStream() }
        } else {
            out += SourceEntry("mkxp.json", patchedJson.size.toLong()) { patchedJson.inputStream() }
        }
        val scriptBytes = TEXT_INPUT_RUBY.toByteArray(Charsets.UTF_8)
        out.removeAll { it.relPath.equals(TEXT_INPUT_SCRIPT, ignoreCase = true) }
        out += SourceEntry(TEXT_INPUT_SCRIPT, scriptBytes.size.toLong()) { scriptBytes.inputStream() }
        return out
    }

    private fun patchMkxpJsonPreload(json: String, scriptName: String): String {
        if (json.contains(scriptName)) return json
        // Si une clé preloadScript non commentée existe déjà, on y ajoute notre script
        val activeRegex = Regex("""(?m)^([ \t]*)"preloadScript"\s*:\s*\[""")
        val m = activeRegex.find(json)
        if (m != null) {
            return json.replaceRange(m.range, "${m.value}\"$scriptName\", ")
        }
        // Sinon on l'insère juste après l'accolade ouvrante
        val brace = json.indexOf('{')
        if (brace >= 0) {
            return json.substring(0, brace + 1) + "\n    \"preloadScript\": [\"$scriptName\"]," + json.substring(brace + 1)
        }
        return "{\n    \"preloadScript\": [\"$scriptName\"]\n}\n"
    }

    private const val CACHE_VERSION = "v3"
    private const val TEXT_INPUT_SCRIPT = "reboy_text_input.rb"
    private val TEXT_INPUT_RUBY = """
        # ReBoy: implements Input.gets / Input.text_input and Symbol *ex? lookup on mkxp-z libretro (RGSS1/2/3)
        module Input
          @__reboy_text_mode = false
          @__reboy_prev_keys = {}
          REBOY_SCANCODE_MAP = {
            4 => ['a', 'A'], 5 => ['b', 'B'], 6 => ['c', 'C'], 7 => ['d', 'D'],
            8 => ['e', 'E'], 9 => ['f', 'F'], 10 => ['g', 'G'], 11 => ['h', 'H'],
            12 => ['i', 'I'], 13 => ['j', 'J'], 14 => ['k', 'K'], 15 => ['l', 'L'],
            16 => ['m', 'M'], 17 => ['n', 'N'], 18 => ['o', 'O'], 19 => ['p', 'P'],
            20 => ['q', 'Q'], 21 => ['r', 'R'], 22 => ['s', 'S'], 23 => ['t', 'T'],
            24 => ['u', 'U'], 25 => ['v', 'V'], 26 => ['w', 'W'], 27 => ['x', 'X'],
            28 => ['y', 'Y'], 29 => ['z', 'Z'],
            30 => ['1', '!'], 31 => ['2', '@'], 32 => ['3', '#'], 33 => ['4', '$'],
            34 => ['5', '%'], 35 => ['6', '^'], 36 => ['7', '&'], 37 => ['8', '*'],
            38 => ['9', '('], 39 => ['0', ')'],
            44 => [' ', ' '], 45 => ['-', '_'], 52 => ["'", '"'],
            54 => [',', '<'], 55 => ['.', '>']
          }.freeze

          # Touches clavier que mkxp-z alias par défaut sur les boutons manette (évite que A/B/X/L/R tapent des lettres)
          REBOY_JOYPAD_ALIAS_SCANCODES = {
            4 => :X,
            7 => :Z,
            20 => :L,
            22 => :Y,
            26 => :R,
            27 => :B,
            29 => :C,
            44 => :C
          }.freeze

          # Correspondance Symbol -> scancode SDL (mkxp-z libretro ignore les Symbols en RGSS1 / RPG Maker XP)
          REBOY_SYM_TO_SCANCODE = {
            A: 4, B: 5, C: 6, D: 7, E: 8, F: 9, G: 10, H: 11, I: 12, J: 13,
            K: 14, L: 15, M: 16, N: 17, O: 18, P: 19, Q: 20, R: 21, S: 22, T: 23,
            U: 24, V: 25, W: 26, X: 27, Y: 28, Z: 29,
            NUM_1: 30, NUM_2: 31, NUM_3: 32, NUM_4: 33, NUM_5: 34,
            NUM_6: 35, NUM_7: 36, NUM_8: 37, NUM_9: 38, NUM_0: 39,
            RETURN: 40, ENTER: 40,
            ESCAPE: 41, ESC: 41,
            BACKSPACE: 42,
            TAB: 43,
            SPACE: 44,
            MINUS: 45, EQUALS: 46,
            F1: 58, F2: 59, F3: 60, F4: 61, F5: 62, F6: 63,
            F7: 64, F8: 65, F9: 66, F10: 67, F11: 68, F12: 69,
            HOME: 74, PAGEUP: 75, DELETE: 76, END: 77, PAGEDOWN: 78,
            RIGHT: 79, LEFT: 80, DOWN: 81, UP: 82,
            KP_DIVIDE: 84, KP_MULTIPLY: 85, KP_MINUS: 86, KP_PLUS: 87, KP_ENTER: 88,
            LCTRL: 224, LSHIFT: 225, LALT: 226,
            RCTRL: 228, RSHIFT: 229, RALT: 230
          }.freeze

          class << self
            alias_method :__reboy_orig_pressex?, :pressex? unless method_defined?(:__reboy_orig_pressex?)
            alias_method :__reboy_orig_triggerex?, :triggerex? unless method_defined?(:__reboy_orig_triggerex?)
            alias_method :__reboy_orig_repeatex?, :repeatex? unless method_defined?(:__reboy_orig_repeatex?)
            alias_method :__reboy_orig_releaseex?, :releaseex? unless method_defined?(:__reboy_orig_releaseex?)

            def __reboy_resolve_code(code)
              if code.is_a?(Symbol)
                REBOY_SYM_TO_SCANCODE[code] || REBOY_SYM_TO_SCANCODE[code.to_s.upcase.to_sym] || code
              else
                code
              end
            end

            def pressex?(code)
              __reboy_orig_pressex?(__reboy_resolve_code(code))
            end

            def triggerex?(code)
              __reboy_orig_triggerex?(__reboy_resolve_code(code))
            end

            def repeatex?(code)
              __reboy_orig_repeatex?(__reboy_resolve_code(code))
            end

            def releaseex?(code)
              __reboy_orig_releaseex?(__reboy_resolve_code(code))
            end

            def text_input
              @__reboy_text_mode ? true : false
            end

            def text_input=(val)
              @__reboy_text_mode = val ? true : false
              @__reboy_prev_keys = {}
            end

            def __reboy_key_down?(sc)
              __reboy_orig_pressex?(sc)
            rescue StandardError
              false
            end

            def __reboy_alias_button_down?(sc)
              btn_sym = REBOY_JOYPAD_ALIAS_SCANCODES[sc]
              return false unless btn_sym && const_defined?(btn_sym)
              press?(const_get(btn_sym))
            rescue StandardError
              false
            end

            def gets
              return "" unless @__reboy_text_mode
              @__reboy_prev_keys ||= {}
              shift = __reboy_key_down?(225) || __reboy_key_down?(229)
              out = +""
              REBOY_SCANCODE_MAP.each do |sc, pair|
                down = __reboy_key_down?(sc) && !__reboy_alias_button_down?(sc)
                was_down = @__reboy_prev_keys[sc]
                if down && !was_down
                  out << (shift ? pair[1] : pair[0])
                end
                @__reboy_prev_keys[sc] = down
              end
              out
            end
          end
        end
    """.trimIndent() + "\n"
}
