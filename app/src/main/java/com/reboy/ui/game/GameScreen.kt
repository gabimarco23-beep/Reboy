package com.reboy.ui.game

import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Game
import com.reboy.data.ConsoleSettings
import com.reboy.data.EffectiveSettings
import com.reboy.data.GameOverrides
import com.reboy.data.GeneralSettings
import com.reboy.data.VideoFilter
import com.reboy.emulator.AudioOutput
import com.reboy.emulator.CoreRegistry
import com.reboy.emulator.FrameBuffer
import com.reboy.emulator.LaunchRequest
import com.reboy.input.InputHub
import com.reboy.ui.components.findActivity
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Écran de jeu : attend que le jeu soit trouvé dans la bibliothèque, puis lance la partie. */
@Composable
fun GameScreen(gameId: String, onExit: () -> Unit) {
    val app = rememberApp()
    val games by app.library.games.collectAsStateWithLifecycle()
    val game = games.firstOrNull { it.id == gameId }
    if (game == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }
    GameSession(game, onExit)
}

@Composable
private fun GameSession(game: Game, onExit: () -> Unit) {
    val app = rememberApp()
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val profile = rememberActiveProfile()
    val platform = game.platform

    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val console by app.settings.console(platform).collectAsStateWithLifecycle(ConsoleSettings())
    val overrides by app.settings.game(game.id).collectAsStateWithLifecycle(GameOverrides())
    val effective = EffectiveSettings(platform, general, console, overrides)
    val settingsState = rememberUpdatedState(effective)

    // ---- Moteur ----
    val core = remember(game.id) { CoreRegistry.create(platform) }
    val frame = remember(game.id) { FrameBuffer(platform.frameWidth, platform.frameHeight) }
    val bitmap = remember(game.id) { Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888) }
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    val audio = remember(game.id) { runCatching { AudioOutput() }.getOrNull() }
    var loadError by remember { mutableStateOf<String?>(null) }
    var frameTick by remember { mutableIntStateOf(0) }
    var fps by remember { mutableIntStateOf(0) }
    var menuOpen by remember { mutableStateOf(false) }
    var lifecyclePaused by remember { mutableStateOf(false) }
    var fastForward by remember { mutableStateOf(false) }
    val sessionStart = remember { System.currentTimeMillis() }
    val paused = menuOpen || lifecyclePaused || loadError != null

    LaunchedEffect(core, profile.id) {
        val request = LaunchRequest(
            rom = game.uri,
            bios = app.bios.choice(platform, console),
            saveFile = app.saves.saveFile(game, profile),
        )
        core.load(context, request).onFailure { loadError = it.message ?: "?" }
    }
    LaunchedEffect(effective) {
        core.applySettings(effective)
        audio?.setVolume(effective.volume)
    }

    // Boucle de jeu, une image par rafraîchissement d'écran.
    // Les vrais moteurs pourront tourner sur leur propre fil d'exécution : seul ce bloc changera.
    LaunchedEffect(core, paused, fastForward) {
        if (paused) return@LaunchedEffect
        var lastSecond = System.nanoTime()
        var frames = 0
        while (isActive) {
            withFrameNanos { now ->
                val steps = if (fastForward) settingsState.value.console.fastForwardSpeed else 1
                repeat(steps) { core.runFrame(frame) }
                core.drainAudio()?.let { if (!fastForward) audio?.write(it) }
                bitmap.setPixels(frame.pixels, 0, frame.width, 0, 0, frame.width, frame.height)
                frameTick++
                frames++
                if (now - lastSecond >= 1_000_000_000L) {
                    fps = frames; frames = 0; lastSecond = now
                }
            }
        }
    }

    // ---- Plein écran, écran allumé, pause quand l'appli passe en arrière-plan ----
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val window = context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> if (!settingsState.value.general.playInBackground) {
                    lifecyclePaused = true; audio?.pause(); core.flushSave()
                }
                Lifecycle.Event.ON_RESUME -> { lifecyclePaused = false; audio?.resume() }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            // Les barres Android sont réaffichées par ReBoyNavHost selon l'écran suivant.
            view.keepScreenOn = false
        }
    }

    // ---- Fin de partie : sauvegarde, temps de jeu, libération du moteur ----
    DisposableEffect(core) {
        onDispose {
            core.flushSave()
            if (settingsState.value.general.autoSaveOnExit) core.saveState(app.saves.stateFile(game, profile, 0))
            core.release()
            audio?.release()
            val played = System.currentTimeMillis() - sessionStart
            app.appScope.launch { app.library.recordSession(game.id, played) }
        }
    }

    // ---- Manette physique ----
    val held = remember { mutableSetOf<Int>() }
    DisposableEffect(core, menuOpen) {
        if (!menuOpen) {
            val handler: (KeyEvent) -> Boolean = handler@{ event ->
                val code = event.keyCode
                val down = event.action == KeyEvent.ACTION_DOWN
                if (event.action == KeyEvent.ACTION_DOWN) held += code else if (event.action == KeyEvent.ACTION_UP) held -= code
                // Ouvrir le menu : bouton Mode/Home de la manette, Retour, ou Select + Start
                val combo = KeyEvent.KEYCODE_BUTTON_SELECT in held && KeyEvent.KEYCODE_BUTTON_START in held
                if (code == KeyEvent.KEYCODE_BUTTON_MODE || code == KeyEvent.KEYCODE_BACK || combo) {
                    if (down || combo) {
                        held.clear()
                        EmuButton.entries.forEach { core.setButton(it, false) }
                        menuOpen = true
                    }
                    return@handler true
                }
                val button = settingsState.value.keyMap.entries.firstOrNull { it.value == code }?.key
                    ?: return@handler false
                if (button !in platform.buttons) return@handler false
                if (event.repeatCount == 0) core.setButton(button, down)
                true
            }
            InputHub.interceptor = handler
            // Ne retire que notre propre récepteur : l'écran suivant a pu poser le sien entre-temps.
            onDispose { if (InputHub.interceptor === handler) InputHub.interceptor = null }
        } else {
            onDispose { }
        }
    }
    BackHandler(enabled = menuOpen) { menuOpen = false }

    val showPad = remember(general.autoVirtualPad) {
        !general.autoVirtualPad || !InputHub.isGamepadConnected(context)
    }

    // En portrait, l'image du jeu se place entre les gâchettes et la manette tactile
    // au lieu d'être recouverte par les boutons (et l'écran tactile NDS reste accessible).
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    val reservePadSpace = showPad && portrait

    // ---- Affichage ----
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        var layoutParts by remember { mutableStateOf(emptyList<ScreenPart>()) }
        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (reservePadSpace) {
                        Modifier.safeDrawingPadding().padding(
                            top = virtualPadTopHeight(console.padSize),
                            bottom = virtualPadBottomHeight(console.padSize),
                        )
                    } else Modifier,
                )
                .pointerInput(platform, layoutParts) {
                    if (!platform.isDualScreen) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val part = layoutParts.firstOrNull { it.isTouchScreen && it.dst.contains(down.position) }
                            ?: return@awaitEachGesture
                        fun send(pos: Offset, pressed: Boolean) {
                            val x = ((pos.x - part.dst.left) / part.dst.width * part.src.width).toInt().coerceIn(0, part.src.width.toInt() - 1)
                            val y = ((pos.y - part.dst.top) / part.dst.height * part.src.height).toInt().coerceIn(0, part.src.height.toInt() - 1)
                            core.touch(x, y, pressed)
                        }
                        send(down.position, true)
                        do {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.pressed) send(change.position, true)
                        } while (change.pressed)
                        core.touch(0, 0, false)
                    }
                },
        ) {
            val tick = frameTick // lu ici pour redessiner à chaque image
            if (tick < 0) return@Canvas
            val parts = computeLayout(platform, size, effective.scale, effective.ndsLayout)
            if (parts != layoutParts) layoutParts = parts
            val quality = if (effective.filter == VideoFilter.SMOOTH) FilterQuality.Low else FilterQuality.None
            parts.forEach { p ->
                drawImage(
                    image,
                    srcOffset = IntOffset(p.src.left.toInt(), p.src.top.toInt()),
                    srcSize = IntSize(p.src.width.toInt(), p.src.height.toInt()),
                    dstOffset = IntOffset(p.dst.left.toInt(), p.dst.top.toInt()),
                    dstSize = IntSize(p.dst.width.toInt(), p.dst.height.toInt()),
                    filterQuality = quality,
                )
                // Effet écran LCD : fine grille sombre entre les pixels
                if (effective.filter == VideoFilter.LCD && p.pixelScale >= 3f) {
                    val line = Color.Black.copy(alpha = 0.35f)
                    var x = p.dst.left
                    while (x < p.dst.right) { drawLine(line, Offset(x, p.dst.top), Offset(x, p.dst.bottom), 1f); x += p.pixelScale }
                    var y = p.dst.top
                    while (y < p.dst.bottom) { drawLine(line, Offset(p.dst.left, y), Offset(p.dst.right, y), 1f); y += p.pixelScale }
                }
            }
        }

        if (showPad && !menuOpen) {
            VirtualGamepad(
                platform = platform,
                opacity = console.padOpacity / 100f,
                sizePercent = console.padSize,
                vibration = general.vibration,
                fastForward = fastForward,
                onButton = { b, p -> core.setButton(b, p) },
                onFastForward = { fastForward = !fastForward },
            )
        }

        if (!menuOpen) {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding().background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(50)),
            ) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
        }

        if (general.showFps) {
            Text("$fps FPS", color = Color.White, modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(start = 90.dp, top = 8.dp))
        }

        if (core.info.isPlaceholder && !menuOpen) {
            Text(
                stringResource(R.string.test_engine_banner, platform.plannedEngine),
                color = ReBoyColors.Muted,
                modifier = Modifier.align(Alignment.Center).padding(top = 220.dp),
            )
        }

        loadError?.let {
            Text(stringResource(R.string.load_error, it), color = Color.White, modifier = Modifier.align(Alignment.Center))
        }

        if (menuOpen) {
            InGameMenu(
                game = game,
                profile = profile,
                general = general,
                onResume = { menuOpen = false },
                onSaveState = { slot ->
                    val ok = core.saveState(app.saves.stateFile(game, profile, slot))
                    if (ok) scope.launch { app.saves.writeThumbnail(app.saves.stateThumbnail(game, profile, slot), bitmap.copy(Bitmap.Config.ARGB_8888, false)) }
                    Toast.makeText(context, if (ok) R.string.state_saved else R.string.state_failed, Toast.LENGTH_SHORT).show()
                },
                onLoadState = { slot ->
                    val ok = core.loadState(app.saves.stateFile(game, profile, slot))
                    Toast.makeText(context, if (ok) R.string.state_loaded else R.string.state_failed, Toast.LENGTH_SHORT).show()
                    if (ok) menuOpen = false
                },
                onScreenshot = {
                    val file = File(app.saves.screenshotDir(), "${game.title}_${System.currentTimeMillis()}.png")
                    scope.launch {
                        app.saves.writeThumbnail(file, bitmap.copy(Bitmap.Config.ARGB_8888, false))
                        Toast.makeText(context, R.string.screenshot_saved, Toast.LENGTH_SHORT).show()
                    }
                },
                onReset = { core.reset(); menuOpen = false },
                onQuit = { menuOpen = false; onExit() },
            )
        }
    }
}
