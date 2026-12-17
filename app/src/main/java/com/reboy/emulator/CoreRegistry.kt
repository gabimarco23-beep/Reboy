package com.reboy.emulator

import com.reboy.core.Platform

/**
 * Annuaire des moteurs. Tant qu'un vrai moteur n'est pas enregistré pour une console,
 * ReBoy utilise [TestPatternCore] pour que toute l'appli reste utilisable.
 *
 * Plus tard, dans ReBoyApp.onCreate :
 *   CoreRegistry.register(Platform.GBA) { MgbaCore() }
 *   CoreRegistry.register(Platform.GBC) { SameBoyCore() }
 *   CoreRegistry.register(Platform.NDS) { MelonDsCore() }
 */
object CoreRegistry {
    private val factories = mutableMapOf<Platform, () -> EmulatorCore>()

    fun register(platform: Platform, factory: () -> EmulatorCore) {
        factories[platform] = factory
    }

    fun isRealEngineAvailable(platform: Platform) = factories.containsKey(platform)

    fun create(platform: Platform): EmulatorCore = factories[platform]?.invoke() ?: TestPatternCore(platform)
}
