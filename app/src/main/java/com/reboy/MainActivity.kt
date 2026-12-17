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
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.reboy.input.InputHub
import com.reboy.ui.navigation.ReBoyNavHost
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
                ReBoyNavHost()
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

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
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
