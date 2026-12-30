package com.reboy.emulator

import android.content.Context
import android.net.Uri
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.BiosChoice
import com.reboy.data.EffectiveSettings
import java.io.File

/** Fiche d'identité d'un moteur. */
data class CoreInfo(
    val name: String,
    val version: String,
    val license: String,
    /** true tant que c'est le moteur de test et pas le vrai moteur. */
    val isPlaceholder: Boolean,
)

/** Image produite par la console, en pixels ARGB. Pour la NDS / 3DS : écran du haut puis écran du bas. */
class FrameBuffer(width: Int, height: Int) {
    @Volatile var width: Int = width
        private set
    @Volatile var height: Int = height
        private set
    @Volatile var pixels: IntArray = IntArray(width * height)
        private set

    fun resize(newWidth: Int, newHeight: Int) {
        if (newWidth == width && newHeight == height) return
        width = newWidth
        height = newHeight
        pixels = IntArray(newWidth * newHeight)
    }
}

/** Ce qu'il faut pour démarrer un jeu. */
data class LaunchRequest(
    val rom: Uri,
    val bios: BiosChoice,
    /** Fichier de sauvegarde du jeu pour le profil actif (« Nom du jeu - Profil.sav » ou `sdmc/.../main` en 3DS). */
    val saveFile: File,
    /** Dossier de sauvegarde passé au cœur libretro (ex. `saves/3ds` pour qu'Azahar place `Azahar/sdmc/`). */
    val saveDirOverride: File? = null,
    /** Réglages lus avant le chargement (utile pour les options exigeant un redémarrage du cœur, ex. 3DS). */
    val settings: EffectiveSettings? = null,
)

/**
 * Contrat commun à tous les moteurs. Les écrans de ReBoy ne parlent qu'à cette interface :
 * brancher mGBA, SameBoy ou melonDS revient à écrire une classe qui l'implémente
 * (généralement via JNI vers le code C/C++ du moteur), puis à l'enregistrer dans [CoreRegistry].
 */
interface EmulatorCore {
    val platform: Platform
    val info: CoreInfo

    /** Charge le jeu. Appelé une seule fois, avant toute autre méthode. */
    fun load(context: Context, request: LaunchRequest): Result<Unit>

    /** Applique les réglages (image, son, touches…) ; peut être appelé en pleine partie. */
    fun applySettings(settings: EffectiveSettings)

    /** Images par seconde de la console (connu après [load]). */
    val fps: Double get() = 60.0

    /** Avance d'une image (1/60 s) et écrit le résultat dans [frame]. */
    fun runFrame(frame: FrameBuffer)

    /** Comme [runFrame], sans recopier l'image (avance rapide : images jamais affichées). */
    fun runFrameNoCopy(frame: FrameBuffer) = runFrame(frame)

    /** Vrai si l'image peut aller à l'écran sans passer par la mémoire du processeur (3DS, N64). */
    val canRunDirect: Boolean get() = false

    /** Avance d'une image, envoyée droit à l'écran. Vrai s'il y a une nouvelle image à montrer. */
    fun runFrameDirect(): Boolean = false

    /** Relit dans [frame] la dernière image envoyée par [runFrameDirect] (captures). */
    fun readDirect(frame: FrameBuffer): Boolean = false

    /** Son produit depuis le dernier appel (stéréo 16 bits, 48 kHz), ou null si aucun. */
    fun drainAudio(): ShortArray? = null

    fun setButton(button: EmuButton, pressed: Boolean)

    /** Stick de la N64 / Circle Pad 3DS : composantes normalisées entre -1 et 1. */
    fun setAnalog(x: Float, y: Float) {}

    /** Stick C de la New 3DS, boutons C de la N64 ; mêmes valeurs. */
    fun setRightStick(x: Float, y: Float) {}

    /** Vrai si le jeu a lu un capteur de mouvement depuis le dernier appel. */
    fun takeMotionUse(): Boolean = false

    /** Accélération en g, repère du joueur face à l'écran (x+ droite, y+ haut, z+ vers lui). */
    fun setAccelerometer(x: Float, y: Float, z: Float) {}

    /** Vitesse de rotation en radians par seconde, dans le même repère. */
    fun setGyroscope(x: Float, y: Float, z: Float) {}

    /** Écran tactile de la NDS, en pixels de l'écran du bas (256 × 192). */
    fun touch(x: Int, y: Int, pressed: Boolean) {}

    /** Touche clavier libretro (utilisée par RPG Maker / mkxp-z pour la saisie de texte). */
    fun sendKey(retroKey: Int, unicode: Int, down: Boolean) {}

    /** Saisit une chaîne de texte dans le cœur (ex. nom de personnage RPG Maker). */
    fun typeText(text: String) {}

    fun saveState(file: File): Boolean
    fun loadState(file: File): Boolean

    /** Écrit la sauvegarde du jeu (SRAM) sur le disque. */
    fun flushSave()

    fun reset()

    /** Libère tout. Plus aucun appel après celui-ci. */
    fun release()
}
