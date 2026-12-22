package com.reboy

import android.app.Application
import com.reboy.data.BiosManager
import com.reboy.data.CoverFetcher
import com.reboy.data.LibraryRepository
import com.reboy.data.SaveManager
import com.reboy.data.SettingsRepository
import com.reboy.emulator.CoreRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.reboy.pad.PadMode
import com.reboy.sync.SyncManager
import com.reboy.update.UpdateManager
import com.reboy.update.UpdateWorker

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
    lateinit var sync: SyncManager
        private set
    lateinit var pad: PadMode
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsRepository(this)
        library = LibraryRepository(this, appScope)
        saves = SaveManager(this)
        appScope.launch(Dispatchers.IO) {
            // Si l'accès aux fichiers a été donné, tout ce qui reste dans le dossier privé part dans « ReBoy »
            saves.migrateToPublic()
            saves.ensureFolders()
        }
        sync = SyncManager(this, saves, appScope)
        pad = PadMode(this, sync)
        bios = BiosManager(this)
        CoverFetcher(this, library, appScope).start()

        // Vrais moteurs : mGBA (GBA), SameBoy (GBC), melonDS (NDS), s'ils sont dans l'APK
        CoreRegistry.init(this)

        // Mises à jour : vérification au démarrage, puis en arrière-plan toutes les 6 h
        UpdateWorker.schedule(this)
        if (UpdateManager.isAutoCheck(this)) appScope.launch { UpdateManager.check(this@ReBoyApp) }
    }
}
