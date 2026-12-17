package com.reboy

import android.app.Application
import com.reboy.data.BiosManager
import com.reboy.data.CoverFetcher
import com.reboy.data.LibraryRepository
import com.reboy.data.SaveManager
import com.reboy.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/** Point de départ de l'appli : crée les services partagés par tous les écrans. */
class ReBoyApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    lateinit var settings: SettingsRepository
        private set
    lateinit var library: LibraryRepository
        private set
    lateinit var saves: SaveManager
        private set
    lateinit var bios: BiosManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this)
        library = LibraryRepository(this, appScope)
        saves = SaveManager(this)
        bios = BiosManager(this)
        CoverFetcher(this, library, appScope).start()

        // Les vrais moteurs seront branchés ici, par exemple :
        // CoreRegistry.register(Platform.GBA) { MgbaCore() }
        // CoreRegistry.register(Platform.GBC) { SameBoyCore() }
        // CoreRegistry.register(Platform.NDS) { MelonDsCore() }
    }
}
