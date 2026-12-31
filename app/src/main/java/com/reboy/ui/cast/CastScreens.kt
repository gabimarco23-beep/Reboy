package com.reboy.ui.cast

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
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
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.filled.Edit
import android.view.KeyEvent
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.ConsoleSettings
import com.reboy.data.GeneralSettings
import com.reboy.data.PadPlacement
import com.reboy.remote.CastGame
import com.reboy.remote.ReBoyCast
import com.reboy.remote.RemoteSession
import com.reboy.ui.components.findActivity
import com.reboy.ui.game.RemotePanel
import com.reboy.ui.game.TypingOverlay
import com.reboy.ui.game.VirtualGamepad
import com.reboy.ui.game.fittingPadSize
import com.reboy.ui.game.rememberPadHaptics
import com.reboy.ui.game.touchPadHeight
import com.reboy.ui.game.virtualPadBottomHeight
import com.reboy.ui.game.virtualPadTopHeight
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    val consoleFlow = remember(platform) { app.settings.console(platform) }
    val console by consoleFlow.collectAsStateWithLifecycle(ConsoleSettings())
    // Disposition des touches en cours de modification ; null = on joue
    val editing by ReBoyCast.editingPad.collectAsStateWithLifecycle()
    var draft by remember(platform, editing) { mutableStateOf<Map<String, PadPlacement>?>(null) }
    BackHandler(enabled = editing) { ReBoyCast.editPad(false) }
    // Dans les menus du PC, et dans les jeux qui ont un clavier
    val canType = game == null || game?.typeText != null
    var keyboardAsked by remember { mutableStateOf(false) }
    val typing = keyboardAsked && canType && !editing
    val screen = LocalConfiguration.current
    val padSize = fittingPadSize(platform, console.padSize, screen.screenWidthDp, screen.screenHeightDp, portrait)
    // NDS et 3DS debout : l'écran tactile en pleine largeur, les touches dessous, comme sans le PC
    val stacked = portrait && game?.platform?.isDualScreen == true
    val padTop = if (portrait && !stacked) virtualPadTopHeight(platform, padSize) else 0.dp
    val padBottom = when {
        stacked -> touchPadHeight(platform, screen.screenWidthDp.dp, padSize)
        portrait -> virtualPadBottomHeight(platform, padSize)
        else -> 8.dp
    }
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
        // Barre du haut, la même que celle du mode ReboyRemote
        if (!editing) Row(
            Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(horizontal = 12.dp, vertical = 4.dp)
                .padding(top = padTop).widthIn(max = 380.dp).fillMaxWidth()
                .background(ReBoyColors.SurfaceHigh, RoundedCornerShape(50)).padding(start = 18.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val connected = state as? RemoteSession.State.Connected
            Box(Modifier.padding(end = 10.dp).size(9.dp).background(if (connected != null) Color(0xFF4ADE80) else Color(0xFFFBBF24), RoundedCornerShape(50)))
            Column(Modifier.weight(1f)) {
                Text(
                    connected?.pcName ?: "PC",
                    color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (connected != null && connected.rttMs >= 0) {
                    Text(stringResource(R.string.remote_delay, (connected.rttMs + 1) / 2), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            game?.let { g ->
                IconButton(onClick = g.openMenu) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
            }
            if (canType) IconButton(onClick = { keyboardAsked = !keyboardAsked }) { Icon(Icons.Filled.Keyboard, stringResource(R.string.rpgm_keyboard), tint = Color.White) }
            IconButton(onClick = { keyboardAsked = false; ReBoyCast.editPad(true) }) { Icon(Icons.Filled.Edit, stringResource(R.string.pad_customize), tint = Color.White) }
            IconButton(onClick = { ReBoyCast.stop() }) { Icon(Icons.Filled.Close, stringResource(R.string.cast_stop), tint = Color.White) }
        }

        // Milieu : écran tactile NDS en jeu, sinon le rappel des touches
        Box(
            Modifier.fillMaxSize().safeDrawingPadding()
                .padding(
                    top = 56.dp + padTop,
                    bottom = padBottom,
                    start = if (stacked) 0.dp else if (portrait) 8.dp else 200.dp,
                    end = if (stacked) 0.dp else if (portrait) 8.dp else 200.dp,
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

        if (!typing) VirtualGamepad(
            platform = platform,
            opacity = 1f,
            sizePercent = padSize,
            skin = console.padSkin,
            layout = draft ?: console.remotePadLayout,
            stacked = stacked,
            editing = editing,
            onLayoutChange = { draft = it },
            onEditDone = {
                val done = draft
                scope.launch {
                    if (done != null) app.settings.updateConsole(platform) { it.copy(remotePadLayout = done) }
                    ReBoyCast.editPad(false)
                }
            },
            haptics = rememberPadHaptics(general.vibration, general.vibrationStrength),
            fastForward = false,
            onButton = ::onButton,
            onFastForward = { game?.toggleFastForward?.invoke() },
            onAnalog = { x, y -> game?.setAnalog?.invoke(x, y) },
            onRightStick = game?.setRightStick,
            portrait = portrait,
        )

        if (typing) {
            TypingOverlay(
                onSendText = { text, enter ->
                    game?.typeText?.invoke(text) ?: ReBoyCast.type(text)
                    if (enter) ReBoyCast.special(13)
                },
                onSpecialKey = { code, _ -> ReBoyCast.special(code) },
                onClose = { keyboardAsked = false },
            )
        }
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
            // Écran du bas (NDS / 3DS), dans la définition du jeu. Double tampon, rempli hors du fil de l'interface.
            var shown by remember(pixels) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(pixels) {
                var spare: Bitmap? = null
                var last = 0L
                while (true) {
                    withFrameNanos { }
                    if (pixels.version == last) continue
                    val next = withContext(Dispatchers.Default) {
                        synchronized(pixels) {
                            last = pixels.version
                            val k = pixels.scale
                            val b = spare?.takeIf { it.width == bottomW * k } ?: Bitmap.createBitmap(bottomW * k, srcH * k, Bitmap.Config.ARGB_8888)
                            b.setPixels(pixels.pixels, bottomX * k, srcW * k, 0, 0, b.width, b.height)
                            b
                        }
                    }
                    spare = shown
                    shown = next
                }
            }
            Canvas(Modifier.fillMaxSize()) {
                shown?.let {
                    drawImage(
                        it.asImageBitmap(),
                        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                        filterQuality = if (it.width == bottomW) FilterQuality.None else FilterQuality.Low,
                    )
                }
            }
        }
    }
}
