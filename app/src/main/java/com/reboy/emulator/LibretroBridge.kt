package com.reboy.emulator

/**
 * Passerelle JNI vers le frontal libretro écrit en C (app/src/main/cpp/reboy_libretro.c).
 * Un seul moteur à la fois : [LibretroCore] protège tous les appels par [lock].
 */
internal object LibretroBridge {
    val lock = Any()

    val available: Boolean = runCatching { System.loadLibrary("reboy_frontend") }.isSuccess

    /** Configure le pilote Vulkan (libadrenotools) avant [nativeInit]. */
    @JvmStatic external fun nativeSetGpuDriver(hookDir: String, driverDir: String, driverLib: String, preferVulkan: Boolean)

    /** Nom du GPU Vulkan actif (vide si OpenGL ES / logiciel). */
    @JvmStatic external fun nativeActiveGpu(): String

    /** Ouvre le cœur (.so) et l'initialise. Les dossiers « système » (BIOS) et « sauvegardes » sont donnés ici. */
    @JvmStatic external fun nativeInit(corePath: String, systemDir: String, saveDir: String): Boolean

    /** { nom, version, extensions, "1" si le cœur veut le chemin du fichier } */
    @JvmStatic external fun nativeSystemInfo(): Array<String>

    /** Options déclarées par le cœur : "clé\tdéfaut\tval1|val2|…" */
    @JvmStatic external fun nativeOptions(): Array<String>
    @JvmStatic external fun nativeSetOption(key: String, value: String)

    /** { images par seconde, fréquence du son, largeur, hauteur } ou null si le jeu est refusé. */
    @JvmStatic external fun nativeLoadGame(romPath: String): DoubleArray?
    @JvmStatic external fun nativeRunFrame(pixels: IntArray, width: Int, height: Int, copy: Boolean)

    // Affichage direct : l'image reste sur la carte graphique (voir reboy_direct.h)
    /** À donner avant [nativeInit]. */
    @JvmStatic external fun nativeSetDirect(on: Boolean)
    @JvmStatic external fun nativeDirectReady(): Boolean
    /** Largeur shl 32 or hauteur de la nouvelle image, 0 s'il n'y en a pas. */
    @JvmStatic external fun nativeRunDirect(): Long
    @JvmStatic external fun nativeDirectSize(): Long
    @JvmStatic external fun nativeDirectRead(pixels: IntArray): Boolean
    // Ces quatre-là s'appellent depuis le fil de l'écran, sans [lock]
    @JvmStatic external fun nativeShareBegin(): Boolean
    @JvmStatic external fun nativeShareEnd()
    @JvmStatic external fun nativeDirectAcquire(size: IntArray): Int
    @JvmStatic external fun nativeDirectDrawn()

    @JvmStatic external fun nativeDrainAudio(): ShortArray?
    @JvmStatic external fun nativeFps(): Double
    @JvmStatic external fun nativeSetButtons(mask: Int)
    @JvmStatic external fun nativeSetAnalog(x: Int, y: Int)
    @JvmStatic external fun nativeSetRightAnalog(x: Int, y: Int)
    @JvmStatic external fun nativeSetMotionAvailable(accelerometer: Boolean, gyroscope: Boolean)
    @JvmStatic external fun nativeSetAccelerometer(x: Float, y: Float, z: Float)
    @JvmStatic external fun nativeSetGyroscope(x: Float, y: Float, z: Float)

    /** Vrai si le jeu a lu un capteur de mouvement depuis le dernier appel. */
    @JvmStatic external fun nativeTakeMotionUse(): Boolean
    @JvmStatic external fun nativeSetTouch(x: Int, y: Int, pressed: Boolean)
    @JvmStatic external fun nativeSendKey(keycode: Int, unicode: Int, mods: Int, down: Boolean)
    @JvmStatic external fun nativeGetMemory(type: Int): ByteArray?
    @JvmStatic external fun nativeSetMemory(type: Int, data: ByteArray): Boolean
    @JvmStatic external fun nativeSerialize(): ByteArray?
    @JvmStatic external fun nativeUnserialize(data: ByteArray): Boolean
    @JvmStatic external fun nativeReset()
    @JvmStatic external fun nativeShutdown()

    const val MEMORY_SAVE_RAM = 0
}
