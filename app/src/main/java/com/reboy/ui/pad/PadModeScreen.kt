package com.reboy.ui.pad

import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.reboy.R
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.data.ConsoleSettings
import com.reboy.data.GeneralSettings
import com.reboy.data.PadPlacement
import com.reboy.input.InputHub
import com.reboy.pad.PadScreen
import com.reboy.pad.PadState
import com.reboy.ui.components.findActivity
import com.reboy.ui.game.TypingOverlay
import com.reboy.ui.game.VirtualGamepad
import com.reboy.ui.game.computeLayout
import com.reboy.ui.game.fittingPadSize
import com.reboy.ui.game.virtualPadBottomHeight
import com.reboy.ui.game.virtualPadTopHeight
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.sync.PairDialog
import com.reboy.ui.theme.ReBoyColors
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/**
 * Mode ReboyRemote : tout le jeu du PC, affiché comme un jeu du téléphone, ou manette avec l'écran tactile de la NDS, de la 3DS ou du GamePad de la Wii U.
 * Dans les menus du PC : croix = se déplacer, A = valider, B = revenir.
 */
@Composable
fun PadModeScreen() {
    val app = rememberApp()
    val mode = app.pad
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by mode.state.collectAsStateWithLifecycle()
    val sync by app.sync.status.collectAsStateWithLifecycle()
    val loaded by app.settings.general.collectAsStateWithLifecycle(null)
    val general = loaded ?: GeneralSettings()
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    val connected = state.phase == PadState.Phase.CONNECTED
    val inGame = Platform.fromId(state.status.platform)
    // Hors d'un jeu, la manette la plus complète
    val platform = inGame ?: Platform.NDS
    val consoleFlow = remember(platform) { app.settings.console(platform) }
    val console by consoleFlow.collectAsStateWithLifecycle(ConsoleSettings())

    var pairAgain by remember { mutableStateOf(false) }
    // Disposition en cours de modification ; null = on joue
    var draft by remember(platform) { mutableStateOf<Map<String, PadPlacement>?>(null) }
    val layout = draft ?: console.remotePadLayout

    // Tout le jeu est ici : image, son et menus de ReBoy PC
    val full = connected && state.status.canPlayHere && general.padPlayHere
    val window = state.view == PadScreen.View.WINDOW
    val gameHere = full && state.view == PadScreen.View.GAME && inGame != null
    // Couché, l'image prend toute la hauteur et les boutons se posent dessus, comme pour un jeu du téléphone
    val wide = full && !portrait
    // Pendant un jeu, la barre du PC est repliée : l'image garde toute sa place
    // Un PC pas à jour ne comprend pas le texte ; et une console sans clavier n'a rien à en faire pendant le jeu
    val canType = connected && state.status.fullControls && (inGame == null || state.status.menuOpen || inGame == Platform.RPGM || inGame == Platform.WIIU)
    var keyboardAsked by remember { mutableStateOf(false) }
    val typing = keyboardAsked && canType && draft == null
    // Le jeu ouvre et referme le clavier lui-même
    LaunchedEffect(state.status.wantsText) { keyboardAsked = state.status.wantsText }
    val canSwitch = gameHere && inGame == Platform.WIIU && state.status.fullControls
    var barOpen by remember(gameHere) { mutableStateOf(!gameHere) }
    LaunchedEffect(loaded?.padPlayHere) { loaded?.let { mode.playHere(it.padPlayHere) } }

    if (sync.pc == null) PairDialog { if (app.sync.status.value.pc == null) mode.stop() }
    if (pairAgain) PairDialog { pairAgain = false }

    // Coupé quand l'appli passe en arrière-plan (le PC relâche alors les touches), repris au retour
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(sync.pc != null) {
        if (sync.pc != null) owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { mode.keepConnected() }
    }

    val view = LocalView.current
    DisposableEffect(Unit) {
        val controller = view.context.findActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        controller?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
        view.keepScreenOn = true
        onDispose {
            view.keepScreenOn = false
            controller?.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    // Une manette branchée au téléphone joue aussi
    DisposableEffect(Unit) {
        val buttons = EmuButton.entries.associateBy { it.defaultKeyCode }
        val previous = InputHub.interceptor
        InputHub.interceptor = { event ->
            val b = buttons[event.keyCode]
            when {
                b != null -> { if (event.repeatCount == 0) mode.button(b, event.action == KeyEvent.ACTION_DOWN); true }
                event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE -> { if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) mode.openMenu(); true }
                else -> false
            }
        }
        onDispose { InputHub.interceptor = previous }
    }
    // Ses sticks aussi, sur les consoles qui en ont
    val realSticks = connected && state.status.fullControls && (inGame == Platform.WIIU || inGame == Platform.N3DS) && !state.status.menuOpen
    DisposableEffect(realSticks) {
        val held = mutableSetOf<EmuButton>()
        fun hold(b: EmuButton, on: Boolean) { if (if (on) held.add(b) else held.remove(b)) mode.button(b, on) }
        if (realSticks) InputHub.motion = motion@{ e ->
            if (!e.isFromSource(InputDevice.SOURCE_JOYSTICK) || e.action != MotionEvent.ACTION_MOVE) return@motion false
            fun axis(id: Int) = e.getAxisValue(id).let { if (abs(it) < 0.12f) 0f else it }
            // Android annonce le stick droit sur Z et RZ
            mode.leftStick(axis(MotionEvent.AXIS_X), axis(MotionEvent.AXIS_Y))
            mode.rightStick(axis(MotionEvent.AXIS_Z), axis(MotionEvent.AXIS_RZ))
            hold(EmuButton.LEFT, e.getAxisValue(MotionEvent.AXIS_HAT_X) < -0.5f)
            hold(EmuButton.RIGHT, e.getAxisValue(MotionEvent.AXIS_HAT_X) > 0.5f)
            hold(EmuButton.UP, e.getAxisValue(MotionEvent.AXIS_HAT_Y) < -0.5f)
            hold(EmuButton.DOWN, e.getAxisValue(MotionEvent.AXIS_HAT_Y) > 0.5f)
            hold(EmuButton.ZL, maxOf(e.getAxisValue(MotionEvent.AXIS_LTRIGGER), e.getAxisValue(MotionEvent.AXIS_BRAKE)) > 0.4f)
            hold(EmuButton.ZR, maxOf(e.getAxisValue(MotionEvent.AXIS_RTRIGGER), e.getAxisValue(MotionEvent.AXIS_GAS)) > 0.4f)
            true
        }
        onDispose {
            InputHub.motion = null
            if (realSticks) {
                held.forEach { mode.button(it, false) }
                mode.leftStick(0f, 0f)
                mode.rightStick(0f, 0f)
            }
        }
    }

    // Un geste « retour » par erreur ne doit pas couper la partie : il faut le faire deux fois
    var lastBack by remember { mutableLongStateOf(0L) }
    BackHandler {
        val now = System.currentTimeMillis()
        if (draft != null) {
            draft = null
        } else if (now - lastBack < 2_500) {
            mode.stop()
        } else {
            lastBack = now
            Toast.makeText(context, R.string.pad_back_again, Toast.LENGTH_SHORT).show()
        }
    }

    // Le fond reçoit les touchers : rien ne passe à l'écran caché derrière
    Box(Modifier.fillMaxSize().background(Color.Black).pointerInput(Unit) { awaitEachGesture { awaitFirstDown() } }) {
        val screen = LocalConfiguration.current
        val padSize = fittingPadSize(platform, console.padSize, screen.screenWidthDp, screen.screenHeightDp, portrait)
        val padTop = if (portrait) virtualPadTopHeight(platform, padSize) else 0.dp
        val padBottom = if (portrait) virtualPadBottomHeight(platform, padSize) else 56.dp
        Box(
            when {
                wide || gameHere && console.padOverlay -> Modifier.fillMaxSize()
                gameHere -> Modifier.fillMaxSize().safeDrawingPadding().padding(top = padTop, bottom = padBottom)
                full -> Modifier.fillMaxSize().safeDrawingPadding().padding(top = 58.dp + padTop, bottom = padBottom)
                else -> Modifier.fillMaxSize().safeDrawingPadding().padding(
                    top = 58.dp + padTop,
                    bottom = padBottom,
                    start = if (portrait) 8.dp else 190.dp * (padSize / 100f),
                    end = if (portrait) 8.dp else 190.dp * (padSize / 100f),
                )
            },
            contentAlignment = Alignment.Center,
        ) {
            when {
                gameHere && inGame != null -> {
                    val key = (if (portrait) "p:" else "l:") + "image"
                    PcGame(inGame, console, portrait, layout[key] ?: PadPlacement(), draft != null, mode::touch) { draft = layout + (key to it) }
                }
                full && window -> PcScreen(PadPlacement(), state.aspect, editing = false, mode::touch) {}
                connected && !full && (inGame?.isDualScreen == true || inGame == Platform.WIIU) -> {
                    val key = (if (portrait) "p:" else "l:") + "screen"
                    PcScreen(layout[key] ?: PadPlacement(), if (inGame == Platform.WIIU) 854f / 480f else 4f / 3f, editing = draft != null, mode::touch) { draft = layout + (key to it) }
                }
                draft != null -> Unit
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        when (state.phase) {
                            PadState.Phase.CONNECTED -> if (inGame == null) stringResource(R.string.pad_hint_menu) else stringResource(R.string.pad_hint_game, state.status.title)
                            PadState.Phase.SEARCHING -> stringResource(R.string.pad_searching)
                            PadState.Phase.NOT_FOUND -> stringResource(R.string.pad_not_found, sync.pc ?: "PC")
                            PadState.Phase.FORGOTTEN -> stringResource(R.string.pad_forgotten)
                        },
                        color = ReBoyColors.Muted, textAlign = TextAlign.Center,
                    )
                    if (state.phase == PadState.Phase.FORGOTTEN) {
                        TextButton(onClick = { pairAgain = true }) { Text(stringResource(R.string.sync_pair_again), color = Color.White) }
                    }
                }
            }
        }

        if (!typing) VirtualGamepad(
            platform = platform,
            opacity = if (wide || gameHere) console.padOpacity / 100f else 1f,
            sizePercent = console.padSize,
            vibration = general.vibration,
            fastForward = state.status.fastForward,
            skin = console.padSkin,
            onButton = mode::button,
            onAnalog = mode::leftStick,
            onRightStick = mode::rightStick.takeIf { state.status.fullControls },
            onFastForward = mode::toggleFastForward,
            layout = layout,
            portrait = portrait,
            editing = draft != null,
            onLayoutChange = { draft = it },
            onEditDone = {
                val done = draft.orEmpty()
                draft = null
                scope.launch { app.settings.updateConsole(platform) { it.copy(remotePadLayout = done) } }
            },
        )

        if (draft == null && gameHere) {
            Row(Modifier.align(Alignment.TopCenter).safeDrawingPadding(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val back = Modifier.size(44.dp).background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50))
                IconButton(onClick = mode::openMenu, modifier = back) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
                if (canType) IconButton(onClick = { keyboardAsked = !keyboardAsked }, modifier = back) { Icon(Icons.Filled.Keyboard, stringResource(R.string.rpgm_keyboard), tint = Color.White) }
                if (canSwitch) IconButton(onClick = mode::switchScreen, modifier = back) { Icon(Icons.Filled.SwapHoriz, stringResource(R.string.pad_switch_screen), tint = Color.White) }
                IconButton(onClick = { barOpen = !barOpen }, modifier = back) { Icon(Icons.Filled.MoreHoriz, stringResource(R.string.pad_options), tint = Color.White) }
            }
        }
        // Couché, L et ZL (R et ZR) sont côte à côte : la barre tient entre les deux
        val barWidth = if (!portrait && inGame == Platform.WIIU) (screen.screenWidthDp - 400).coerceIn(240, 380).dp else 380.dp
        if (draft == null && barOpen) {
            Row(
                Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = if (gameHere) maxOf(padTop, 48.dp) else 4.dp + padTop).widthIn(max = barWidth).fillMaxWidth()
                    .padding(horizontal = 12.dp).alpha(if (wide && !gameHere) 0.55f else 1f).background(ReBoyColors.SurfaceHigh, RoundedCornerShape(50)).padding(start = 18.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.padding(end = 10.dp).size(9.dp).background(if (connected) Color(0xFF4ADE80) else Color(0xFFFBBF24), RoundedCornerShape(50)))
                Column(Modifier.weight(1f)) {
                    Text(sync.pc ?: "PC", color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (connected && state.delayMs >= 0) {
                        Text(stringResource(R.string.remote_delay, (state.delayMs + 1) / 2), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (connected && inGame != null && !gameHere) {
                    IconButton(onClick = mode::openMenu) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
                }
                if (canType && !gameHere) {
                    IconButton(onClick = { keyboardAsked = !keyboardAsked }) { Icon(Icons.Filled.Keyboard, stringResource(R.string.rpgm_keyboard), tint = Color.White) }
                }
                if (connected && state.status.canPlayHere) {
                    IconButton(onClick = { scope.launch { app.settings.updateGeneral { it.copy(padPlayHere = !it.padPlayHere) } } }) {
                        if (full) Icon(Icons.Filled.Tv, stringResource(R.string.pad_play_on_pc), tint = Color.White)
                        else Icon(Icons.Filled.PhoneAndroid, stringResource(R.string.pad_play_here), tint = Color.White)
                    }
                }
                IconButton(onClick = { draft = console.remotePadLayout }) { Icon(Icons.Filled.Edit, stringResource(R.string.pad_customize), tint = Color.White) }
                IconButton(onClick = mode::stop) { Icon(Icons.Filled.Close, stringResource(R.string.pad_quit), tint = Color.White) }
            }
        }

        if (typing) {
            TypingOverlay(
                onSendText = { text, enter -> mode.type(if (enter) text + "\n" else text) },
                // Effacer, espace, Entrée, Échap et tabulation ont le même numéro que leur caractère
                onSpecialKey = { code, _ -> mode.type((if (code == 13) '\n' else code.toChar()).toString()) },
                onClose = { keyboardAsked = false },
            )
        }
    }
}

/** Dernière image reçue du PC. */
@Composable
private fun pcImage(): Bitmap? {
    val mode = rememberApp().pad
    // Double tampon : l'image affichée n'est jamais en cours d'écriture
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var version by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        var spare: Bitmap? = null
        var last = -1L
        while (true) {
            withFrameNanos { }
            val v = mode.screenVersion.get()
            if (v == last) continue
            last = v
            val next = mode.withScreen { s ->
                if (s == null) return@withScreen null
                val b = spare?.takeIf { it.width == s.width && it.height == s.height } ?: Bitmap.createBitmap(s.width, s.height, Bitmap.Config.ARGB_8888)
                b.setPixels(s.pixels, 0, s.width, 0, 0, s.width, s.height)
                b
            } ?: continue
            spare = bitmap
            bitmap = next
            version = v
        }
    }
    version // redessine à chaque nouvelle image
    return bitmap
}

/**
 * Jeu du PC, disposé comme un jeu du téléphone : mêmes réglages de taille et d'écrans NDS (voir [computeLayout]).
 * [send] reçoit le doigt, de 0 à 1 sur l'écran tactile. En modification : glisser pour déplacer, pincer pour agrandir.
 */
@Composable
private fun PcGame(platform: Platform, console: ConsoleSettings, portrait: Boolean, place: PadPlacement, editing: Boolean, send: (Float, Float, Boolean) -> Unit, onPlace: (PadPlacement) -> Unit) {
    val density = LocalDensity.current
    val current by rememberUpdatedState(place)
    val change by rememberUpdatedState(onPlace)
    val touch by rememberUpdatedState(send)
    val image = pcImage() ?: return
    var area by remember { mutableStateOf(IntSize.Zero) }
    // Toute l'image réagit au doigt ; pour la Wii U, le PC sait où y est l'écran du GamePad
    val wholeTouch = platform == Platform.RPGM || platform == Platform.WIIU
    val nds = if (portrait) console.ndsLayout else console.ndsLayoutLandscape
    val (width, height) = image.width to image.height
    val parts = remember(area, platform, console.scale, nds, console.ndsSwapScreens, width, height) {
        if (area == IntSize.Zero) emptyList()
        else computeLayout(platform, Size(area.width.toFloat(), area.height.toFloat()), console.scale, nds, console.ndsSwapScreens, width, height)
    }
    val shown by rememberUpdatedState(parts)
    Canvas(
        Modifier
            .fillMaxSize()
            .onSizeChanged { area = it }
            .pointerInput(editing, platform) {
                if (editing) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val p = current
                        val (dx, dy) = with(density) { pan.x.toDp().value to pan.y.toDp().value }
                        change(p.copy(dx = p.dx + dx, dy = p.dy + dy, scale = (p.scale * zoom).coerceIn(0.4f, 2.5f)))
                    }
                } else if (platform.isDualScreen || wholeTouch) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        // Du doigt à l'image, avant déplacement et agrandissement
                        fun source(at: Offset): Offset {
                            val p = current
                            val middle = Offset(size.width / 2f, size.height / 2f)
                            return (at - middle - with(density) { Offset(p.dx.dp.toPx(), p.dy.dp.toPx()) }) / p.scale + middle
                        }
                        // L'écran incrusté passe devant : on cherche en partant du dernier dessiné
                        val part = shown.lastOrNull { it.dst.contains(source(down.position)) }
                            ?.takeIf { it.isTouchScreen || wholeTouch } ?: return@awaitEachGesture
                        fun move(at: Offset) {
                            val q = source(at)
                            touch(((q.x - part.dst.left) / part.dst.width).coerceIn(0f, 0.9999f), ((q.y - part.dst.top) / part.dst.height).coerceIn(0f, 0.9999f), true)
                        }
                        move(down.position)
                        try {
                            while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                if (!c.pressed) break
                                move(c.position)
                            }
                        } finally {
                            touch(0f, 0f, false)
                        }
                    }
                }
            },
    ) {
        val moved = Offset(place.dx.dp.toPx(), place.dy.dp.toPx())
        withTransform({
            translate(moved.x, moved.y)
            scale(place.scale, place.scale)
        }) {
            for (part in parts) {
                val (from, to) = part.src to part.dst
                val at = IntOffset(to.left.roundToInt(), to.top.roundToInt())
                val box = IntSize(to.right.roundToInt() - at.x, to.bottom.roundToInt() - at.y)
                drawImage(
                    image.asImageBitmap(),
                    srcOffset = IntOffset(from.left.toInt(), from.top.toInt()),
                    srcSize = IntSize(from.width.toInt(), from.height.toInt()),
                    dstOffset = at,
                    dstSize = box,
                    // Définition d'origine : pixels nets. Plus grande : lissé, sinon les pixels seraient inégaux.
                    filterQuality = if (width > 256) FilterQuality.Low else FilterQuality.None,
                )
                if (editing) drawRect(Color.White, Offset(at.x.toFloat(), at.y.toFloat()), Size(box.width.toFloat(), box.height.toFloat()), style = Stroke(2.dp.toPx()))
            }
        }
    }
}

/** Image reçue du PC, au plus grand possible ; [send] reçoit le doigt, de 0 à 1. En modification : glisser pour déplacer, pincer pour agrandir. */
@Composable
private fun PcScreen(place: PadPlacement, aspect: Float, editing: Boolean, send: (Float, Float, Boolean) -> Unit, onPlace: (PadPlacement) -> Unit) {
    val density = LocalDensity.current
    val current by rememberUpdatedState(place)
    val change by rememberUpdatedState(onPlace)
    val touch by rememberUpdatedState(send)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = min(maxWidth, maxHeight.coerceAtLeast(60.dp) * aspect) * place.scale
        val bitmap = pcImage()
        Canvas(
            Modifier
                .offset(place.dx.dp, place.dy.dp)
                .requiredSize(width, width / aspect)
                .border(if (editing) 2.dp else 1.dp, if (editing) Color.White else ReBoyColors.Line)
                .pointerInput(editing) {
                    if (editing) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val p = current
                            val (dx, dy) = with(density) { pan.x.toDp().value to pan.y.toDp().value }
                            change(p.copy(dx = p.dx + dx, dy = p.dy + dy, scale = (p.scale * zoom).coerceIn(0.4f, 2.5f)))
                        }
                    } else {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            fun move(x: Float, y: Float) = touch((x / size.width).coerceIn(0f, 0.9999f), (y / size.height).coerceIn(0f, 0.9999f), true)
                            move(down.position.x, down.position.y)
                            try {
                                while (true) {
                                    val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    if (!c.pressed) break
                                    move(c.position.x, c.position.y)
                                }
                            } finally {
                                touch(0f, 0f, false)
                            }
                        }
                    }
                },
        ) {
            bitmap?.let {
                drawImage(
                    it.asImageBitmap(),
                    dstSize = IntSize(size.width.toInt(), size.height.toInt()),
                    // Définition d'origine : pixels nets. Double définition : lissé, sinon les pixels seraient inégaux.
                    filterQuality = if (it.width > 256) FilterQuality.Low else FilterQuality.None,
                )
            }
        }
    }
}
