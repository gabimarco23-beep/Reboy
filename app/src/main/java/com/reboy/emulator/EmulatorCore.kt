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

/** Image produite par la console, en pixels ARGB. Pour la NDS : écran du haut puis écran du bas. */
class FrameBuffer(val width: Int, val height: Int) {
    val pixels = IntArray(width * height)
}

/** Ce qu'il faut pour démarrer un jeu. */
data class LaunchRequest(
    val rom: Uri,
    val bios: BiosChoice,
    /** Fichier de sauvegarde du jeu pour le profil actif (« Nom du jeu - Profil.sav »). */
    val saveFile: File,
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

    /** Son produit depuis le dernier appel (stéréo 16 bits, 48 kHz), ou null si aucun. */
    fun drainAudio(): ShortArray? = null

    fun setButton(button: EmuButton, pressed: Boolean)

    /** Stick analogique / Circle Pad 3DS : composantes normalisées entre -1 et 1. */
    fun setAnalog(x: Float, y: Float) {}

    /** Écran tactile de la NDS, en pixels de l'écran du bas (256 × 192). */
    fun touch(x: Int, y: Int, pressed: Boolean) {}

    fun saveState(file: File): Boolean
    fun loadState(file: File): Boolean

    /** Écrit la sauvegarde du jeu (SRAM) sur le disque. */
    fun flushSave()

    fun reset()

    /** Libère tout. Plus aucun appel après celui-ci. */
    fun release()
}
