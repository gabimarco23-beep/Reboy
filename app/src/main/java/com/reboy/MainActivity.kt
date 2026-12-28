package com.reboy

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.reboy.update.UpdateManager
import com.reboy.update.UpdateWorker
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.reboy.input.InputHub
import com.reboy.remote.ReBoyCast
import com.reboy.ui.cast.CastControllerScreen
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.reboy.ui.navigation.ReBoyNavHost
import com.reboy.ui.pad.PadModeScreen
import com.reboy.ui.theme.ReBoyTheme

class MainActivity : AppCompatActivity() {

    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleUpdateIntent(intent)
        // Android 13+ : autorisation des notifications (pour être prévenu des mises à jour)
        if (Build.VERSION.SDK_INT >= 33 && savedInstanceState == null &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            ReBoyTheme {
                // Diffusion sur le PC : l'appli s'affiche là-bas, le téléphone devient la manette
                val casting by ReBoyCast.active.collectAsState()
                if (casting) CastControllerScreen() else ReBoyNavHost()
                // Mode ReboyRemote : manette de ReBoy PC, par-dessus l'interface qu'on retrouve en sortant
                val padMode by (application as ReBoyApp).pad.active.collectAsState()
                if (padMode) PadModeScreen()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleUpdateIntent(intent)
    }

    /** Ouverte depuis la notification « Mise à jour disponible » : affiche la fenêtre de mise à jour. */
    private fun handleUpdateIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(UpdateWorker.EXTRA_OPEN_UPDATE, false) == true) {
            intent.removeExtra(UpdateWorker.EXTRA_OPEN_UPDATE)
            UpdateManager.showPrompt()
        }
    }

    override fun onDestroy() {
        if (isFinishing) ReBoyCast.stop()
        super.onDestroy()
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (!ReBoyCast.active.value) InputHub.motion?.let { if (it(event)) return true }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Pendant la diffusion, une manette branchée au téléphone pilote l'interface affichée sur le PC
        if (ReBoyCast.active.value && event.keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
            event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && event.keyCode != KeyEvent.KEYCODE_VOLUME_MUTE
        ) {
            return ReBoyCast.dispatchKey(event)
        }
        InputHub.interceptor?.let { if (it(event)) return true }
        InputHub.shortcuts?.let { if (it(event)) return true }

        // Navigation à la manette : A = valider, B = retour.
        val translated = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BACK
            else -> null
        }
        if (translated != null) {
            return super.dispatchKeyEvent(
                KeyEvent(
                    event.downTime, event.eventTime, event.action, translated, event.repeatCount,
                    event.metaState, event.deviceId, event.scanCode, event.flags, event.source,
                ),
            )
        }
        return super.dispatchKeyEvent(event)
    }
}
