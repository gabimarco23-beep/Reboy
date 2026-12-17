package com.reboy.ui.reboy

import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.reboy.core.Profile
import com.reboy.input.InputHub
import com.reboy.ui.components.ProfileAvatar
import kotlinx.coroutines.delay
import java.util.Date

private data class DeviceStatus(val time: String, val battery: Int, val charging: Boolean, val gamepad: Boolean)

/** Heure, batterie, manette, profil : en haut à droite du mode ReBoy. */
@Composable
fun StatusCluster(profile: Profile, modifier: Modifier = Modifier, compact: Boolean = false) {
    val context = LocalContext.current
    val status by produceState(DeviceStatus("", 100, false, false)) {
        while (true) {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            value = DeviceStatus(
                time = DateFormat.getTimeFormat(context).format(Date()),
                battery = if (level >= 0) level * 100 / scale else 100,
                charging = plugged,
                gamepad = InputHub.isGamepadConnected(context),
            )
            delay(15_000)
        }
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (status.gamepad) {
            Icon(Icons.Filled.SportsEsports, contentDescription = null, tint = Color.White)
            Spacer(Modifier.width(if (compact) 8.dp else 14.dp))
        }
        Icon(if (status.charging) Icons.Filled.BatteryChargingFull else Icons.Filled.BatteryFull, contentDescription = null, tint = Color.White)
        Text("${status.battery}%", color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(if (compact) 8.dp else 14.dp))
        Text(status.time, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
        Spacer(Modifier.width(if (compact) 8.dp else 14.dp))
        ProfileAvatar(profile.avatar, size = 30.dp, photo = profile.photo)
        if (!compact) {
            Spacer(Modifier.width(8.dp))
            Text(
                profile.name, color = Color.White, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 140.dp),
            )
        }
    }
}
