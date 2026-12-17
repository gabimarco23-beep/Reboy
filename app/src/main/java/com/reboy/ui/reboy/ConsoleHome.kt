package com.reboy.ui.reboy

import android.net.Uri
import android.view.SoundEffectConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.reboy.R
import com.reboy.core.Game
import com.reboy.core.Platform
import com.reboy.ui.components.CartridgeCard
import com.reboy.ui.components.CartridgeShape
import com.reboy.ui.components.LocalUiSounds
import com.reboy.ui.components.PixelFont
import com.reboy.ui.components.PixelPageIndicator
import com.reboy.ui.components.PlatformChip
import com.reboy.ui.components.formatPlayTime
import com.reboy.ui.components.rememberUriImage
import com.reboy.ui.theme.PixelTitle
import com.reboy.ui.theme.ReBoyColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

/** Une icône du dock système en bas de l'accueil. */
data class DockItem(val icon: ImageVector, val label: String, val onClick: () -> Unit)

/** Ordre d'affichage : derniers jeux lancés d'abord, puis par nom. */
fun carouselOrder(games: List<Game>, filter: Platform?): List<Game> =
    games.filter { filter == null || it.platform == filter }
        .sortedWith(compareByDescending<Game> { it.lastPlayed }.thenBy { it.title.lowercase() })

/**
 * Accueil du mode ReBoy : un carrousel horizontal de cartouches.
 * Glisser au doigt ou flèches gauche / droite à la manette ; A = jouer, Y ou appui long = options,
 * L / R = changer de console, bas = dock système.
 */
@Composable
fun ConsoleHome(
    games: List<Game>,
    filter: Platform?,
    onFilter: (Platform?) -> Unit,
    onPlay: (Game) -> Unit,
    onDetails: (Game) -> Unit,
    onAddGames: () -> Unit,
    onFocusedGame: (Game?) -> Unit,
    dock: List<DockItem>,
    takeFocus: Boolean,
    /** Écran bas (téléphone en paysage) : onglets dans la barre du haut, dock et titre réduits. */
    short: Boolean = false,
    compact: Boolean = false,
    /** Saut demandé par L / R : (pas, numéro de demande). */
    jump: Pair<Int, Int> = 0 to 0,
) {
    val carouselFocus = remember { FocusRequester() }
    val dockFocus = remember { FocusRequester() }
    val list = remember(games, filter) { carouselOrder(games, filter) }
    val lastPlayedId = remember(games) { games.filter { it.lastPlayed > 0 }.maxByOrNull { it.lastPlayed }?.id }

    LaunchedEffect(takeFocus, list.isEmpty()) {
        if (takeFocus) {
            delay(50)
            runCatching { if (list.isNotEmpty()) carouselFocus.requestFocus() else dockFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize()) {

        key(filter) {
            val pager = rememberPagerState { list.size }
            val scope = rememberCoroutineScope()
            val view = LocalView.current
            val sounds = LocalUiSounds.current
            var focused by remember { mutableStateOf(false) }

            // Son de déplacement et jeu mis en avant
            LaunchedEffect(pager, list) {
                snapshotFlow { pager.currentPage }.distinctUntilChanged().collect { onFocusedGame(list.getOrNull(it)) }
            }
            LaunchedEffect(pager) {
                snapshotFlow { pager.currentPage }.distinctUntilChanged().drop(1).collect {
                    if (sounds) view.playSoundEffect(SoundEffectConstants.CLICK)
                }
            }

            // L / R : saut de plusieurs jeux
            LaunchedEffect(jump) {
                if (jump.second != 0 && list.isNotEmpty()) {
                    pager.animateScrollToPage((pager.targetPage + jump.first).coerceIn(0, list.lastIndex))
                }
            }

            // Entrée en cascade quand la liste change
            val enter = remember { Animatable(0f) }
            LaunchedEffect(Unit) { enter.animateTo(1f, spring(dampingRatio = 0.75f, stiffness = Spring.StiffnessLow)) }

            val currentGame by rememberUpdatedState(list.getOrNull(pager.currentPage))

            BoxWithConstraints(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .focusRequester(carouselFocus)
                    .focusProperties { down = dockFocus }
                    .onFocusChanged { focused = it.isFocused }
                    .onPreviewKeyEvent { e ->
                        if (e.type != KeyEventType.KeyDown || list.isEmpty()) return@onPreviewKeyEvent false
                        when (e.key) {
                            Key.DirectionLeft -> {
                                val t = (pager.targetPage - 1).coerceAtLeast(0)
                                scope.launch { pager.animateScrollToPage(t, animationSpec = tween(260, easing = FastOutSlowInEasing)) }
                                true
                            }
                            Key.DirectionRight -> {
                                val t = (pager.targetPage + 1).coerceAtMost(list.lastIndex)
                                scope.launch { pager.animateScrollToPage(t, animationSpec = tween(260, easing = FastOutSlowInEasing)) }
                                true
                            }
                            Key.ButtonA, Key.Enter, Key.DirectionCenter, Key.NumPadEnter -> { currentGame?.let(onPlay); true }
                            Key.ButtonY, Key.ButtonX -> { currentGame?.let(onDetails); true }
                            Key.DirectionDown -> { runCatching { dockFocus.requestFocus() }; true }
                            else -> false
                        }
                    }
                    .focusable(),
                contentAlignment = Alignment.Center,
            ) {
                if (list.isEmpty()) {
                    EmptyCartridge(onAddGames)
                } else {
                val cardW = minOf(maxHeight / 1.42f, maxWidth * 0.62f, 340.dp)
                val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
                    0.55f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Reverse), label = "pulse",
                )
                HorizontalPager(
                    state = pager,
                    pageSize = PageSize.Fixed(cardW),
                    contentPadding = PaddingValues(horizontal = (maxWidth - cardW) / 2),
                    pageSpacing = 4.dp,
                    beyondViewportPageCount = 3,
                    key = { list[it].id },
                    modifier = Modifier.fillMaxSize(),
                    verticalAlignment = Alignment.CenterVertically,
                ) { page ->
                    val game = list[page]
                    val onTap by rememberUpdatedState {
                        runCatching { carouselFocus.requestFocus() }
                        if (pager.currentPage == page) onPlay(game)
                        else scope.launch { pager.animateScrollToPage(page) }
                    }
                    val onLong by rememberUpdatedState { onDetails(game) }
                    Box(
                        Modifier
                            .width(cardW)
                            .graphicsLayer {
                                val offset = (pager.currentPage - page) + pager.currentPageOffsetFraction
                                val dist = offset.absoluteValue.coerceAtMost(2f)
                                val near = dist.coerceAtMost(1f)
                                val s = lerp(1f, 0.8f, near) - (dist - near) * 0.06f
                                scaleX = s
                                scaleY = s
                                rotationY = offset.coerceIn(-1.5f, 1.5f) * 16f
                                cameraDistance = 14f * density
                                alpha = lerp(1f, 0.42f, near) * enter.value
                                translationY = (1f - enter.value) * (120.dp.toPx() + dist * 60.dp.toPx()) + near * 14.dp.toPx()
                            }
                            .drawBehind {
                                val offset = (pager.currentPage - page) + pager.currentPageOffsetFraction
                                val glow = (1f - offset.absoluteValue).coerceIn(0f, 1f) * (if (focused) pulse else 0.5f)
                                if (glow > 0f) {
                                    drawCircle(
                                        Brush.radialGradient(
                                            listOf(Color.White.copy(alpha = 0.22f * glow), Color.Transparent),
                                            center = center,
                                            radius = size.maxDimension * 0.85f,
                                        ),
                                        radius = size.maxDimension * 0.85f,
                                        center = center,
                                    )
                                }
                            }
                            .pointerInput(game.id) {
                                detectTapGestures(onTap = { onTap() }, onLongPress = { onLong() })
                            },
                    ) {
                        val highlight by animateFloatAsState(
                            if (pager.currentPage == page && focused) 1f else if (pager.currentPage == page) 0.6f else 0f,
                            label = "hl",
                        )
                        CartridgeCard(
                            game,
                            Modifier.fillMaxWidth(),
                            highlight = highlight,
                            badge = if (game.id == lastPlayedId) stringResource(R.string.resume).uppercase() else null,
                        )
                    }
                }
                }
            }

            // Titre du jeu sélectionné, qui glisse dans le sens du défilement
            AnimatedContent(
                targetState = pager.currentPage,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1
                    (slideInHorizontally(tween(260)) { it / 5 * dir } + fadeIn(tween(260))) togetherWith
                        (slideOutHorizontally(tween(200)) { -it / 5 * dir } + fadeOut(tween(200)))
                },
                modifier = Modifier.fillMaxWidth().height(if (short) 50.dp else 64.dp),
                label = "title",
            ) { page ->
                val game = list.getOrNull(page)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    if (game != null) {
                        Text(
                            game.title,
                            style = MaterialTheme.typography.headlineSmall,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(horizontal = 32.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PlatformChip(game.platform.displayName, small = true)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                if (game.playTimeMs > 0) formatPlayTime(game.playTimeMs) else stringResource(R.string.never_played),
                                style = MaterialTheme.typography.labelMedium,
                                color = ReBoyColors.Muted,
                            )
                        }
                    }
                }
            }
            if (!short) PixelPageIndicator(
                count = list.size,
                current = pager.currentPage,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp, bottom = 6.dp),
            )
        }

        SystemDock(dock, dockFocus, carouselFocus, short)
    }
}

/** Onglets de console en haut : TOUT · GBA · GBC · NDS, changés avec L / R. */
@Composable
fun ConsoleFilterBar(filter: Platform?, onFilter: (Platform?) -> Unit, showKeys: Boolean = true, modifier: Modifier = Modifier) {
    val options = listOf<Platform?>(null) + Platform.entries
    Row(
        modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showKeys) {
            KeyCap("L")
            Spacer(Modifier.width(12.dp))
        }
        options.forEach { p ->
            val selected = p == filter
            val bg by animateFloatAsState(if (selected) 1f else 0f, tween(220), label = "tab")
            Text(
                p?.displayName ?: stringResource(R.string.all_consoles).uppercase(),
                style = PixelTitle.copy(fontSize = 13.sp, letterSpacing = 2.sp),
                color = if (bg > 0.5f) Color.Black else Color.White,
                maxLines = 1,
                softWrap = false,
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .background(Color.White.copy(alpha = bg), RoundedCornerShape(4.dp))
                    .clickable { onFilter(p) }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        if (showKeys) {
            Spacer(Modifier.width(12.dp))
            KeyCap("R")
        }
    }
}

@Composable
private fun KeyCap(text: String) {
    Text(
        text,
        style = PixelTitle.copy(fontSize = 11.sp),
        color = ReBoyColors.Muted,
        modifier = Modifier.border(1.dp, ReBoyColors.Line, RoundedCornerShape(4.dp)).padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/** Cartouche vide au centre quand il n'y a encore aucun jeu. */
@Composable
private fun EmptyCartridge(onAdd: () -> Unit) {
    val shape = CartridgeShape(cut = 22.dp, corner = 12.dp)
    val pulse by rememberInfiniteTransition(label = "empty").animateFloat(
        0.3f, 1f, infiniteRepeatable(tween(1200), RepeatMode.Reverse), label = "empty",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(width = 180.dp, height = 230.dp)
                .border(2.dp, Color.White.copy(alpha = pulse), shape)
                .clickable(onClick = onAdd),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(56.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.no_games_reboy), color = ReBoyColors.Muted, textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 32.dp))
    }
}

/** Dock d'icônes système (cubes arrondis) ; le nom de l'icône sélectionnée apparaît dessous. */
@Composable
private fun SystemDock(items: List<DockItem>, dockFocus: FocusRequester, carouselFocus: FocusRequester, short: Boolean) {
    val view = LocalView.current
    val sounds = LocalUiSounds.current
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.Top,
    ) {
        items.forEachIndexed { index, item ->
            var focused by remember { mutableStateOf(false) }
            val t by animateFloatAsState(if (focused) 1f else 0f, spring(dampingRatio = 0.6f), label = "dock")
            Column(
                Modifier.padding(horizontal = 3.dp).width(if (short) 54.dp else 62.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .then(if (index == 0) Modifier.focusRequester(dockFocus) else Modifier)
                        .focusProperties { up = carouselFocus }
                        .onFocusChanged {
                            if (it.isFocused && !focused && sounds) view.playSoundEffect(SoundEffectConstants.CLICK)
                            focused = it.isFocused
                        }
                        .graphicsLayer {
                            val s = 1f + 0.14f * t
                            scaleX = s
                            scaleY = s
                            translationY = -6.dp.toPx() * t
                        }
                        .size(if (short) 42.dp else 50.dp)
                        .background(lerpWhite(t), RoundedCornerShape(14.dp))
                        .border(1.dp, ReBoyColors.Line, RoundedCornerShape(14.dp))
                        .clickable(onClick = item.onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(item.icon, contentDescription = item.label, tint = if (t > 0.5f) Color.Black else Color.White)
                }
                AnimatedVisibility(focused && !short, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                    Text(
                        item.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
        }
    }
}

private fun lerpWhite(t: Float) = Color(
    red = 0.1f + 0.9f * t, green = 0.1f + 0.9f * t, blue = 0.1f + 0.9f * t, alpha = 0.6f + 0.4f * t,
)

/** Jaquette du jeu mis en avant, en grand, floutée et en noir et blanc derrière tout l'écran. */
@Composable
fun CoverBackdrop(coverUri: Uri?, modifier: Modifier = Modifier) {
    Crossfade(targetState = coverUri, animationSpec = tween(500), modifier = modifier.fillMaxSize(), label = "backdrop") { uri ->
        val image by rememberUriImage(uri, maxSize = 256)
        val img = image
        if (img != null) {
            val gray = remember { ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) }
            Image(
                img,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                colorFilter = gray,
                modifier = Modifier.fillMaxSize().blur(36.dp).graphicsLayer { alpha = 0.22f },
            )
        }
    }
}

/** Le processus n'affiche l'intro qu'une fois (pas à chaque retour de partie). */
object BootIntro {
    var shown = false
}

/**
 * Démarrage du mode ReBoy : le « R » se construit cube par cube, le nom REBOY apparaît,
 * puis tout s'agrandit et s'efface. Toucher l'écran pour passer.
 */
@Composable
fun PixelBootIntro(onDone: () -> Unit) {
    val cells = remember { PixelFont.cells("R") }
    val build = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(Unit) {
        build.animateTo(1f, tween(950, easing = LinearEasing))
        delay(380)
        exit.animateTo(1f, tween(420, easing = FastOutSlowInEasing))
        done()
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - exit.value }
            .background(Color.Black)
            .pointerInput(Unit) { detectTapGestures { done() } },
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                val s = 1f + exit.value * 0.5f
                scaleX = s
                scaleY = s
            },
        ) {
            Canvas(Modifier.size(width = 90.dp, height = 126.dp)) {
                val cell = size.width / PixelFont.WIDTH
                val gap = cell * 0.08f
                val window = 5f
                cells.forEachIndexed { i, (x, y) ->
                    val t = ((build.value * (cells.size + window)) - i) / window
                    val p = t.coerceIn(0f, 1f)
                    if (p <= 0f) return@forEachIndexed
                    val e = easeOutBack(p)
                    val drop = (1f - e) * -size.height * 0.7f
                    drawRect(
                        Color.White.copy(alpha = p),
                        topLeft = Offset(x * cell + gap, y * cell + gap + drop),
                        size = Size(cell - gap * 2, cell - gap * 2),
                    )
                }
            }
            Spacer(Modifier.height(22.dp))
            Text(
                "REBOY",
                style = PixelTitle.copy(fontSize = 26.sp, letterSpacing = 10.sp),
                color = Color.White,
                modifier = Modifier.graphicsLayer { alpha = ((build.value - 0.6f) / 0.4f).coerceIn(0f, 1f) },
            )
        }
    }
}

private fun easeOutBack(t: Float): Float {
    val c1 = 1.70158f
    val c3 = c1 + 1f
    val u = t - 1f
    return 1f + c3 * u * u * u + c1 * u * u
}
