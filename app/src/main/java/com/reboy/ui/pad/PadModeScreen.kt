package com.reboy.ui.pad

import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhoneAndroid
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import com.reboy.ui.game.VirtualGamepad
import com.reboy.ui.game.virtualPadBottomHeight
import com.reboy.ui.game.virtualPadTopHeight
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.sync.PairDialog
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.launch

/**
 * Mode ReboyRemote : manette personnalisable de ReBoy PC, avec au milieu tout le jeu, ou l'écran tactile de la NDS.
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
    // Couché, l'image du jeu prend toute la hauteur et les boutons se posent dessus, comme pour un jeu du téléphone
    val wide = full && !portrait && !window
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
        val padTop = if (portrait) virtualPadTopHeight(platform, console.padSize) else 0.dp
        Box(
            if (wide) Modifier.fillMaxSize() else Modifier.fillMaxSize().safeDrawingPadding().padding(
                top = 58.dp + padTop,
                bottom = if (portrait) virtualPadBottomHeight(platform, console.padSize) else 56.dp,
                start = if (portrait) 8.dp else 190.dp * (console.padSize / 100f),
                end = if (portrait) 8.dp else 190.dp * (console.padSize / 100f),
            ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                full && state.view != null && state.view != PadScreen.View.BOTTOM -> {
                    val key = (if (portrait) "p:" else "l:") + "game"
                    val send: (Float, Float, Boolean) -> Unit = when {
                        window || inGame == Platform.RPGM -> mode::touch
                        // Deux écrans l'un sur l'autre : seul celui du bas est tactile
                        inGame == Platform.NDS -> { x, y, down -> if (!down) mode.touch(0f, 0f, false) else if (y >= 0.5f) mode.touch(x, (y - 0.5f) * 2, true) }
                        else -> { _, _, _ -> }
                    }
                    val editing = draft != null && !window
                    PcScreen(if (window) PadPlacement() else layout[key] ?: PadPlacement(), state.aspect, editing, send) { draft = layout + (key to it) }
                }
                connected && !full && inGame == Platform.NDS -> {
                    val key = (if (portrait) "p:" else "l:") + "screen"
                    PcScreen(layout[key] ?: PadPlacement(), 4f / 3f, editing = draft != null, mode::touch) { draft = layout + (key to it) }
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

        VirtualGamepad(
            platform = platform,
            opacity = if (wide) console.padOpacity / 100f else 1f,
            sizePercent = console.padSize,
            vibration = general.vibration,
            fastForward = state.status.fastForward,
            skin = console.padSkin,
            onButton = mode::button,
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

        if (draft == null) {
            Row(
                Modifier.align(Alignment.TopCenter).safeDrawingPadding().padding(top = 4.dp + padTop).widthIn(max = 380.dp).fillMaxWidth()
                    .padding(horizontal = 12.dp).alpha(if (wide) 0.55f else 1f).background(ReBoyColors.SurfaceHigh, RoundedCornerShape(50)).padding(start = 18.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.padding(end = 10.dp).size(9.dp).background(if (connected) Color(0xFF4ADE80) else Color(0xFFFBBF24), RoundedCornerShape(50)))
                Column(Modifier.weight(1f)) {
                    Text(sync.pc ?: "PC", color = Color.White, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (connected && state.delayMs >= 0) {
                        Text(stringResource(R.string.remote_delay, (state.delayMs + 1) / 2), color = ReBoyColors.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (connected && inGame != null) {
                    IconButton(onClick = mode::openMenu) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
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
    }
}

/** Image reçue du PC, au plus grand possible ; [send] reçoit le doigt, de 0 à 1. En modification : glisser pour déplacer, pincer pour agrandir. */
@Composable
private fun PcScreen(place: PadPlacement, aspect: Float, editing: Boolean, send: (Float, Float, Boolean) -> Unit, onPlace: (PadPlacement) -> Unit) {
    val mode = rememberApp().pad
    val density = LocalDensity.current
    val current by rememberUpdatedState(place)
    val change by rememberUpdatedState(onPlace)
    val touch by rememberUpdatedState(send)
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val width = min(maxWidth, maxHeight.coerceAtLeast(60.dp) * aspect) * place.scale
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
            version // redessine à chaque nouvelle image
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
