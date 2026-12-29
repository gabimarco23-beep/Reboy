package com.reboy.ui.game

import android.content.Context
import android.media.AudioAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.reboy.data.VibrationStrength

/**
 * Petit choc sous le doigt quand on appuie sur une touche de la manette tactile.
 * Passe par le vibreur lui-même : le retour tactile de la vue est à peine sensible, et muet
 * quand le joueur a coupé les vibrations du clavier dans Android.
 */
class PadHaptics(context: Context, private val strength: VibrationStrength?) {
    private val vibrator = if (strength == null) null else context.getSystemService(Vibrator::class.java)?.takeIf { it.hasVibrator() }

    /** Une touche s'enfonce, ou la croix change de direction. */
    fun press() {
        val effect = when (strength) {
            null -> return
            VibrationStrength.LIGHT -> VibrationEffect.EFFECT_TICK
            VibrationStrength.MEDIUM -> VibrationEffect.EFFECT_CLICK
            VibrationStrength.STRONG -> VibrationEffect.EFFECT_HEAVY_CLICK
        }
        @Suppress("DEPRECATION") // VibrationAttributes n'existe qu'à partir d'Android 13
        runCatching { vibrator?.vibrate(VibrationEffect.createPredefined(effect), GAME) }
    }

    private companion object {
        val GAME: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME).build()
    }
}

@Composable
fun rememberPadHaptics(enabled: Boolean, strength: VibrationStrength): PadHaptics {
    val context = LocalContext.current
    return remember(context, enabled, strength) { PadHaptics(context, strength.takeIf { enabled }) }
}
