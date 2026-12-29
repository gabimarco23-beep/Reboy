// Le vrai code de l'appli Android contre le vrai programme du PC. Lancé par scripts/sync-test.sh.
import com.reboy.sync.PairedPc
import com.reboy.sync.SaveSyncEngine
import com.reboy.sync.SyncProtocol
import com.reboy.sync.SyncRefused
import com.reboy.sync.SyncResult
import java.io.File
import java.net.Socket

const val HOST = "127.0.0.1"
const val CODE = "012345"
const val PHONE_ID = "00112233445566778899aabbccddeeff"
const val EMERALD = "gba/Pokémon - Émeraude - Joueur 1.sav"

fun check(what: String, ok: Boolean) {
    println("${if (ok) "✓" else "✗"} $what")
    if (!ok) kotlin.system.exitProcess(1)
}

fun refused(block: () -> Unit): Int = try { block(); 0 } catch (e: SyncRefused) { e.status }

fun main(args: Array<String>) {
    val pcRoot = File(args[0])
    val phoneRoot = File(args[1])
    fun pc(p: String) = File(pcRoot, "saves/$p").apply { parentFile.mkdirs() }
    fun phone(p: String) = File(phoneRoot, "saves/$p").apply { parentFile.mkdirs() }
    fun pair(code: String) = SyncProtocol.pair(HOST, SyncProtocol.PORT, PHONE_ID, "Téléphone de test", code)

    // ---- Association ----
    val stranger = PairedPc("", "", "00".repeat(32), HOST, SyncProtocol.PORT)
    check("un téléphone inconnu est refusé", refused { SyncProtocol.connect(stranger, PHONE_ID) } == SyncProtocol.UNKNOWN_DEVICE)
    check("un mauvais code est refusé", refused { pair("999999") } == SyncProtocol.WRONG_CODE)
    val paired = pair(CODE)
    check("le bon code associe le téléphone", paired.key.length == 64 && paired.name.isNotEmpty())
    check("le code ne sert qu'une fois", refused { pair(CODE) } == SyncProtocol.NOT_PAIRING)
    check("une mauvaise clé ne lit rien", runCatching {
        SyncProtocol.connect(paired.copy(key = "11".repeat(32)), PHONE_ID).use { it.ask(org.json.JSONObject().put("op", "list")) }
    }.isFailure)
    Socket(HOST, SyncProtocol.PORT).use { it.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()) }
    val found = SyncProtocol.discover(wanted = paired.id)
    check("le PC se trouve tout seul sur le réseau", found.any { it.id == paired.id && it.port == SyncProtocol.PORT })

    // ---- Synchronisation ----
    val known = mutableMapOf<String, String>()
    val engine = SaveSyncEngine({ phoneRoot }, known)
    fun sync(): SyncResult = SyncProtocol.connect(paired, PHONE_ID).use(engine::run)

    val big = ByteArray(8 * 1024 * 1024) { (it * 31).toByte() }
    phone(EMERALD).writeBytes("partie 1".toByteArray())
    phone(EMERALD).setLastModified(1_700_000_000_000)
    phone("nds/Grosse - Joueur 1.sav").writeBytes(big)
    pc("gbc/Tetris - Joueur 1.sav").writeBytes("record".toByteArray())
    phone("gba/ne pas copier.txt").writeText("x")
    var r = sync()
    check("premier passage : deux envois, une réception", r.toPc.size == 2 && r.fromPc == listOf("gbc/Tetris - Joueur 1.sav") && r.conflicts.isEmpty())
    check("contenus identiques", pc(EMERALD).readText() == "partie 1" && pc("nds/Grosse - Joueur 1.sav").readBytes().contentEquals(big) && phone("gbc/Tetris - Joueur 1.sav").readText() == "record")
    check("la date de la sauvegarde est gardée", pc(EMERALD).lastModified() == 1_700_000_000_000)
    r = sync()
    check("deuxième passage : rien à faire", r.toPc.isEmpty() && r.fromPc.isEmpty() && r.waiting.isEmpty())

    phone("n64/Zelda - Joueur 1.sav").writeText("temple")
    pc("n64/Mario - Joueur 1.sav").writeText("étoiles")
    r = sync()
    check("N64 : dans les deux sens", r.toPc.size == 1 && r.fromPc.size == 1 && pc("n64/Zelda - Joueur 1.sav").readText() == "temple" && phone("n64/Mario - Joueur 1.sav").readText() == "étoiles")

    phone(EMERALD).writeText("partie 2")
    sync()
    check("avancée sur le téléphone, reprise sur le PC", pc(EMERALD).readText() == "partie 2" && pc("$EMERALD.bak").readText() == "partie 1")
    pc(EMERALD).writeText("partie 3")
    sync()
    check("avancée sur le PC, reprise sur le téléphone", phone(EMERALD).readText() == "partie 3" && phone("$EMERALD.bak").readText() == "partie 2")

    // ---- Parties ouvertes ----
    val open = File(pcRoot, "jeu-ouvert")
    open.writeText(pc(EMERALD).path)
    Thread.sleep(200)
    phone(EMERALD).writeText("partie 4")
    r = sync()
    check("jeu ouvert sur le PC : sa sauvegarde n'est pas touchée", r.waiting == listOf(EMERALD) && pc(EMERALD).readText() == "partie 3")
    open.delete()
    Thread.sleep(200)
    sync()
    check("jeu fermé sur le PC : la sauvegarde arrive", pc(EMERALD).readText() == "partie 4")

    val hold = engine.Hold()
    hold.open(EMERALD)
    pc(EMERALD).writeText("partie 5")
    r = sync()
    check("jeu ouvert sur le téléphone : sa sauvegarde n'est pas touchée", r.waiting == listOf(EMERALD) && phone(EMERALD).readText() == "partie 4")
    hold.close()
    hold.open(EMERALD)
    check("une partie fermée ne bloque plus rien", !engine.isPlaying)
    sync()
    check("jeu fermé sur le téléphone : la sauvegarde arrive", phone(EMERALD).readText() == "partie 5")

    // ---- Conflits ----
    phone(EMERALD).writeText("téléphone")
    pc(EMERALD).writeText("ordinateur")
    r = sync()
    check("avancée des deux côtés : on demande, sans rien toucher", r.conflicts.size == 1 && phone(EMERALD).readText() == "téléphone" && pc(EMERALD).readText() == "ordinateur")
    fun resolve(keepPhone: Boolean) = SyncProtocol.connect(paired, PHONE_ID).use { engine.resolve(it, r.conflicts[0], keepPhone, "2026-12-22 15h04") }
    check("garder le téléphone", resolve(true) && pc(EMERALD).readText() == "téléphone")
    check("la version du PC est mise de côté", File(pcRoot, "conflits/gba/Pokémon - Émeraude - Joueur 1 (PC, 2026-12-22 15h04).sav").readText() == "ordinateur")
    phone(EMERALD).writeText("téléphone 2")
    pc(EMERALD).writeText("ordinateur 2")
    r = sync()
    check("garder le PC", resolve(false) && phone(EMERALD).readText() == "ordinateur 2")
    check("la version du téléphone est mise de côté", File(phoneRoot, "conflits/gba/Pokémon - Émeraude - Joueur 1 (téléphone, 2026-12-22 15h04).sav").readText() == "téléphone 2")
    check("un choix périmé est refusé", !resolve(true) && !resolve(false) && pc(EMERALD).readText() == "ordinateur 2")
    check("plus rien à faire", sync().let { it.conflicts.isEmpty() && it.toPc.isEmpty() && it.fromPc.isEmpty() })

    // ---- Rien ne se perd ----
    phone(EMERALD).writeBytes(ByteArray(64) { 0xFF.toByte() })
    sync()
    check("une cartouche vierge n'écrase pas une vraie sauvegarde", phone(EMERALD).readText() == "ordinateur 2" && pc(EMERALD).readText() == "ordinateur 2")
    phone(EMERALD).delete()
    sync()
    check("une sauvegarde effacée d'un côté revient de l'autre", phone(EMERALD).readText() == "ordinateur 2")
    known.clear()
    check("téléphone réassocié : pas de fausse alerte", sync().conflicts.isEmpty())

    // ---- RPG Maker : un dossier de sauvegardes par jeu ----
    val game = "rpgm/Pokémon Z V2.12 - Français - Joueur 1"
    fun rpg(root: (String) -> File, name: String = "Game.rxdata") = root("$game/mkxp-z/Saves/Pokmon Z-e1a/$name").apply { parentFile.mkdirs() }
    rpg(::phone).writeText("arène 1")
    rpg(::phone, "Été.rxdata").writeText("a")
    rpg(::phone, "Zone.rxdata").writeText("b")
    for (f in listOf("Game", "Été", "Zone")) rpg(::phone, "$f.rxdata").setLastModified(1_700_000_000_000)
    rpg(::phone, "reboy_scripts.bin").writeText("cache")
    r = sync()
    check("RPG Maker : la partie arrive sur le PC", r.toPc == listOf("$game.sav") && rpg(::pc).readText() == "arène 1" && rpg(::pc, "Été.rxdata").readText() == "a")
    check("RPG Maker : seulement les sauvegardes", !rpg(::pc, "reboy_scripts.bin").exists() && rpg(::pc).lastModified() == 1_700_000_000_000)
    check("RPG Maker : rien à refaire", sync().let { it.toPc.isEmpty() && it.fromPc.isEmpty() && it.conflicts.isEmpty() })
    rpg(::pc).writeText("arène 2")
    rpg(::pc, "Zone.rxdata").delete()
    sync()
    check("RPG Maker : avancée sur le PC, reprise sur le téléphone", rpg(::phone).readText() == "arène 2" && rpg(::phone, "Game.rxdata.bak").readText() == "arène 1")
    check("RPG Maker : un fichier disparu est gardé à part", !rpg(::phone, "Zone.rxdata").exists() && rpg(::phone, "Zone.rxdata.bak").readText() == "b")
    open.writeText(pc("$game.sav").path)
    Thread.sleep(200)
    rpg(::phone).writeText("arène 3")
    check("RPG Maker : jeu ouvert sur le PC, rien n'est touché", sync().waiting == listOf("$game.sav") && rpg(::pc).readText() == "arène 2")
    open.delete()
    Thread.sleep(200)
    rpg(::pc).writeText("arène 3 bis")
    r = sync()
    check("RPG Maker : avancée des deux côtés, on demande", r.conflicts.map { it.path } == listOf("$game.sav") && rpg(::pc).readText() == "arène 3 bis")
    check("RPG Maker : garder le PC", resolve(false) && rpg(::phone).readText() == "arène 3 bis")
    check("RPG Maker : la partie du téléphone est mise de côté", File(phoneRoot, "conflits/$game (téléphone, 2026-12-22 15h04)/Pokmon Z-e1a/Game.rxdata").readText() == "arène 3")
    rpg(::phone).writeText("arène 4")
    rpg(::pc).writeText("arène 5")
    r = sync()
    check("RPG Maker : garder le téléphone", resolve(true) && rpg(::pc).readText() == "arène 4")
    check("RPG Maker : la partie du PC est mise de côté", File(pcRoot, "conflits/$game (PC, 2026-12-22 15h04)/Pokmon Z-e1a/Game.rxdata").readText() == "arène 5")
    check("RPG Maker : plus rien à faire", sync().let { it.conflicts.isEmpty() && it.toPc.isEmpty() && it.fromPc.isEmpty() })
    val leftovers = (phoneRoot.walk() + pcRoot.walk()).filter { it.name.endsWith(".tmp") }.toList()
    check("aucun fichier temporaire oublié", leftovers.isEmpty())
    println("Tout est bon.")
}
