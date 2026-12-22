package com.reboy.ui.navigation

import android.net.Uri
import com.reboy.ui.components.findActivity
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.reboy.ReBoyApp
import com.reboy.remote.LocalCastScreen
import com.reboy.data.GeneralSettings
import com.reboy.data.StartInterface
import com.reboy.ui.components.LocalUiSounds
import com.reboy.ui.game.GameScreen
import com.reboy.ui.onboarding.OnboardingScreen
import com.reboy.ui.reboy.ReBoyModeScreen
import com.reboy.ui.settings.SettingsScreen
import com.reboy.ui.simple.SimpleHomeScreen
import com.reboy.ui.splash.SplashScreen
import com.reboy.ui.sync.SyncConflictPrompt
import com.reboy.update.UpdateDialog

object Routes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val SIMPLE = "simple"
    const val REBOY = "reboy"
    const val SETTINGS = "settings?section={section}&gameId={gameId}&immersive={immersive}"
    const val GAME = "game/{gameId}"

    fun settings(section: String? = null, gameId: String? = null, immersive: Boolean = false) =
        "settings?section=${section.orEmpty()}&gameId=${Uri.encode(gameId.orEmpty())}&immersive=$immersive"

    fun game(gameId: String) = "game/${Uri.encode(gameId)}"
}

@Composable
fun rememberApp(): ReBoyApp = LocalContext.current.applicationContext as ReBoyApp

@Composable
fun ReBoyNavHost(nav: NavHostController = rememberNavController()) {
    val app = rememberApp()
    val general by app.settings.general.collectAsStateWithLifecycle(GeneralSettings())
    val casting = LocalCastScreen.current

    // Plein écran (barres Android masquées) en mode ReBoy et en jeu, barres visibles ailleurs.
    // Géré ici, d'après l'écran courant, pour ne pas dépendre de l'ordre de fermeture des écrans.
    val view = LocalView.current
    val route = nav.currentBackStackEntryAsState().value?.destination?.route
    LaunchedEffect(route) {
        if (casting) return@LaunchedEffect // écran du PC : ne pas toucher aux barres du téléphone
        val window = view.context.findActivity()?.window ?: return@LaunchedEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (route == Routes.REBOY || route == Routes.GAME) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else if (route != null) {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    CompositionLocalProvider(LocalUiSounds provides general.uiSounds) {
        NavHost(navController = nav, startDestination = Routes.SPLASH) {
            composable(Routes.SPLASH) {
                SplashScreen(onFinished = { settings ->
                    val next = when {
                        !settings.onboardingDone -> Routes.ONBOARDING
                        // Sur l'écran du PC, toujours le mode ReBoy (fait pour la manette)
                        casting || settings.startInterface == StartInterface.REBOY -> Routes.REBOY
                        else -> Routes.SIMPLE
                    }
                    nav.navigate(next) { popUpTo(Routes.SPLASH) { inclusive = true } }
                })
            }
            composable(Routes.ONBOARDING) {
                OnboardingScreen(onDone = { start ->
                    nav.navigate(if (start == StartInterface.REBOY) Routes.REBOY else Routes.SIMPLE) {
                        popUpTo(Routes.ONBOARDING) { inclusive = true }
                    }
                })
            }
            composable(Routes.SIMPLE) {
                SimpleHomeScreen(
                    onPlay = { nav.navigate(Routes.game(it.id)) },
                    onOpenSettings = { section, gameId -> nav.navigate(Routes.settings(section, gameId)) },
                    onReBoyMode = { nav.navigate(Routes.REBOY) { popUpTo(Routes.SIMPLE) { inclusive = true } } },
                )
            }
            composable(Routes.REBOY) {
                ReBoyModeScreen(
                    onPlay = { nav.navigate(Routes.game(it.id)) },
                    onExitMode = { nav.navigate(Routes.SIMPLE) { popUpTo(Routes.REBOY) { inclusive = true } } },
                )
            }
            composable(
                Routes.SETTINGS,
                arguments = listOf(
                    navArgument("section") { type = NavType.StringType; defaultValue = "" },
                    navArgument("gameId") { type = NavType.StringType; defaultValue = "" },
                    navArgument("immersive") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                SettingsScreen(
                    initialSection = entry.arguments?.getString("section").orEmpty(),
                    gameId = entry.arguments?.getString("gameId")?.ifBlank { null },
                    immersive = entry.arguments?.getBoolean("immersive") ?: false,
                    onBack = { nav.popBackStack() },
                )
            }
            composable(Routes.GAME, arguments = listOf(navArgument("gameId") { type = NavType.StringType })) { entry ->
                GameScreen(
                    gameId = entry.arguments?.getString("gameId").orEmpty(),
                    onExit = { nav.popBackStack() },
                )
            }
        }
        // Fenêtre « Mise à jour disponible », jamais par-dessus une partie en cours ni l'écran de démarrage
        if (route != null && route != Routes.GAME && route != Routes.SPLASH) UpdateDialog()
        // Sauvegarde qui a avancé sur le téléphone et sur le PC
        if (route != null && route != Routes.SPLASH) SyncConflictPrompt(inGame = route == Routes.GAME)
    }
}
