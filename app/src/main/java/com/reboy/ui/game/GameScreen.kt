package com.reboy.ui.game

import android.app.ActivityManager
import android.content.Context
import android.content.res.Configuration
import android.opengl.GLSurfaceView
import android.os.Build
import android.view.KeyEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp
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
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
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
import com.reboy.core.Profile
import com.reboy.data.ConsoleSettings
import com.reboy.data.EffectiveSettings
import com.reboy.data.GameOverrides
import com.reboy.data.GeneralSettings
import com.reboy.data.PadPlacement
import com.reboy.emulator.AudioOutput
import com.reboy.emulator.CoreRegistry
import com.reboy.emulator.CpuHint
import com.reboy.emulator.EmulationLoop
import com.reboy.emulator.RpgMakerFiles
import com.reboy.emulator.FrameBuffer
import com.reboy.emulator.LaunchRequest
import com.reboy.emulator.MotionSensors
import com.reboy.input.InputHub
import com.reboy.remote.CastGame
import com.reboy.remote.LocalCastScreen
import com.reboy.remote.ReBoyCast
import com.reboy.remote.RemoteSession
import com.reboy.remote.RemoteTarget
import com.reboy.ui.components.findActivity
import com.reboy.ui.components.rememberActiveProfile
import com.reboy.ui.navigation.rememberApp
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private data class InitialSessionData(
    val general: GeneralSettings,
    val console: ConsoleSettings,
    val overrides: GameOverrides,
    val profile: Profile,
)

/** Écran de jeu : attend que le jeu, les réglages et le vrai profil soient lus, puis lance la partie. */
@Composable
fun GameScreen(gameId: String, onExit: () -> Unit) {
    val app = rememberApp()
    val games by app.library.games.collectAsStateWithLifecycle()
    val game = games.firstOrNull { it.id == gameId }
    var initial by remember(gameId) { mutableStateOf<InitialSessionData?>(null) }
    LaunchedEffect(game?.id) {
        val g = game ?: return@LaunchedEffect
        val gen = app.settings.general.first()
        val con = app.settings.console(g.platform).first()
        val ov = app.settings.game(g.id).first()
        val profiles = app.settings.profiles.first()
        val prof = profiles.firstOrNull { it.id == gen.activeProfileId }
            ?: profiles.firstOrNull()
            ?: Profile(Profile.DEFAULT_ID, "Joueur 1")
        initial = InitialSessionData(gen, con, ov, prof)
    }
    if (game == null || initial == null) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Color.White)
        }
        return
    }
    val init = initial!!
    GameSession(game, init.general, init.console, init.overrides, init.profile, onExit)
}

@Composable
private fun GameSession(
    game: Game,
    initialGeneral: GeneralSettings,
    initialConsole: ConsoleSettings,
    initialOverrides: GameOverrides,
    profile: Profile,
    onExit: () -> Unit,
) {
    val app = rememberApp()
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val platform = game.platform

    val general by app.settings.general.collectAsStateWithLifecycle(initialGeneral)
    val console by app.settings.console(platform).collectAsStateWithLifecycle(initialConsole)
    val overrides by app.settings.game(game.id).collectAsStateWithLifecycle(initialOverrides)
    val effective = EffectiveSettings(platform, general, console, overrides)
    // Seule la New 3DS a un stick C
    val hasCStick = platform == com.reboy.core.Platform.N3DS && console.n3dsNew3ds
    val settingsState = rememberUpdatedState(effective)

    // ---- Moteur ----
    val core = remember(game.id) { CoreRegistry.create(platform) }
    val saveHold = remember(game.id) { app.sync.newHold() }
    val initialResScale = remember(game.id) { effective.resolutionFactor }
    // Le moteur de la N64 garde jusqu'à la fin la définition du lancement
    val resScale = if (platform == com.reboy.core.Platform.N64) initialResScale else effective.resolutionFactor
    val frame = remember(game.id) { FrameBuffer(platform.frameWidth * initialResScale, platform.frameHeight * initialResScale) }
    val renderer = remember(game.id) { GameRenderer(platform) }
    val audio = remember(game.id) { runCatching { AudioOutput() }.getOrNull() }
    // Mode ReBoy Remote : l'image et le son partent aussi vers le PC ; le clavier du PC joue ici
    val remote = remember(game.id) { RemoteSession(platform, game.title, core::setAnalog) { b, p -> core.setButton(b, p) } }
    // Toute l'appli diffusée sur le PC : cet écran y est déjà, le son des jeux part avec l'image
    val casting = LocalCastScreen.current
    val baseW = platform.frameWidth
    val baseHalfH = platform.frameHeight / 2
    val scaledTop = remember(game.id) { IntArray(remote.width * remote.height) }
    // NDS / 3DS en diffusion : l'écran du bas est recopié (en 1×) pour s'afficher sur le téléphone
    val castBottom = remember(game.id) { if (casting && platform.isDualScreen) IntArray(baseW * baseHalfH) else null }
    val castVersion = remember(game.id) { java.util.concurrent.atomic.AtomicLong() }
    val loop = remember(game.id) {
        EmulationLoop(core, frame, audio, if (platform == com.reboy.core.Platform.N3DS || platform == com.reboy.core.Platform.N64) CpuHint(context) else null) { pixels, fw, fh, fps ->
            renderer.submit(pixels, fw, fh, fps)
            val curScale = (fw / baseW).coerceAtLeast(1)
            if (curScale == 1) {
                remote.submitFrame(pixels)
            } else if (remote.connected) {
                downsample(pixels, fw, 0, scaledTop, remote.width, remote.height, curScale)
                remote.submitFrame(scaledTop)
            }
            if (casting && ReBoyCast.nativeGame && ReBoyCast.session.fullColor) {
                if (curScale == 1) {
                    ReBoyCast.session.submitGame(platform, game.title, pixels, remote.width, remote.height)
                } else {
                    downsample(pixels, fw, 0, scaledTop, remote.width, remote.height, curScale)
                    ReBoyCast.session.submitGame(platform, game.title, scaledTop, remote.width, remote.height)
                }
            }
            if (castBottom != null) {
                synchronized(castBottom) {
                    if (curScale == 1) {
                        System.arraycopy(pixels, castBottom.size, castBottom, 0, castBottom.size)
                    } else {
                        downsample(pixels, fw, baseHalfH * curScale, castBottom, baseW, baseHalfH, curScale)
                    }
                }
                castVersion.incrementAndGet()
            }
        }
            .also { it.onAudio = if (casting) ReBoyCast.session::submitAudio else remote::submitAudio }
    }
    val remoteState by remote.state.collectAsStateWithLifecycle()
    val remoteOn = remoteState is RemoteSession.State.Connected
    var glView by remember { mutableStateOf<GLSurfaceView?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var fps by remember { mutableIntStateOf(0) }
    var drawnFps by remember { mutableIntStateOf(0) }
    var fluidityOpen by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    var keyboardOpen by remember { mutableStateOf(false) }
    var lifecyclePaused by remember { mutableStateOf(false) }
    var fastForward by remember { mutableStateOf(false) }
    // Édition de la disposition des touches tactiles : brouillon tant que le joueur n'a pas validé
    var padDraft by remember { mutableStateOf<Map<String, PadPlacement>?>(null) }
    val editingPad = padDraft != null
    val sessionStart = remember { System.currentTimeMillis() }
    val paused = menuOpen || editingPad || lifecyclePaused || loadError != null || !loaded

    LaunchedEffect(resScale) {
        if (platform == com.reboy.core.Platform.N3DS) {
            loop.desiredWidth = baseW * resScale
            loop.desiredHeight = platform.frameHeight * resScale
        }
    }

    // Chargement du jeu (copie du fichier, ouverture du moteur) hors du fil de l'interface
    LaunchedEffect(core, profile.id) {
        val initialSettings = EffectiveSettings(platform, initialGeneral, initialConsole, initialOverrides)
        val saveFile = withContext(Dispatchers.IO) {
            if (platform == com.reboy.core.Platform.N3DS) {
                app.saves.migrateLegacyN3dsSave(game, profile)
            }
            app.saves.saveFile(game, profile)
        }
        // Dernière version jouée sur le PC, s'il est allumé
        app.sync.beforeLaunch(saveHold, saveFile)
        val request = LaunchRequest(
            rom = game.uri,
            bios = app.bios.choice(platform, initialConsole),
            saveFile = saveFile,
            saveDirOverride = if (platform == com.reboy.core.Platform.N3DS) app.saves.platformSavesDir(platform) else null,
            settings = initialSettings,
        )
        withContext(Dispatchers.IO) { core.load(context, request) }
            .onSuccess {
                core.applySettings(settingsState.value)
                loaded = true
                loop.start()
            }
            .onFailure { loadError = it.message ?: "?" }
    }
    LaunchedEffect(effective, loaded) {
        if (loaded) withContext(Dispatchers.IO) { core.applySettings(effective) }
    }
    LaunchedEffect(effective.volume, remoteOn, general.remoteAudioOnPc) {
        // En mode Remote, le son sort du PC : le téléphone se tait (le son continue de rythmer le jeu)
        audio?.setVolume(if ((remoteOn || casting) && general.remoteAudioOnPc) 0f else effective.volume)
    }
    LaunchedEffect(effective.console.fastForwardSpeed) {
        loop.fastForwardSpeed = effective.console.fastForwardSpeed
    }
    LaunchedEffect(effective.gameSpeed) { loop.speed = effective.gameSpeed }
    // Mode Remote resté actif à la dernière partie : on se reconnecte tout seul au même PC
    LaunchedEffect(loaded) {
        if (!loaded || casting) return@LaunchedEffect
        val target = RemoteTarget.parse(app.settings.general.first().remoteLast) ?: return@LaunchedEffect
        if (target is RemoteTarget.Bluetooth && !hasBluetoothPermission(context)) return@LaunchedEffect
        withContext(Dispatchers.IO) { remote.connect(context, target) }
    }
    LaunchedEffect(paused) { loop.paused = paused }
    LaunchedEffect(core, paused) { if (!paused) MotionSensors(context, core).run() }
    LaunchedEffect(fastForward) { loop.fastForward = fastForward }
    LaunchedEffect(general.showFps) {
        while (general.showFps) { fps = loop.fps; drawnFps = renderer.drawnFps; delay(500) }
    }

    // ---- Mode fluidité : images intercalées et écran du téléphone à la bonne fréquence ----
    // Inutile quand l'image part vers le PC (qui reçoit celles du jeu) ou en avance rapide
    val fluidFps = if (casting || remoteOn) 0 else general.fluidity.fps
    val smoothing = fluidFps > 0 && !fastForward && !paused
    val pacer = remember(game.id) { FramePacer(renderer::onVsync) }
    DisposableEffect(pacer) { onDispose { pacer.release() } }
    LaunchedEffect(fluidFps, smoothing) {
        renderer.fluidTarget = if (smoothing) fluidFps else 0
        pacer.setTarget(if (smoothing) fluidFps else 0)
        glView?.requestRender()
    }
    DisposableEffect(fluidFps, glView) {
        val gl = glView
        val window = context.findActivity()?.window
        if (fluidFps == 0 || gl == null || window == null) return@DisposableEffect onDispose { }
        fun ask(modeId: Int) { window.attributes = window.attributes.apply { preferredDisplayModeId = modeId } }
        view.display?.let { ask(it.modeFor(fluidFps).modeId) }
        // Android 15 bride les jeux à 60 Hz tant qu'ils ne demandent pas plus pour leur surface d'affichage.
        // La surface est recréée à chaque retour dans l'appli : la demande est refaite à chaque fois.
        fun askSurface(rate: Float) {
            if (Build.VERSION.SDK_INT >= 30) runCatching {
                gl.holder.surface.takeIf { it.isValid }?.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
        }
        val callback = object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = askSurface(fluidFps.toFloat())
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        }
        gl.holder.addCallback(callback)
        askSurface(fluidFps.toFloat())
        onDispose {
            gl.holder.removeCallback(callback)
            askSurface(0f)
            ask(0)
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
                    lifecyclePaused = true; loop.paused = true; audio?.pause(); core.flushSave(); glView?.onPause(); app.sync.syncSoon()
                }
                Lifecycle.Event.ON_RESUME -> { lifecyclePaused = false; audio?.resume(); glView?.onResume() }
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

    // ---- Fin de partie : arrêt immédiat de l'UI, libération asynchrone hors du fil principal ----
    DisposableEffect(core) {
        onDispose {
            loop.requestStop()
            audio?.pause()
            val played = System.currentTimeMillis() - sessionStart
            val autoSave = loaded && settingsState.value.general.autoSaveOnExit && platform != com.reboy.core.Platform.N3DS
            val slot0 = if (autoSave) app.saves.stateFile(game, profile, 0) else null
            val thumbFile = if (autoSave) app.saves.stateThumbnail(game, profile, 0) else null
            app.appScope.launch(Dispatchers.IO) {
                loop.stop()
                remote.release()
                runCatching { core.flushSave() }
                if (slot0 != null && thumbFile != null && core.saveState(slot0)) {
                    runCatching { app.saves.writeThumbnail(thumbFile, loop.snapshot()) }
                }
                runCatching { core.release() }
                runCatching { audio?.release() }
                saveHold.close()
                app.sync.syncSoon()
                app.library.recordSession(game.id, played)
            }
        }
    }

    // ---- Manette physique ----
    val held = remember { mutableSetOf<Int>() }
    DisposableEffect(core, menuOpen, editingPad) {
        if (!menuOpen && !editingPad) {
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
                // Une même touche peut servir à deux boutons, sur des consoles différentes
                val keyMap = settingsState.value.keyMap
                val button = platform.buttons.firstOrNull { keyMap[it] == code } ?: return@handler false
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
    // Le stick d'une manette est celui de la N64, et son stick droit fait les boutons C
    RealSticks(
        active = platform == com.reboy.core.Platform.N64 && !menuOpen && !editingPad,
        left = core::setAnalog,
        right = core::setRightStick,
        key = { code, down ->
            val keyMap = settingsState.value.keyMap
            platform.buttons.firstOrNull { keyMap[it] == code }?.let { core.setButton(it, down) }
        },
    )
    BackHandler(enabled = menuOpen) { menuOpen = false }
    BackHandler(enabled = editingPad) {
        val done = padDraft ?: emptyMap()
        padDraft = null
        scope.launch { app.settings.updateConsole(platform) { it.copy(padLayout = done) } }
    }

    // En diffusion, la manette est sur le téléphone et pas sur l'image envoyée au PC
    val showPad = remember(general.autoVirtualPad) {
        !casting && (!general.autoVirtualPad || !InputHub.isGamepadConnected(context))
    }
    // En diffusion, le téléphone (manette) pilote la partie tant que le menu est fermé
    if (casting) {
        DisposableEffect(core, menuOpen, editingPad, loaded) {
            if (loaded && !menuOpen && !editingPad) {
                ReBoyCast.nativeGame = true
                ReBoyCast.setGame(
                    CastGame(
                        platform = platform,
                        setButton = { b, p -> core.setButton(b, p) },
                        touch = { x, y, p -> core.touch(x * resScale, y * resScale, p) },
                        openMenu = {
                            EmuButton.entries.forEach { core.setButton(it, false) }
                            menuOpen = true
                        },
                        toggleFastForward = { fastForward = !fastForward },
                        setAnalog = { x, y -> core.setAnalog(x, y) },
                        setRightStick = if (hasCStick) core::setRightStick else null,
                        bottomScreen = castBottom,
                        bottomVersion = castVersion,
                    ),
                )
            }
            onDispose {
                ReBoyCast.nativeGame = false
                ReBoyCast.setGame(null)
            }
        }
    }

    // En portrait, l'image du jeu se place entre les gâchettes et la manette tactile
    // au lieu d'être recouverte par les boutons (et l'écran tactile NDS reste accessible).
    val portrait = LocalConfiguration.current.orientation == Configuration.ORIENTATION_PORTRAIT
    val reservePadSpace = (showPad || editingPad) && portrait && !console.padOverlay

    // ---- Affichage ----
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        var area by remember { mutableStateOf(IntSize.Zero) }
        val ndsLayout = effective.ndsLayout(portrait)
        val frameW = baseW * resScale
        val frameH = platform.frameHeight * resScale
        val layoutParts = remember(area, effective.scale, ndsLayout, console.ndsSwapScreens, remoteOn, casting, frameW, frameH) {
            val size = Size(area.width.toFloat(), area.height.toFloat())
            when {
                area == IntSize.Zero -> emptyList()
                remoteOn -> computeRemoteLayout(platform, size, effective.scale, frameW, frameH)
                casting && platform.isDualScreen -> computeCastLayout(platform, size, effective.scale, frameW, frameH)
                else -> computeLayout(platform, size, effective.scale, ndsLayout, console.ndsSwapScreens, frameW, frameH)
            }
        }
        SideEffect {
            renderer.parts = layoutParts
            renderer.filter = effective.filter
            glView?.requestRender()
        }
        // Zone de l'image (réduite en portrait pour laisser la place à la manette tactile)
        Box(
            Modifier
                .fillMaxSize()
                .then(
                    if (reservePadSpace) {
                        Modifier.safeDrawingPadding().padding(
                            top = virtualPadTopHeight(platform, console.padSize),
                            bottom = virtualPadBottomHeight(platform, console.padSize),
                        )
                    } else Modifier,
                )
                .onSizeChanged { area = it },
        ) {
        // Image de la console : OpenGL + filtres graphiques (voir GameRenderer)
        AndroidView(
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    val gles = (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).deviceConfigurationInfo.reqGlEsVersion
                    renderer.glVersion = if (gles >= 0x30000) 3 else 2
                    setEGLContextClientVersion(renderer.glVersion)
                    setRenderer(renderer)
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    renderer.view = this
                    glView = this
                }
            },
            modifier = Modifier.fillMaxSize(),
        )
        // Écran tactile de la NDS
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(platform, layoutParts) {
                    if (!platform.isDualScreen) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val part = layoutParts.firstOrNull { it.isTouchScreen && it.dst.contains(down.position) }
                            ?: return@awaitEachGesture
                        fun send(pos: Offset, pressed: Boolean) {
                            val x = (part.src.left + (pos.x - part.dst.left) / part.dst.width * part.src.width).toInt()
                                .coerceIn(part.src.left.toInt(), part.src.right.toInt() - 1)
                            val y = (part.src.top + (pos.y - part.dst.top) / part.dst.height * part.src.height).toInt()
                                .coerceIn(part.src.top.toInt(), part.src.bottom.toInt() - 1)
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
        )
        }

        // GBA / GBC en mode Remote : l'image est sur le PC, le téléphone n'est plus que la manette
        (remoteState as? RemoteSession.State.Connected)?.let { st ->
            if (!platform.isDualScreen && !menuOpen && !editingPad) {
                RemoteBanner(st, Modifier.align(Alignment.Center))
            }
        }

        if ((showPad || editingPad) && !menuOpen && !keyboardOpen) {
            VirtualGamepad(
                layout = padDraft ?: console.padLayout,
                portrait = portrait,
                editing = editingPad,
                onLayoutChange = { padDraft = it },
                onEditDone = {
                    val done = padDraft ?: emptyMap()
                    padDraft = null
                    scope.launch { app.settings.updateConsole(platform) { it.copy(padLayout = done) } }
                },
                platform = platform,
                opacity = console.padOpacity / 100f,
                sizePercent = console.padSize,
                vibration = general.vibration,
                fastForward = fastForward,
                skin = console.padSkin,
                onButton = { b, p -> core.setButton(b, p) },
                onFastForward = { fastForward = !fastForward },
                onAnalog = { x, y -> core.setAnalog(x, y) },
                onRightStick = if (hasCStick) core::setRightStick else null,
                onKey = { code, down -> core.sendKey(code, code, down) },
            )
        }

        if (!menuOpen && !editingPad && !casting) { // en diffusion, le menu s'ouvre depuis le téléphone
            Column(Modifier.align(Alignment.TopCenter).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = { menuOpen = true },
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)),
                ) { Icon(Icons.Filled.Menu, stringResource(R.string.ingame_menu), tint = Color.White) }
                if (platform == com.reboy.core.Platform.RPGM) {
                    IconButton(
                        onClick = { keyboardOpen = !keyboardOpen },
                        modifier = Modifier.background(
                            if (keyboardOpen) Color.White.copy(alpha = 0.28f) else Color.Black.copy(alpha = 0.45f),
                            RoundedCornerShape(50),
                        ),
                    ) { Icon(Icons.Filled.Keyboard, stringResource(R.string.rpgm_keyboard), tint = Color.White) }
                }
                if (!remoteOn) FluidityButton(general.fluidity, fluidityOpen) { fluidityOpen = !fluidityOpen }
            }
            if (fluidityOpen && !remoteOn) FluidityPicker(general.fluidity) { f ->
                fluidityOpen = false
                scope.launch { app.settings.updateGeneral { it.copy(fluidity = f) } }
            }
            }
        }

        if (keyboardOpen && platform == com.reboy.core.Platform.RPGM && !menuOpen) {
            TypingOverlay(
                onSendText = { text, pressEnter ->
                    scope.launch(Dispatchers.IO) {
                        core.typeText(text)
                        if (pressEnter) {
                            core.sendKey(13, 13, true)
                            Thread.sleep(60)
                            core.sendKey(13, 13, false)
                        }
                    }
                },
                onSpecialKey = { keyCode, unicode ->
                    scope.launch(Dispatchers.IO) {
                        core.sendKey(keyCode, unicode, true)
                        Thread.sleep(60)
                        core.sendKey(keyCode, unicode, false)
                    }
                },
                onClose = { keyboardOpen = false },
            )
        }

        if (general.showFps) {
            Text(
                if (smoothing) stringResource(R.string.fluidity_counter, drawnFps, fps) else "$fps FPS",
                color = Color.White,
                modifier = Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(start = 90.dp, top = 8.dp),
            )
        }

        if (core.info.isPlaceholder && !menuOpen) {
            Text(
                stringResource(R.string.test_engine_banner, platform.plannedEngine),
                color = ReBoyColors.Muted,
                modifier = Modifier.align(Alignment.Center).padding(top = 220.dp),
            )
        }

        if (!loaded && loadError == null) {
            CircularProgressIndicator(color = Color.White, modifier = Modifier.align(Alignment.Center))
            // Fan game RPG Maker : premier lancement, le dossier du jeu est recopié (peut prendre quelques minutes)
            val copy by RpgMakerFiles.progress.collectAsStateWithLifecycle()
            copy?.let { (done, total) ->
                val mb = 1024 * 1024
                val percent = if (total > 0) (done * 100 / total).toInt() else 0
                Text(
                    stringResource(R.string.rpgm_copying, percent, (done / mb).toInt(), (total / mb).toInt()),
                    color = Color.White,
                    modifier = Modifier.align(Alignment.Center).padding(top = 96.dp, start = 24.dp, end = 24.dp),
                )
            }
        }

        loadError?.let {
            Text(stringResource(R.string.load_error, it), color = Color.White, modifier = Modifier.align(Alignment.Center))
        }

        if (menuOpen) {
            InGameMenu(
                game = game,
                profile = profile,
                general = general,
                remote = remote,
                showRemote = !casting,
                onResume = { menuOpen = false },
                onSaveState = { slot ->
                    val ok = core.saveState(app.saves.stateFile(game, profile, slot))
                    if (ok) scope.launch { app.saves.writeThumbnail(app.saves.stateThumbnail(game, profile, slot), loop.snapshot()) }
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
                        app.saves.writeThumbnail(file, loop.snapshot())
                        Toast.makeText(context, R.string.screenshot_saved, Toast.LENGTH_SHORT).show()
                    }
                },
                onEditPad = { padDraft = console.padLayout; menuOpen = false },
                onReset = { core.reset(); menuOpen = false },
                onQuit = { menuOpen = false; onExit() },
            )
        }
    }
}

/** Clavier pour écrire dans un jeu RPG Maker, ou sur ReBoy PC en mode ReboyRemote. */
@Composable
internal fun TypingOverlay(
    onSendText: (String, Boolean) -> Unit,
    onSpecialKey: (Int, Int) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(80)
        runCatching { focus.requestFocus() }
    }
    BackHandler(enabled = true) { onClose() }
    Box(Modifier.fillMaxSize().imePadding()) {
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xEE12141A), RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp))
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.rpgm_keyboard_hint),
                    color = ReBoyColors.Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Filled.Close, stringResource(R.string.cancel), tint = Color.White)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(stringResource(R.string.rpgm_keyboard_placeholder), color = ReBoyColors.Muted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = Color.White,
                        unfocusedBorderColor = ReBoyColors.Line,
                        cursorColor = Color.White,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        if (text.isNotEmpty()) { onSendText(text, false); text = "" }
                        else onSpecialKey(13, 13)
                    }),
                    modifier = Modifier.weight(1f).focusRequester(focus),
                )
                Button(
                    onClick = {
                        if (text.isNotEmpty()) { onSendText(text, false); text = "" }
                        else onSpecialKey(13, 13)
                    },
                ) {
                    Icon(Icons.Filled.Send, stringResource(R.string.rpgm_keyboard_send))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.rpgm_keyboard_send))
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onSpecialKey(8, 8) }) { Text("⌫", color = Color.White, fontSize = 16.sp) }
                TextButton(onClick = { onSpecialKey(32, 32) }) { Text("SPACE", color = Color.White, fontSize = 12.sp) }
                TextButton(onClick = { onSpecialKey(13, 13) }) { Text("↵ OK", color = Color.White, fontSize = 12.sp) }
                TextButton(onClick = { onSpecialKey(27, 27) }) { Text("ESC", color = Color.White, fontSize = 12.sp) }
                TextButton(onClick = { onSpecialKey(9, 9) }) { Text("TAB", color = Color.White, fontSize = 12.sp) }
            }
        }
    }
}

/** Réduit une zone de l'image haute résolution (2×–4×) vers 1× pour ReBoy Remote / la diffusion PC. */
private fun downsample(src: IntArray, srcW: Int, srcStartY: Int, dst: IntArray, dstW: Int, dstH: Int, factor: Int) {
    for (y in 0 until dstH) {
        val srcRow = (srcStartY + y * factor) * srcW
        val dstRow = y * dstW
        for (x in 0 until dstW) dst[dstRow + x] = src[srcRow + x * factor]
    }
}
