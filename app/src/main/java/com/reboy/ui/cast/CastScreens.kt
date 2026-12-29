package com.reboy.ui.cast

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CastConnected
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.foundation.Canvas
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.res.Configuration
import android.view.KeyEvent
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.GeneralSettings
import com.reboy.remote.CastGame
import com.reboy.remote.ReBoyCast
import com.reboy.remote.RemoteSession
import com.reboy.ui.components.findActivity
import com.reboy.ui.game.RemotePanel
import com.reboy.ui.game.VirtualGamepad
import com.reboy.ui.game.rememberPadHaptics
import com.reboy.ui.game.virtualPadBottomHeight
import com.reboy.ui.game.virtualPadTopHeight
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Paramètres > ReBoy sur le PC : choisir le PC où afficher toute l'interface. */
@Composable
fun CastSetupContent() {
    val app = rememberApp()
    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val scope = rememberCoroutineScope()
    val activity = LocalContext.current.findActivity() as? ComponentActivity
    RemotePanel(
        remote = ReBoyCast.session,
        general = general,
        isDualScreen = false,
        intro = stringResource(R.string.cast_intro),
        showTitle = false,
        scrollable = false,
        onConnect = { target ->
            // Depuis l'écran du PC il n'y a pas d'activité : la diffusion est déjà en route.
            if (activity != null) scope.launch { ReBoyCast.start(activity, target) }
        },
        onStop = { ReBoyCast.stop() },
    )
}

/**
 * Écran du téléphone pendant la diffusion : l'interface est sur le PC, le téléphone devient la manette.
 * Hors jeu : croix = se déplacer, A = valider, B = retour, Start / Select / L / R comme une manette.
 * En jeu : manette de la console ; pour la NDS, l'écran tactile du bas est ici.
 */
@Composable
fun CastControllerScreen() {
    val app = rememberApp()
    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val state by ReBoyCast.session.state.collectAsStateWithLifecycle()
    val game by ReBoyCast.game.collectAsStateWithLifecycle()
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    val platform = game?.platform ?: Platform.NDS
    val scope = rememberCoroutineScope()

    // Écran allumé et plein écran tant que le téléphone sert de manette
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Hors jeu, la croix gardée appuyée répète le déplacement (comme une vraie manette)
    val repeats = remember { mutableMapOf<EmuButton, Job>() }
    fun onButton(b: EmuButton, pressed: Boolean) {
        ReBoyCast.button(b, pressed)
        repeats.remove(b)?.cancel()
        if (pressed && game == null && b in DPAD) {
            repeats[b] = scope.launch {
                delay(400)
                var n = 1
                while (true) {
                    ReBoyCast.key(dpadCode(b), true, repeat = n++)
                    delay(110)
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        // Barre du haut : PC, délai, arrêter
        Row(
            Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(horizontal = 12.dp, vertical = 4.dp)
                .padding(top = if (EmuButton.L in platform.buttons && portrait) virtualPadTopHeight(platform, 100) else 0.dp)
                .widthIn(max = 520.dp).fillMaxWidth()
                .background(ReBoyColors.SurfaceHigh, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.CastConnected, null, tint = Color(0xFF4ADE80))
            Spacer(Modifier.width(10.dp))
            val connected = state as? RemoteSession.State.Connected
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.cast_on, connected?.pcName ?: "PC"),
                    color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                )
                if (connected != null && connected.rttMs >= 0) {
                    Text(stringResource(R.string.remote_delay, (connected.rttMs + 1) / 2), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            game?.let { g ->
                IconButton(onClick = g.openMenu) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
            }
            IconButton(onClick = { ReBoyCast.stop() }) { Icon(Icons.Filled.LinkOff, stringResource(R.string.cast_stop), tint = Color.White) }
        }

        // Milieu : écran tactile NDS en jeu, sinon le rappel des touches
        Box(
            Modifier.fillMaxSize().safeDrawingPadding()
                .padding(
                    top = 56.dp + if (portrait) virtualPadTopHeight(platform, 100) else 0.dp,
                    bottom = if (portrait) virtualPadBottomHeight(platform, 100) else 8.dp,
                    start = if (portrait) 8.dp else 200.dp,
                    end = if (portrait) 8.dp else 200.dp,
                ),
            contentAlignment = Alignment.Center,
        ) {
            val g = game
            if (g != null && g.platform.isDualScreen) {
                TouchScreenPad(g)
            } else {
                Text(
                    stringResource(if (g == null) R.string.cast_hint_menu else R.string.cast_hint_game),
                    color = ReBoyColors.Muted, textAlign = TextAlign.Center,
                )
            }
        }

        VirtualGamepad(
            platform = platform,
            opacity = 1f,
            sizePercent = 100,
            haptics = rememberPadHaptics(general.vibration, general.vibrationStrength),
            fastForward = false,
            onButton = ::onButton,
            onFastForward = { game?.toggleFastForward?.invoke() },
            onAnalog = { x, y -> game?.setAnalog?.invoke(x, y) },
            onRightStick = game?.setRightStick,
            portrait = portrait,
        )
    }
}

private val DPAD = setOf(EmuButton.UP, EmuButton.DOWN, EmuButton.LEFT, EmuButton.RIGHT)

private fun dpadCode(b: EmuButton) = when (b) {
    EmuButton.UP -> KeyEvent.KEYCODE_DPAD_UP
    EmuButton.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
    EmuButton.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
    else -> KeyEvent.KEYCODE_DPAD_RIGHT
}

/** Écran tactile de la NDS (256 × 192) ou de la 3DS (320 × 240) sur le téléphone : le grand écran reste sur le PC. */
@Composable
private fun TouchScreenPad(game: CastGame) {
    val srcW = game.platform.frameWidth
    val srcH = game.platform.frameHeight / 2
    val bottomW = if (game.platform == Platform.N3DS) 320 else srcW
    val bottomX = (srcW - bottomW) / 2
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(bottomW.toFloat() / srcH.toFloat())
            .background(Color(0xFF111111), RoundedCornerShape(8.dp))
            .border(1.dp, ReBoyColors.Line, RoundedCornerShape(8.dp))
            .pointerInput(game) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fun send(x: Float, y: Float, pressed: Boolean) {
                        val px = bottomX + (x / size.width * bottomW).toInt().coerceIn(0, bottomW - 1)
                        val py = srcH + (y / size.height * srcH).toInt().coerceIn(0, srcH - 1)
                        game.touch(px, py, pressed)
                    }
                    send(down.position.x, down.position.y, true)
                    do {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.pressed) send(change.position.x, change.position.y, true)
                    } while (change.pressed)
                    game.touch(0, 0, false)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        val pixels = game.bottomScreen
        if (pixels == null) {
            Text(stringResource(R.string.cast_touch_screen), color = ReBoyColors.Muted, textAlign = TextAlign.Center, modifier = Modifier.padding(12.dp))
        } else {
            // Écran du bas (NDS / 3DS), mis à jour à chaque image du téléphone
            val bitmap = remember(game.platform) { android.graphics.Bitmap.createBitmap(bottomW, srcH, android.graphics.Bitmap.Config.ARGB_8888) }
            val image = remember(bitmap) { bitmap.asImageBitmap() }
            var tick by remember { mutableLongStateOf(0L) }
            LaunchedEffect(game) {
                var last = -1L
                while (true) {
                    withFrameNanos { }
                    val v = game.bottomVersion.get()
                    if (v != last) {
                        last = v
                        synchronized(pixels) { bitmap.setPixels(pixels, bottomX, srcW, 0, 0, bottomW, srcH) }
                        tick = v
                    }
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                tick // redessine à chaque nouvelle image
                drawImage(
                    image,
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}
