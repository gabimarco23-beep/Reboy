package com.reboy

import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import com.reboy.input.InputHub
import com.reboy.ui.navigation.ReBoyNavHost
import com.reboy.ui.theme.ReBoyTheme

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ReBoyTheme {
                ReBoyNavHost()
            }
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
