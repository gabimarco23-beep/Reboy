package com.reboy.remote

import android.app.Presentation
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.reboy.core.EmuButton
import com.reboy.core.Platform
import com.reboy.input.InputHub
import com.reboy.ui.navigation.ReBoyNavHost
import com.reboy.ui.theme.ReBoyTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import java.text.Normalizer

/** true quand l'interface est affichée sur le PC (écran virtuel), et non sur le téléphone. */
val LocalCastScreen = staticCompositionLocalOf { false }

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private object KeyboardInputMode : InputModeManager {
    override val inputMode: InputMode get() = InputMode.Keyboard
    override fun requestInputMode(inputMode: InputMode): Boolean = inputMode == InputMode.Keyboard
}

/** NDS et 3DS : dernière image de l'écran du bas, à montrer sur le téléphone. Lue et écrite sous son verrou. */
class CastBottom {
    var pixels = IntArray(0)
        private set
    /** 1 = définition d'origine de la console. */
    var scale = 1
        private set
    @Volatile var version = 0L
        private set

    @Synchronized fun write(width: Int, height: Int, scale: Int, fill: (IntArray, Int) -> Unit) {
        val size = width * height * scale * scale
        if (pixels.size != size) pixels = IntArray(size)
        this.scale = scale
        fill(pixels, scale)
        version++
    }
}

/** Définition de l'écran du bas pour un jeu calculé en [scale] fois : un téléphone n'en montre pas plus de 4 ou 5. */
fun castBottomScale(scale: Int): Int = (minOf(scale, 5) downTo 1).first { scale % it == 0 }

/** Partie en cours pendant la diffusion : le téléphone (manette) la pilote directement. */
class CastGame(
    val platform: Platform,
    val setButton: (EmuButton, Boolean) -> Unit,
    /** Écran tactile NDS, en pixels de l'écran du bas (256 × 192). */
    val touch: (Int, Int, Boolean) -> Unit,
    val openMenu: () -> Unit,
    val toggleFastForward: () -> Unit,
    /** Stick analogique / Circle Pad 3DS (-1 à 1). */
    val setAnalog: (Float, Float) -> Unit = { _, _ -> },
    /** Stick C de la New 3DS ; null = pas de stick C. */
    val setRightStick: ((Float, Float) -> Unit)? = null,
    val bottomScreen: CastBottom? = null,
    /** Clavier du jeu ; null = il n'en a pas. */
    val typeText: ((String) -> Unit)? = null,
    /** Une touche du clavier : son code, enfoncée ou non. */
    val sendKey: (Int, Boolean) -> Unit = { _, _ -> },
)

/**
 * Diffusion de tout ReBoy sur le PC (accueil, menus, paramètres et jeux).
 *
 * L'appli est dessinée sur un écran virtuel Android (960 × 540) au lieu de l'écran du téléphone ;
 * chaque image de cet écran part vers ReBoy Remote sur le PC. Le téléphone affiche à la place une
 * manette : hors jeu elle sert à naviguer (A = valider, B = retour), en jeu elle joue directement
 * (et pour la NDS, l'écran tactile du bas reste sur le téléphone).
 */
object ReBoyCast {
    const val WIDTH = 960
    const val HEIGHT = 540
    private const val DPI = 160

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Connexion au PC : image de l'écran virtuel + son des jeux ; le clavier du PC pilote comme la manette. */
    val session = RemoteSession(
        kind = 3, width = WIDTH, height = HEIGHT, gameTitle = "ReBoy",
        buttons = EmuButton.entries,
        onPcButton = { b, p -> main.post { button(b, p) } },
        onPcStick = { x, y -> main.post { _game.value?.setAnalog?.invoke(x, y) } },
    )

    private val _active = MutableStateFlow(false)
    /** true pendant la diffusion : l'appli est sur le PC, le téléphone montre la manette. */
    val active: StateFlow<Boolean> = _active.asStateFlow()

    private val _game = MutableStateFlow<CastGame?>(null)
    val game: StateFlow<CastGame?> = _game.asStateFlow()

    /**
     * Une partie est en cours, menu fermé, et le PC est ReBoy PC : l'image du jeu part seule, à sa définition
     * d'origine, au lieu de celle de l'écran virtuel.
     */
    @Volatile var nativeGame = false

    private val _editingPad = MutableStateFlow(false)
    /** Le joueur déplace les touches sur le téléphone ; la partie attend. */
    val editingPad: StateFlow<Boolean> = _editingPad.asStateFlow()

    fun editPad(on: Boolean) {
        _editingPad.value = on
    }

    private var activity: ComponentActivity? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var presentation: CastPresentation? = null
    private var composeView: ComposeView? = null
    private var watch: Job? = null

    /** Se connecte au PC puis y déplace l'appli. Renvoie true si la diffusion a démarré. */
    suspend fun start(activity: ComponentActivity, target: RemoteTarget): Boolean {
        withContext(Dispatchers.IO) { session.connect(activity, target) }
        if (!session.isConnected) return false
        show(activity)
        // Connexion perdue : l'appli revient sur le téléphone
        watch?.cancel()
        watch = scope.launch {
            session.state.collect { if (it !is RemoteSession.State.Connected && _active.value) stop() }
        }
        return true
    }

    private fun show(activity: ComponentActivity) {
        hide()
        this.activity = activity
        val t = HandlerThread("ReBoy-cast").apply { start() }
        thread = t
        val r = ImageReader.newInstance(WIDTH, HEIGHT, PixelFormat.RGBA_8888, 2)
        reader = r
        r.setOnImageAvailableListener({ ir ->
            val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            try {
                if (nativeGame && session.fullColor) return@setOnImageAvailableListener
                val plane = image.planes[0]
                val ints = plane.buffer.order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
                val stride = plane.rowStride / 4
                session.submitFrame { dst ->
                    for (y in 0 until HEIGHT) {
                        ints.position(y * stride)
                        ints.get(dst, y * WIDTH, WIDTH)
                    }
                    // Mémoire R, G, B, A → entier 0xAABBGGRR ; on veut 0xAARRGGBB
                    for (i in dst.indices) {
                        val v = dst[i]
                        dst[i] = (v and 0xFF00FF00.toInt()) or ((v and 0xFF) shl 16) or ((v ushr 16) and 0xFF)
                    }
                }
            } finally {
                image.close()
            }
        }, Handler(t.looper))
        val dm = activity.getSystemService(DisplayManager::class.java)
        val vd = dm.createVirtualDisplay(
            "ReBoy Remote", WIDTH, HEIGHT, DPI, r.surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        )
        display = vd
        presentation = CastPresentation(activity, vd.display).also { it.show() }
        _active.value = true
    }

    /** Arrête la diffusion : l'appli revient sur l'écran du téléphone. */
    fun stop() {
        watch?.cancel()
        watch = null
        hide()
        session.disconnect()
    }

    private fun hide() {
        _active.value = false
        _game.value = null
        _editingPad.value = false
        nativeGame = false
        runCatching { presentation?.dismiss() }
        presentation = null
        composeView = null
        display?.release()
        display = null
        reader?.close()
        reader = null
        thread?.quitSafely()
        thread = null
        activity = null
    }

    /** Appelé par l'écran de jeu (sur le PC) quand une partie peut être pilotée, null sinon. */
    fun setGame(game: CastGame?) {
        _game.value = game
    }

    // ---- Manette du téléphone / clavier du PC ----

    /** Une touche de la manette du téléphone (ou du clavier du PC). Fil principal. */
    fun button(b: EmuButton, pressed: Boolean) {
        val g = _game.value
        if (g != null) {
            g.setButton(b, pressed)
            return
        }
        val code = when (b) {
            EmuButton.UP -> KeyEvent.KEYCODE_DPAD_UP
            EmuButton.DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
            EmuButton.LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
            EmuButton.RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
            EmuButton.A -> KeyEvent.KEYCODE_BUTTON_A
            EmuButton.B -> KeyEvent.KEYCODE_BUTTON_B
            EmuButton.X -> KeyEvent.KEYCODE_BUTTON_X
            EmuButton.Y -> KeyEvent.KEYCODE_BUTTON_Y
            EmuButton.L -> KeyEvent.KEYCODE_BUTTON_L1
            EmuButton.R -> KeyEvent.KEYCODE_BUTTON_R1
            EmuButton.ZL -> KeyEvent.KEYCODE_BUTTON_L2
            EmuButton.ZR -> KeyEvent.KEYCODE_BUTTON_R2
            EmuButton.L3 -> KeyEvent.KEYCODE_BUTTON_THUMBL
            EmuButton.R3 -> KeyEvent.KEYCODE_BUTTON_THUMBR
            EmuButton.START -> KeyEvent.KEYCODE_BUTTON_START
            EmuButton.SELECT -> KeyEvent.KEYCODE_BUTTON_SELECT
            EmuButton.C_UP, EmuButton.C_DOWN, EmuButton.C_LEFT, EmuButton.C_RIGHT -> return
        }
        key(code, pressed)
    }

    /** Envoie une touche à l'interface affichée sur le PC (répétition comprise : [repeat] > 0). */
    fun key(code: Int, pressed: Boolean, repeat: Int = 0) {
        val now = SystemClock.uptimeMillis()
        dispatchKey(KeyEvent(now, now, if (pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, code, repeat))
    }

    /** Texte tapé sur le téléphone, pour l'interface affichée sur le PC. */
    fun type(text: String) {
        val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (c in text) {
            // Une lettre accentuée que le clavier d'Android ignore perd son accent
            val events = keys.getEvents(charArrayOf(c))
                ?: keys.getEvents(charArrayOf(Normalizer.normalize(c.toString(), Normalizer.Form.NFD)[0])) ?: continue
            events.forEach(::dispatchKey)
        }
    }

    /** Touche à part du texte : 8 effacer, 9 tabulation, 13 Entrée, 27 Échap, 32 espace. */
    fun special(code: Int) {
        val g = _game.value
        if (g != null) {
            scope.launch {
                g.sendKey(code, true)
                delay(60)
                g.sendKey(code, false)
            }
            return
        }
        val key = when (code) {
            8 -> KeyEvent.KEYCODE_DEL
            9 -> KeyEvent.KEYCODE_TAB
            13 -> KeyEvent.KEYCODE_ENTER
            27 -> KeyEvent.KEYCODE_BACK
            else -> KeyEvent.KEYCODE_SPACE
        }
        key(key, true)
        key(key, false)
    }

    /**
     * Même traitement que MainActivity pour une manette physique : écran de jeu et raccourcis d'abord,
     * puis A = valider, B = retour, le reste va à l'interface (déplacement du focus).
     */
    fun dispatchKey(event: KeyEvent): Boolean {
        InputHub.interceptor?.let { if (it(event)) return true }
        InputHub.shortcuts?.let { if (it(event)) return true }
        val code = when (event.keyCode) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_DPAD_CENTER
            KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BACK -> KeyEvent.KEYCODE_BACK
            else -> event.keyCode
        }
        val e = KeyEvent(event.downTime, event.eventTime, event.action, code, event.repeatCount, event.metaState)
        // Une fenêtre ouverte par-dessus l'interface (boîte de dialogue : profil, renommer, mise à jour…)
        // reçoit les touches à la place de l'écran principal, retour compris (il la ferme).
        val top = topWindow()
        if (top != null && top !== presentation?.window?.decorView) {
            if (code == KeyEvent.KEYCODE_BACK) return top.dispatchKeyEvent(e)
            val inner = findCompose(top) ?: return top.dispatchKeyEvent(e)
            focus(inner)
            if (inner.isInTouchMode) inner.requestFocusFromTouch()
            return inner.dispatchKeyEvent(e)
        }
        if (code == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_UP) back()
            return true
        }
        val target = focusCompose() ?: return false
        return target.dispatchKeyEvent(e)
    }

    /**
     * Compose ne traite les touches que si sa vue interne (AndroidComposeView, l'enfant de la
     * ComposeView) a le focus. L'écran virtuel n'est jamais touché : on lui donne le focus nous-mêmes.
     */
    private fun focusCompose(): android.view.View? {
        val inner = composeView?.let { findCompose(it) } ?: return null
        focus(inner)
        return inner
    }

    private fun focus(v: android.view.View) {
        if (!v.isFocused) {
            v.isFocusable = true
            v.isFocusableInTouchMode = true
            v.requestFocus()
        }
    }

    /** La vue interne de Compose (AndroidComposeView) sous [root]. */
    private fun findCompose(root: android.view.View): android.view.View? {
        if (root.javaClass.name.endsWith("AndroidComposeView")) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) findCompose(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    /** Fenêtre la plus haute affichée sur l'écran du PC (la dernière ouverte). */
    private fun topWindow(): android.view.View? {
        val id = display?.display?.displayId ?: return null
        return runCatching {
            android.view.inspector.WindowInspector.getGlobalWindowViews()
                .lastOrNull { it.isAttachedToWindow && it.isShown && it.display?.displayId == id }
        }.getOrNull()
    }

    /** Retour : géré par la navigation de l'interface. Jamais de fermeture de l'appli depuis la manette. */
    private fun back() {
        val dispatcher = activity?.onBackPressedDispatcher ?: return
        if (dispatcher.hasEnabledCallbacks()) dispatcher.onBackPressed()
    }

    /** Fenêtre posée sur l'écran virtuel : toute l'appli ReBoy, comme sur le téléphone. */
    private class CastPresentation(private val owner: ComponentActivity, display: Display) : Presentation(owner, display) {
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            setCancelable(false)
            val view = ComposeView(context).apply {
                setContent {
                    CompositionLocalProvider(
                        LocalCastScreen provides true,
                        LocalOnBackPressedDispatcherOwner provides owner,
                        LocalActivityResultRegistryOwner provides owner,
                        // L'écran du PC n'est jamais touché : Android le croit en « mode tactile », où les
                        // boutons refusent la sélection à la croix. On force le mode manette / clavier.
                        LocalInputModeManager provides KeyboardInputMode,
                    ) {
                        ReBoyTheme { ReBoyNavHost() }
                    }
                }
            }
            // Identifiant propre à cette vue : Compose range sa sauvegarde d'état sous l'identifiant de
            // la ComposeView ; sans lui, la clé serait la même que celle de l'écran du téléphone
            // (« SaveableStateRegistry:-1 ») et Android refuse la deuxième : l'appli plantait.
            view.id = android.view.View.generateViewId()
            setContentView(view)
            window?.decorView?.let { decor ->
                decor.setViewTreeLifecycleOwner(owner)
                decor.setViewTreeViewModelStoreOwner(owner)
                decor.setViewTreeSavedStateRegistryOwner(owner)
                decor.setViewTreeOnBackPressedDispatcherOwner(owner)
            }
            composeView = view
            view.post { focusCompose() }
        }

        @Deprecated("Remplacé par OnBackPressedDispatcher, gardé pour les anciennes versions d'Android")
        override fun onBackPressed() {
            // Ne jamais fermer la fenêtre du PC : le retour va à la navigation de l'interface
            if (owner.onBackPressedDispatcher.hasEnabledCallbacks()) owner.onBackPressedDispatcher.onBackPressed()
        }
    }
}
