package com.reboy.ui.splash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.reboy.data.GeneralSettings
import com.reboy.ui.components.ReBoyLogo
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.PixelTitle
import kotlinx.coroutines.delay

/** Écran de démarrage : logo R puis nom ReBoy, environ 1,5 seconde. */
@Composable
fun SplashScreen(onFinished: (GeneralSettings) -> Unit) {
    val app = rememberApp()
    val logo = remember { Animatable(0.6f) }
    val text = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        logo.animateTo(1f, tween(600, easing = FastOutSlowInEasing))
        text.animateTo(1f, tween(400))
        delay(500)
        onFinished(app.settings.currentGeneral())
    }

    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            ReBoyLogo(size = 96.dp, modifier = Modifier.scale(logo.value).alpha(logo.value))
            Spacer(Modifier.height(20.dp))
            Text("REBOY", style = PixelTitle.copy(fontSize = 32.sp), color = Color.White, modifier = Modifier.alpha(text.value))
        }
    }
}
