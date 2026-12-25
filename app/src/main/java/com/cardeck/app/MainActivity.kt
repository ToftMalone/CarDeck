package com.cardeck.app

import android.graphics.Color as AndroidColor
import android.os.Bundle
import android.view.Display
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.cardeck.app.ui.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.cardeck.app.screens.AboutScreen
import com.cardeck.app.screens.AddVehicleScreen
import com.cardeck.app.screens.ChangelogScreen
import com.cardeck.app.screens.DashboardScreen
import com.cardeck.app.screens.DiagScreen
import com.cardeck.app.screens.DtcDetailScreen
import com.cardeck.app.screens.HomeScreen
import com.cardeck.app.screens.ObdDataScreen
import com.cardeck.app.screens.PairScreen
import com.cardeck.app.screens.SettingsScreen
import com.cardeck.app.screens.TripDetailScreen
import com.cardeck.app.screens.TripsScreen
import com.cardeck.app.screens.UpdateDialog
import com.cardeck.app.screens.WelcomeScreen
import com.cardeck.app.service.TripService
import com.cardeck.app.ui.CarDeckTheme
import com.cardeck.app.ui.RefreshCap
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.Motion
import com.cardeck.app.ui.LocalEntrance
import com.cardeck.app.ui.ProvideAccent
import com.cardeck.app.ui.Section
import com.cardeck.app.ui.accentRoles
import com.cardeck.app.ui.isDark
import com.cardeck.app.ui.rf
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val vm: AppViewModel get() = cardeck.vm

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Langue du téléphone (relue ici : l'écran est recréé quand elle change).
        com.cardeck.app.data.I18n.lang = com.cardeck.app.data.Lang.system()
        // Nouveau message d'accueil à chaque lancement (pas à la rotation de l'écran).
        if (savedInstanceState == null || vm.greeting.isEmpty()) vm.newGreeting()
        // Recherche d'une mise à jour sur GitHub à chaque lancement : proposée si une version plus récente existe.
        if (savedInstanceState == null) vm.checkUpdate(prompt = true)
        // Écran de démarrage animé (Android 12 et plus, voir values-v31/themes.xml) : l'icône finit son animation,
        // puis l'écran s'efface sur l'application.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            runCatching { splashScreen.setOnExitAnimationListener { leaveSplashScreen(it, window.decorView) } }
        }
        setContent {
            val dark = isDark(vm.themeMode)
            SideEffect {
                val style = if (dark) SystemBarStyle.dark(AndroidColor.TRANSPARENT) else SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
                enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
            }
            // Pages en direct (tableau de bord, données OBD2, explorateur) : affichage limité à 60 Hz.
            LaunchedEffect(Unit) {
                snapshotFlow { vm.screen.let { it == Screen.Dash || it == Screen.ObdData || it == Screen.Explorer } }
                    .collect { limitRefreshRate(it) }
            }
            CarDeckTheme(vm.palette, vm.themeMode) { CarDeckRoot(vm) }
        }
    }

    /** Demande l'affichage à 60 Hz ([on]) ou laisse Android choisir : voir [RefreshCap]. */
    private fun limitRefreshRate(on: Boolean) {
        val d = window.decorView.display ?: return
        fun Display.Mode.cap() = RefreshCap.Mode(modeId, physicalWidth, physicalHeight, refreshRate)
        val id = if (on) RefreshCap.pick(d.mode.cap(), d.supportedModes.map { it.cap() }) ?: 0 else 0
        val lp = window.attributes
        if (lp.preferredDisplayModeId == id) return
        lp.preferredDisplayModeId = id
        window.attributes = lp
    }

    override fun onStart() {
        super.onStart()
        vm.appShown(true)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) vm.appShown(false)
    }

    override fun onResume() {
        super.onResume()
        // Suivi automatique des trajets du véhicule actif.
        if (vm.onboarded) TripService.start(this)
        vm.onForeground(true)
    }

    override fun onPause() {
        vm.onForeground(false)
        super.onPause()
    }
}

/** Rubrique (couleur d'accent) d'un écran ; null = couleur principale. */
fun sectionOf(s: Screen): Section? = when (s) {
    Screen.Dash -> Section.Dash
    Screen.ObdData, Screen.Terminal -> Section.Obd
    Screen.Explorer -> Section.Explorer
    Screen.Perf -> Section.Perf
    Screen.Diag, is Screen.Dtc -> Section.Diag
    Screen.Trips, is Screen.Trip -> Section.Trips
    Screen.Settings, Screen.Changelog, Screen.About, is Screen.EditVehicle -> Section.Settings
    is Screen.ChangeModel -> Section.Adapter
    Screen.Pair, Screen.AddVehicle, Screen.PortGuide -> Section.Adapter
    Screen.Home, Screen.Welcome -> null
}

/** Délai pendant lequel un deuxième appui rapide n'atteint pas la page qui arrive (ms). */
private const val DOUBLE_TAP_MS = 300L

/** Cartes de l'accueil d'où une page « grandit » (position à l'écran), par écran. */
val LocalOrigins = staticCompositionLocalOf { HashMap<Screen, Rect>() }

internal enum class Move { None, Forward, Back, Through }

/**
 * Une page ignore-t-elle les touches ? Pendant une transition [move], la page qui part est encore affichée : un deuxième appui
 * y relancerait l'action. Celle qui arrive ([top], sauf au retour) attend la fin d'un double appui ([settled]), sinon il tomberait
 * sur le bouton placé au même endroit. Sans transition, seule la page aperçue pendant le geste de retour est concernée.
 */
internal fun ignoresTouch(move: Move, top: Boolean, settled: Boolean): Boolean = when (move) {
    Move.Back -> top
    Move.Forward, Move.Through -> !top || !settled
    Move.None -> !top
}

/** Page insensible au toucher : les gestes sont pris avant ses boutons. */
private fun Modifier.ignoreTouch() = pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

@Composable
private fun CarDeckRoot(vm: AppViewModel) {
    val c = Cd.c
    val origins = remember { HashMap<Screen, Rect>() }
    CompositionLocalProvider(LocalOrigins provides origins) {
        // Zone sûre : barres du système, encoche de la caméra (paysage) et clavier. Depuis le plein écran (Android 15), la fenêtre
        // ne rétrécit plus quand le clavier s'ouvre : sans ce retrait, il cacherait les champs et les boutons du bas.
        Box(Modifier.fillMaxSize().background(c.sf).windowInsetsPadding(WindowInsets.safeDrawing)) {
            ScreenHost(vm, origins)
            Snack(vm.snack, Modifier.align(Alignment.BottomCenter))
            UpdateDialog(vm)
        }
    }
}

/**
 * Hôte des écrans, avec les transitions d'All Radio Tools :
 *  - une carte de l'accueil s'agrandit jusqu'à devenir sa page (et y rentre au retour) ;
 *  - les autres pages glissent depuis la droite en fondu ;
 *  - entre deux écrans de même niveau, fondu avec une légère montée ;
 *  - retour prédictif : la page rétrécit sous le doigt et laisse voir la précédente.
 */
@Composable
private fun ScreenHost(vm: AppViewModel, origins: HashMap<Screen, Rect>) {
    val c = Cd.c
    val haptics = Cd.haptics
    val density = LocalDensity.current
    var moving by remember { mutableStateOf(vm.screen) }
    var under by remember { mutableStateOf<Screen?>(null) }
    var move by remember { mutableStateOf(Move.None) }
    var settled by remember { mutableStateOf(true) }
    var origin by remember { mutableStateOf<Rect?>(null) }
    var depth by remember { mutableIntStateOf(vm.stack.size) }
    val p = remember { Animatable(1f) }
    val back = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    // État gardé de chaque page de la pile (défilement, saisies…) : une page quittée pour une autre la retrouve au retour.
    // Il est oublié quand elle sort de la pile : une nouvelle visite repart du haut.
    val states = rememberSaveableStateHolder()
    val stateKeys = remember { HashSet<String>() }

    // Une transition à la fois : un nouvel écran demandé pendant une animation la termine d'abord (collectLatest attend
    // la fin de la précédente), sans jamais laisser d'écran fantôme ni d'état à moitié.
    LaunchedEffect(Unit) {
        snapshotFlow { vm.screen }.collectLatest { target ->
            if (target == moving && under == null) { depth = vm.stack.size; return@collectLatest }
            val d = vm.stack.size
            val from = moving
            try {
                when {
                    d > depth -> {
                        // Progression remise à zéro avant d'afficher la nouvelle page : jamais une image en pleine page.
                        p.snapTo(0f)
                        move = Move.Forward
                        origin = if (from == Screen.Home) origins[target]?.translate(-hostBounds.left, -hostBounds.top) else null
                        under = from
                        moving = target
                        haptics.confirm()
                        coroutineScope {
                            settled = false
                            launch { delay(DOUBLE_TAP_MS); settled = true }
                            p.animateTo(1f, tween(if (origin != null) 520 else 400, easing = Motion.Emphasized))
                        }
                    }
                    d < depth -> {
                        move = Move.Back
                        origin = if (target == Screen.Home) origins[from]?.translate(-hostBounds.left, -hostBounds.top) else null
                        under = target
                        coroutineScope {
                            launch { back.animateTo(0f, tween(380, easing = Motion.EmphasizedAccelerate)) }
                            p.animateTo(0f, tween(380, easing = Motion.EmphasizedAccelerate))
                        }
                    }
                    else -> {
                        p.snapTo(0f)
                        move = Move.Through
                        origin = null
                        under = from
                        moving = target
                        coroutineScope {
                            settled = false
                            launch { delay(DOUBLE_TAP_MS); settled = true }
                            p.animateTo(1f, tween(400, 60, Motion.Emphasized))
                        }
                    }
                }
            } finally {
                // Fin normale ou interrompue : l'écran demandé seul, au repos.
                withContext(NonCancellable) {
                    moving = vm.screen
                    under = null
                    move = Move.None
                    settled = true
                    depth = vm.stack.size
                    p.snapTo(1f)
                    back.snapTo(0f)
                    val inStack = vm.stack.mapTo(HashSet()) { stateKey(it) }
                    stateKeys.filter { it !in inStack }.forEach { states.removeState(it); stateKeys.remove(it) }
                }
            }
        }
    }

    // Retour prédictif : la page suit le geste ; relâchée, elle part (retour), sinon elle revient.
    // Toujours actif dès qu'il y a un écran derrière : un retour pendant une animation ne doit jamais fermer l'appli.
    PredictiveBackHandler(enabled = vm.stack.size > 1) { events ->
        if (move != Move.None) {
            // Transition en cours : retour simple, sans suivre le geste.
            events.collect { }
            vm.back()
            return@PredictiveBackHandler
        }
        var buzzed = false
        try {
            under = vm.stack.getOrNull(vm.stack.size - 2)
            events.collect { e ->
                back.snapTo(e.progress)
                if (!buzzed && e.progress > 0.3f) { buzzed = true; haptics.threshold() }
            }
            vm.back()
        } catch (e: CancellationException) {
            scope.launch { back.animateTo(0f, Motion.standard()); if (move == Move.None) under = null }
            throw e
        }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { hostBounds = it.boundsInRoot() }) {
        val layers = listOfNotNull(under, moving)
        for (s in layers) key(s) {
            val isMoving = s == moving
            val pv = p.value
            val b = if (isMoving) back.value else 0f
            val o = origin
            val section = sectionOf(s)
            val startBg = section?.let { accentRoles(it, c.dark).container } ?: c.pc
            val radiusPx = with(density) { 28.dp.toPx() }
            val modifier = when {
                !isMoving -> Modifier.graphicsLayer {
                    // Fondu enchaîné entre deux rubriques : l'ancienne s'efface vite.
                    if (move == Move.Through) alpha = (1f - pv * 4f).coerceIn(0f, 1f)
                }
                o != null && move != Move.Through -> Modifier.graphicsLayer {
                    val full = Rect(0f, 0f, size.width, size.height)
                    val sc = 1f - 0.1f * b
                    scaleX = sc; scaleY = sc
                    clip = true
                    shape = RoundRectShape(lerpRect(o, full, pv), maxOf(radiusPx * (1f - pv), radiusPx * b))
                }
                move == Move.Through -> Modifier.graphicsLayer {
                    alpha = pv
                    translationY = (1f - pv) * 24.dp.toPx()
                }
                else -> Modifier.graphicsLayer {
                    val sc = 1f - 0.1f * b
                    scaleX = sc; scaleY = sc
                    translationX = (1f - pv) * size.width * 0.25f
                    alpha = pv
                    if (b > 0f) { clip = true; shape = RoundedCornerShape(28.dp * b) }
                }
            }
            val bg = if (isMoving && o != null && move != Move.Through) lerp(startBg, c.sf, pv) else c.sf
            val contentAlpha = if (isMoving && o != null && move != Move.Through) ((pv - 0.3f) / 0.7f).coerceIn(0f, 1f) else 1f
            ProvideAccent(section) {
                // Une page qui réapparaît dessous (retour, geste de retour) ne rejoue pas ses animations d'entrée.
                CompositionLocalProvider(LocalEntrance provides isMoving) {
                    Box(Modifier.fillMaxSize().then(modifier).background(bg).then(if (ignoresTouch(move, isMoving, settled)) Modifier.ignoreTouch() else Modifier)) {
                        val k = stateKey(s)
                        SideEffect { stateKeys += k }
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = contentAlpha }) { states.SaveableStateProvider(k) { ScreenContent(vm, s) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenContent(vm: AppViewModel, screen: Screen) {
    when (screen) {
        Screen.Welcome -> WelcomeScreen(vm)
        Screen.Pair -> PairScreen(vm)
        Screen.AddVehicle -> AddVehicleScreen(vm)
        is Screen.EditVehicle -> com.cardeck.app.screens.EditVehicleScreen(vm, screen.id)
        is Screen.ChangeModel -> AddVehicleScreen(vm, changeFor = screen.id)
        Screen.Home -> HomeScreen(vm)
        Screen.Dash -> DashboardScreen(vm)
        Screen.Diag -> DiagScreen(vm)
        is Screen.Dtc -> DtcDetailScreen(vm, screen.code)
        Screen.Trips -> TripsScreen(vm)
        is Screen.Trip -> TripDetailScreen(vm, screen.id)
        Screen.Settings -> SettingsScreen(vm)
        Screen.ObdData -> ObdDataScreen(vm)
        Screen.Changelog -> ChangelogScreen(vm)
        Screen.About -> AboutScreen(vm)
        Screen.Explorer -> com.cardeck.app.screens.ExplorerScreen(vm)
        Screen.Terminal -> com.cardeck.app.screens.TerminalScreen(vm)
        Screen.Perf -> com.cardeck.app.screens.PerfScreen(vm)
        Screen.PortGuide -> com.cardeck.app.screens.PortGuideScreen(vm)
    }
}

/** Clé de l'état gardé d'une page : son nom et ses paramètres (« Trip(id=12) »). */
private fun stateKey(s: Screen) = s.toString()

private fun lerpRect(a: Rect, b: Rect, t: Float) = Rect(lerp(a.left, b.left, t), lerp(a.top, b.top, t), lerp(a.right, b.right, t), lerp(a.bottom, b.bottom, t))

/** Découpe selon un rectangle arrondi placé dans le calque. */
private class RoundRectShape(private val rect: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(rect, CornerRadius(radius)))
}

// ---------------------------------------------------------------- Message (snackbar)

@Composable
private fun Snack(message: String?, modifier: Modifier) {
    val c = Cd.c
    val y = remember { Animatable(1f) }
    var text by remember { mutableStateOf("") }
    LaunchedEffect(message) {
        if (message != null) {
            text = message
            y.animateTo(0f, Motion.standard())
        } else {
            y.animateTo(1f, tween(200, easing = Motion.Emphasized))
        }
    }
    if (y.value >= 1f && message == null) return
    Row(
        modifier
            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
            .fillMaxWidth()
            .graphicsLayer {
                translationY = y.value * 20.dp.toPx()
                alpha = 1f - y.value
            }
            .clip(RoundedCornerShape(8.dp))
            .background(c.isf)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f), style = rf(14, 20), color = c.ion)
    }
}

