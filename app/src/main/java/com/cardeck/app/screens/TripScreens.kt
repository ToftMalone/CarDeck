package com.cardeck.app.screens

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CallMerge
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowDown
import androidx.compose.material.icons.rounded.KeyboardDoubleArrowUp
import androidx.compose.material.icons.rounded.LocalGasStation
import androidx.compose.material.icons.rounded.LocationOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.TurnLeft
import androidx.compose.material.icons.rounded.TurnRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.cardeck.app.AppViewModel
import com.cardeck.app.Screen
import com.cardeck.app.data.DriveEvent
import com.cardeck.app.data.DriveEventType
import com.cardeck.app.data.DriveEvents
import com.cardeck.app.data.FuelPrices
import com.cardeck.app.data.FuelType
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.Sample
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.TrackColors
import com.cardeck.app.data.TrackPalettes
import com.cardeck.app.data.Trip
import com.cardeck.app.data.TripFuel
import com.cardeck.app.data.TripMerge
import com.cardeck.app.data.TripPoint
import com.cardeck.app.data.dayLabel
import com.cardeck.app.data.durationLabel
import com.cardeck.app.data.fr
import com.cardeck.app.data.pidById
import com.cardeck.app.data.timeHm
import com.cardeck.app.export.TripExport
import com.cardeck.app.ui.BackBar
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.CdChip
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.IconBtn
import com.cardeck.app.ui.ScreenTitle
import com.cardeck.app.ui.Skeleton
import com.cardeck.app.ui.Spinner
import com.cardeck.app.ui.T
import com.cardeck.app.ui.TextBtn
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.named
import com.cardeck.app.ui.pop
import com.cardeck.app.ui.readable
import com.cardeck.app.ui.rise
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.TilesOverlay
import org.osmdroid.views.overlay.advancedpolyline.ColorMapping
import org.osmdroid.views.overlay.advancedpolyline.MonochromaticPaintList
import org.osmdroid.views.overlay.advancedpolyline.PolychromaticPaintList

internal val TRIP_FILTERS = listOf("all" to "Tous", "today" to "Aujourd'hui", "7" to "7 jours", "30" to "30 jours")

/** Le trajet fait-il partie de la période choisie (filtre de l'historique) ? */
internal fun tripInPeriod(t: Trip, filter: String, now: Long): Boolean = when (filter) {
    "today" -> dayLabel(t.start) == "Aujourd'hui"
    "7" -> t.start >= now - 7 * 86_400_000L
    "30" -> t.start >= now - 30 * 86_400_000L
    else -> true
}

@Composable
fun TripsScreen(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm) ?: return
    val changes by vm.repo.changes.collectAsState()
    // Trajets déjà lus pour ce véhicule : affichés dès le retour sur la page (qui garde ainsi sa position), puis relus.
    var all by remember(v.id) { mutableStateOf(vm.tripsCache?.takeIf { it.first == v.id }?.second) }
    LaunchedEffect(v.id, changes) { all = withContext(Dispatchers.IO) { vm.repo.trips(v.id) }.also { vm.tripsCache = v.id to it } }
    val tf = vm.tripFilter
    val now = System.currentTimeMillis()
    val list = all.orEmpty().filter { tripInPeriod(it, tf, now) }
    val km = list.sumOf { it.distanceKm }

    // Multi-sélection : appui long sur un trajet, puis touches pour ajouter ou retirer. Fusionner (2 ou plus) ou supprimer.
    var selected by remember(v.id) { mutableStateOf(setOf<Long>()) }
    LaunchedEffect(tf, changes) { selected = selected.filter { id -> all.orEmpty().any { it.id == id } && tripInPeriod(all.orEmpty().first { it.id == id }, tf, now) }.toSet() }
    val chosen = list.filter { it.id in selected }
    val selecting = chosen.isNotEmpty()
    BackHandler(enabled = selecting) { selected = emptySet() }
    var confirm by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val ctx = LocalContext.current
    var exporting by remember { mutableStateOf(false) }

    val listState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    val scrolled by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 48 } }
    // Trajets déjà apparus : leur animation d'entrée ne rejoue pas quand ils reviennent à l'écran en défilant.
    val seen = remember(v.id) { HashSet<Long>() }
    val entrance = com.cardeck.app.ui.LocalEntrance.current
    var shownCount by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    if (chosen.isNotEmpty()) shownCount = chosen.size
    Column(Modifier.fillMaxSize()) {
        // Barre du haut : titre, ou nombre de trajets choisis en mode sélection (passage en fondu).
        androidx.compose.animation.AnimatedContent(
            selecting, label = "tripsBar",
            transitionSpec = { androidx.compose.animation.fadeIn(tween(220, easing = com.cardeck.app.ui.Motion.Emphasized)) togetherWith androidx.compose.animation.fadeOut(tween(120)) },
        ) { sel ->
            if (sel) Row(
                Modifier.fillMaxWidth().height(64.dp).background(c.sf2).padding(start = 4.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                IconBtn(Icons.Rounded.Close, "Annuler la sélection", { selected = emptySet() })
                T("$shownCount sélectionné${if (shownCount > 1) "s" else ""}", 18, weight = 500, modifier = Modifier.weight(1f))
                IconBtn(Icons.Rounded.SelectAll, if (chosen.size == list.size) "Tout désélectionner" else "Tout sélectionner", { selected = if (chosen.size == list.size) emptySet() else list.map { it.id }.toSet() })
            } else BackBar("Trajets", scrolled, { vm.back() })
        }
        // Export pour un tableur : les trajets affichés (véhicule et période choisis), consommation et coût compris.
        val exportBtn: @Composable () -> Unit = {
            TextBtn(
                if (exporting) "Export en cours…" else "Exporter ${if (list.size > 1) "ces ${list.size} trajets" else "ce trajet"} (tableur)",
                {
                    if (exporting) return@TextBtn
                    exporting = true
                    val trips = list
                    val period = TRIP_FILTERS.firstOrNull { it.first == tf }?.second.orEmpty()
                    scope.launch {
                        val file = withContext(Dispatchers.IO) {
                            runCatching {
                                val rows = trips.map { t ->
                                    val fuel = t.fuelType ?: vm.repo.fuelFor(t.vehicleId)
                                    TripExport.HistoryRow(t, v, fuel, com.cardeck.app.data.TripFuel.liters(vm.repo.fuelSamples(t.id), fuel))
                                }
                                TripExport.writeHistory(java.io.File(ctx.cacheDir, "exports"), rows, "${v.nickname} $period")
                            }.getOrNull()
                        }
                        exporting = false
                        if (file == null) vm.showSnack("Échec de l'export de l'historique") else shareFile(ctx, file, "text/csv", "Exporter l'historique des trajets")
                    }
                },
                Icons.Rounded.TableChart,
            )
        }
        // Écran large en paysage (autoradio, tablette, téléphone couché) : filtres et export sur une même ligne, pour voir
        // plus de trajets. Dès 800 dp de large, les puces et le bouton tiennent côte à côte.
        val oneLine = isWide()
        val full: (androidx.compose.foundation.lazy.grid.LazyGridItemSpanScope.() -> androidx.compose.foundation.lazy.grid.GridItemSpan) =
            { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }
        // Grille paresseuse : seuls les trajets visibles sont créés, même avec des centaines de trajets enregistrés. Les cartes
        // gardent leur largeur de téléphone : un écran plus large a plus de colonnes (une seule sur un téléphone en portrait).
        BoxWithConstraints(Modifier.weight(1f)) {
        // Colonnes de la grille, calculées comme TripCells (largeur moins les marges de 16 dp, écart de 12 dp).
        val density = androidx.compose.ui.platform.LocalDensity.current
        val cols = with(TripCells) { with(density) { count((maxWidth - 32.dp).roundToPx(), 12.dp.roundToPx()) } }
        androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
            TripCells, Modifier.fillMaxSize(), state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item("title", span = full) { ScreenTitle("Trajets", "${v.nickname} · ${list.size} trajet${if (list.size > 1) "s" else ""} · ${fr(km, 1)} km") }
            item("filters", span = full) {
                if (oneLine) Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TRIP_FILTERS.forEach { (k, l) -> CdChip(l, tf == k) { vm.tripFilter = k } }
                    }
                    if (list.isNotEmpty() && !selecting) exportBtn()
                } else Row(Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TRIP_FILTERS.forEach { (k, l) -> CdChip(l, tf == k) { vm.tripFilter = k } }
                }
            }
            if (!oneLine && list.isNotEmpty() && !selecting) item("export", span = full) { Box { exportBtn() } }
            val loaded = all
            when {
                // Squelettes : une carte par colonne de la grille, comme les vrais trajets.
                loaded == null -> items(3, key = { "loading$it" }) { i ->
                    Column(
                        Modifier.padding(bottom = if (i < 2) 8.dp else 0.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.sf1).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Skeleton(Modifier.width(110.dp).height(20.dp)); Skeleton(Modifier.width(52.dp).height(28.dp), 8.dp) }
                        Skeleton(Modifier.fillMaxWidth(.6f).height(14.dp)); Skeleton(Modifier.fillMaxWidth(.45f).height(14.dp))
                    }
                }
                list.isEmpty() -> item("empty", span = full) {
                    // Carte d'état vide : centrée, à sa largeur de téléphone sur un grand écran.
                    Box(Modifier.readable(480.dp).padding(top = 8.dp).rise(0)) {
                        com.cardeck.app.ui.EmptyStateCard(
                            Icons.Rounded.Route,
                            if (loaded.isEmpty()) "Aucun trajet enregistré pour l'instant" else "Aucun trajet sur cette période",
                            if (loaded.isEmpty()) "Les trajets sont enregistrés automatiquement dès que le moteur démarre avec le boîtier branché."
                            else "Choisissez une autre période pour retrouver vos trajets.",
                        )
                    }
                }
                // Plusieurs colonnes : pas de titre de jour sur toute la largeur (chaque jour ouvrirait une rangée à moitié
                // vide). Le jour s'affiche au-dessus du premier trajet de la journée, une place invisible au-dessus des
                // autres garde les cartes alignées.
                cols > 1 -> items(list.size, key = { list[it].id }) { i ->
                    val t = list[i]
                    val day = dayLabel(t.start)
                    val firstOfDay = i == 0 || dayLabel(list[i - 1].start) != day
                    val first = remember { seen.add(t.id) }
                    androidx.compose.runtime.CompositionLocalProvider(com.cardeck.app.ui.LocalEntrance provides (entrance && first)) {
                        Column(Modifier.padding(bottom = 12.dp).rise(i.coerceAtMost(6))) {
                            com.cardeck.app.ui.Text(
                                day, Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp).alpha(if (firstOfDay) 1f else 0f),
                                style = com.cardeck.app.ui.rf(14, 20, 600), color = Cd.acc.accent, maxLines = 1,
                            )
                            TripCard(
                                t, selecting, t.id in selected,
                                onClick = { if (selecting) selected = if (t.id in selected) selected - t.id else selected + t.id else vm.go(Screen.Trip(t.id)) },
                                onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); selected = selected + t.id },
                            )
                        }
                    }
                }
                else -> list.groupBy { dayLabel(it.start) }.forEach { (date, trips) ->
                    item("d:$date", span = full) {
                        com.cardeck.app.ui.Text(date, Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), style = com.cardeck.app.ui.rf(14, 20, 600), color = Cd.acc.accent)
                    }
                    items(trips.size, key = { trips[it].id }) { i ->
                        val t = trips[i]
                        val first = remember { seen.add(t.id) }
                        androidx.compose.runtime.CompositionLocalProvider(com.cardeck.app.ui.LocalEntrance provides (entrance && first)) {
                            Box(Modifier.padding(bottom = if (i == trips.lastIndex) 20.dp else 8.dp).rise(i.coerceAtMost(6))) {
                                TripCard(
                                    t, selecting, t.id in selected,
                                    onClick = { if (selecting) selected = if (t.id in selected) selected - t.id else selected + t.id else vm.go(Screen.Trip(t.id)) },
                                    onLongClick = { haptic.performHapticFeedback(HapticFeedbackType.LongPress); selected = selected + t.id },
                                )
                            }
                        }
                    }
                }
            }
        }
        }
        // Barre d'actions de la sélection : monte depuis le bas, redescend en sortant du mode sélection.
        androidx.compose.animation.AnimatedVisibility(
            selecting,
            enter = androidx.compose.animation.expandVertically(tween(250, easing = com.cardeck.app.ui.Motion.Emphasized)) + androidx.compose.animation.fadeIn(tween(200)),
            exit = androidx.compose.animation.shrinkVertically(tween(200, easing = com.cardeck.app.ui.Motion.EmphasizedAccelerate)) + androidx.compose.animation.fadeOut(tween(150)),
        ) {
            Row(
                Modifier.fillMaxWidth().background(c.sf2).padding(horizontal = 8.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically,
            ) {
                // Pendant la sortie (sélection vidée), la barre garde le dernier nombre affiché au lieu de passer à 0.
                val n = shownCount
                if (n >= 2) TextBtn("Fusionner ($n)", { confirm = "merge" }, Icons.Rounded.CallMerge)
                else T("Sélectionnez un 2e trajet pour fusionner", 12, c.onv)
                TextBtn("Supprimer ($n)", { confirm = "delete" }, Icons.Rounded.Delete, c.e)
            }
        }
    }

    confirm?.let { what ->
        val n = chosen.size
        val km = chosen.sumOf { it.distanceKm }
        if (what == "delete") AlertDialog(
            onDismissRequest = { confirm = null },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Supprimer $n trajet${if (n > 1) "s" else ""} ?", 22, lineHeight = 28) },
            text = { T("Le tracé et les données ${if (n > 1) "de ces trajets" else "de ce trajet"} (${fr(km, 1)} km) seront définitivement supprimés.", 14, c.onv, lineHeight = 20) },
            confirmButton = {
                TextButton({
                    val ids = chosen.map { it.id }
                    confirm = null
                    selected = emptySet()
                    scope.launch { withContext(Dispatchers.IO) { vm.repo.deleteTrips(ids) }; vm.showSnack("$n trajet${if (n > 1) "s" else ""} supprimé${if (n > 1) "s" else ""}") }
                }) { T("Supprimer", 14, c.e, 600) }
            },
            dismissButton = { TextButton({ confirm = null }) { T("Annuler", 14, c.p, 500) } },
        ) else {
            val plan = TripMerge.plan(chosen)
            AlertDialog(
                onDismissRequest = { confirm = null },
                containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
                title = { T("Fusionner $n trajets ?", 22, lineHeight = 28) },
                text = {
                    T(
                        if (plan == null) "Ces trajets ne peuvent pas être fusionnés."
                        else "Ils deviennent un seul trajet de ${fr(plan.merged.distanceKm, 1)} km et ${durationLabel(plan.merged.end - plan.merged.start)} " +
                            "(${plan.merged.from} → ${plan.merged.to}), mis bout à bout : les pauses entre eux ne sont pas comptées. " +
                            "Les $n trajets d'origine sont remplacés et ne pourront pas être récupérés.",
                        14, c.onv, lineHeight = 20,
                    )
                },
                confirmButton = {
                    TextButton({
                        val ids = chosen.map { it.id }
                        confirm = null
                        selected = emptySet()
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { vm.repo.mergeTrips(ids) } }.getOrNull()
                            vm.showSnack(if (r != null) "$n trajets fusionnés · ${fr(r.distanceKm, 1)} km" else "Fusion impossible")
                        }
                    }, enabled = plan != null) { T("Fusionner", 14, c.p, 600) }
                },
                dismissButton = { TextButton({ confirm = null }) { T("Annuler", 14, c.p, 500) } },
            )
        }
    }
}

/**
 * Colonnes de la liste des trajets : des cartes de 440 dp au plus (largeur d'un téléphone), sans descendre sous 300 dp.
 * Un écran plus large a donc plus de colonnes au lieu de cartes étirées ; un téléphone en portrait garde une colonne.
 */
private object TripCells : androidx.compose.foundation.lazy.grid.GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val n = count(availableSize, spacing)
        val room = (availableSize - spacing * (n - 1)).coerceAtLeast(0)
        return List(n) { room / n + if (it < room % n) 1 else 0 }
    }

    /** Nombre de colonnes pour [availableSize] pixels de large (même règle que la grille, pour l'écran des trajets). */
    fun Density.count(availableSize: Int, spacing: Int): Int {
        val maxCell = 440.dp.roundToPx()
        val minCell = 300.dp.roundToPx()
        val byMax = (availableSize + spacing + maxCell + spacing - 1) / (maxCell + spacing)
        val byMin = (availableSize + spacing) / (minCell + spacing)
        return minOf(byMax, byMin).coerceAtLeast(1)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TripCard(t: Trip, selecting: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    val c = Cd.c
    val acc = Cd.acc
    // Carte choisie (sélection multiple) : grossit un peu, prend le conteneur de l'accent et un contour, comme les cartes d'All Radio Tools.
    val scale by animateFloatAsState(if (selected) 1.02f else 1f, com.cardeck.app.ui.Motion.standard(), label = "tripScale")
    val bg by androidx.compose.animation.animateColorAsState(if (selected) acc.container else c.sf1, tween(250, easing = com.cardeck.app.ui.Motion.Emphasized), label = "tripBg")
    val ring by androidx.compose.animation.animateColorAsState(if (selected) acc.accent else androidx.compose.ui.graphics.Color.Transparent, tween(200, easing = com.cardeck.app.ui.Motion.Emphasized), label = "tripRing")
    val fg = if (selected) acc.onContainer else c.on
    val shape = RoundedCornerShape(24.dp)
    Column(
        Modifier.fillMaxWidth().graphicsLayer { scaleX = scale; scaleY = scale }.border(2.dp, ring, shape).clip(shape).background(bg)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            com.cardeck.app.ui.Text("${timeHm(t.start)} – ${timeHm(t.end)}", style = com.cardeck.app.ui.gs(20, 26, 500, tnum = true), color = fg)
            if (selecting) Box(Modifier.pop(key = selected)) { Ico(if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, 24, if (selected) acc.accent else c.onv) }
        }
        Row(Modifier.padding(top = 12.dp, bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.padding(top = 5.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(10.dp).clip(CircleShape).border(2.dp, c.g, CircleShape))
                Box(Modifier.width(2.dp).height(18.dp).background(c.olv))
                Box(Modifier.size(10.dp).clip(CircleShape).background(acc.accent))
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                com.cardeck.app.ui.Text(t.from, style = com.cardeck.app.ui.rf(14, 20), color = fg, maxLines = 1)
                com.cardeck.app.ui.Text(t.to, style = com.cardeck.app.ui.rf(14, 20), color = fg, maxLines = 1)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(if (selected) acc.onContainer.copy(alpha = .2f) else c.olv))
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(
                "Durée" to durationLabel(t.end - t.start), "Distance" to "${fr(t.distanceKm, 1)} km",
                "Vit. moy." to "${fr(t.avgKmh)} km/h", "Vit. max" to "${fr(t.maxKmh)} km/h",
            ).forEach { (l, v) ->
                Column(Modifier.weight(1f)) {
                    com.cardeck.app.ui.Text(l, style = com.cardeck.app.ui.rf(11, 14), color = if (selected) acc.onContainer.copy(alpha = .8f) else c.onv, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    com.cardeck.app.ui.Text(v, style = com.cardeck.app.ui.rf(14, 20, 600, tnum = true), color = fg, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
        }
    }
}


@Composable
fun TripDetailScreen(vm: AppViewModel, id: Long) {
    val c = Cd.c
    var trip by remember(id) { mutableStateOf<Trip?>(null) }
    LaunchedEffect(id) { trip = withContext(Dispatchers.IO) { vm.repo.trip(id) } }
    var points by remember(id) { mutableStateOf<List<TripPoint>?>(null) }
    LaunchedEffect(id) { points = withContext(Dispatchers.IO) { vm.repo.points(id) } }
    var samples by remember(id) { mutableStateOf<Map<String, List<Sample>>>(emptyMap()) }
    var samplesReady by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) { samples = withContext(Dispatchers.IO) { vm.repo.samples(id) }; samplesReady = true }
    var sheetUp by remember { mutableStateOf(false) }
    // Replay : instant affiché (null = pas de replay), lecture en cours, vitesse de lecture.
    var replayT by remember(id) { mutableStateOf<Long?>(null) }
    var playing by remember(id) { mutableStateOf(false) }
    var speedX by remember { mutableIntStateOf(10) }
    LaunchedEffect(playing, speedX, trip) {
        val tr = trip ?: return@LaunchedEffect
        if (!playing) return@LaunchedEffect
        var last = withFrameMillis { it }
        while (playing) {
            val now = withFrameMillis { it }
            val cur = (replayT ?: tr.start) + (now - last) * speedX
            last = now
            if (cur >= tr.end) { replayT = tr.end; playing = false } else replayT = cur
        }
    }
    var confirmDelete by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val t = trip

    // Couleur du tracé : la consommation, quand le trajet a de quoi la calculer (sinon null : couleur unie).
    val fuel = t?.let { it.fuelType ?: vm.repo.fuelFor(it.vehicleId) }
    var colors by remember(id) { mutableStateOf<IntArray?>(null) }
    LaunchedEffect(points, samples, samplesReady, fuel) {
        val pts = points
        colors = if (pts == null || !samplesReady || fuel == null || !TrackColors.available(pts, samples, fuel)) null
        else withContext(Dispatchers.Default) { TrackColors.colors(pts, samples, fuel) }
    }
    // Évènements de conduite, repérés sur le tracé GPS (null : pas encore calculés ou pas de tracé).
    var events by remember(id) { mutableStateOf<List<DriveEvent>?>(null) }
    LaunchedEffect(points) {
        val pts = points ?: return@LaunchedEffect
        events = if (pts.size < 3) null else withContext(Dispatchers.Default) { DriveEvents.detect(pts) }
    }
    var selected by remember(id) { mutableStateOf<DriveEvent?>(null) }
    // Évènement choisi : le replay se place à cet instant (données du moment, curseur sur la carte).
    fun select(e: DriveEvent?) {
        selected = e
        if (e != null) { playing = false; replayT = e.t }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(c.sf1)) {
        // Paysage (tablette, autoradio, téléphone couché) : carte et détails côte à côte, sans panneau à tirer, car la faible
        // hauteur n'en laisserait voir qu'une bande. Le panneau garde une largeur de téléphone ; la carte prend le reste.
        val side = maxWidth > maxHeight && maxWidth >= 600.dp
        val paneW = if (side) minOf(420.dp, maxWidth * .45f) else 0.dp
        val mapW = maxWidth - paneW
        val mapH = if (side) maxHeight else maxHeight * .6f
        Box(Modifier.width(mapW).height(mapH).background(c.sf2)) {
            val pts = points
            if (pts != null && pts.size >= 2 && t != null) {
                TripMap(
                    t.id, pts, Modifier.fillMaxSize(), replayT?.let { positionAt(pts, it) }, playing,
                    colors = colors?.takeIf { it.size == pts.size },
                    events = events.orEmpty(), selected = selected, onEvent = { select(it) },
                )
            } else if (pts != null) {
                Column(Modifier.align(Alignment.Center).padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Ico(Icons.Rounded.LocationOff, 36, c.onv)
                    T("Aucun tracé GPS pour ce trajet", 14, c.onv, modifier = Modifier.padding(top = 8.dp))
                    T("La localisation était désactivée ou non autorisée.", 12, c.onv, align = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Retour", { vm.back() }, Modifier.padding(12.dp).shadow(4.dp, CircleShape), c.on, c.sf3)
        Row(Modifier.align(Alignment.TopEnd).padding(end = paneW).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (exporting) Box(Modifier.size(48.dp).shadow(4.dp, CircleShape).clip(CircleShape).background(c.sf3), contentAlignment = Alignment.Center) { Spinner() }
            else IconBtn(Icons.Rounded.Share, "Exporter le trajet", {
                val tr = trip ?: return@IconBtn
                exporting = true
                scope.launch {
                    val file = runCatching {
                        withContext(Dispatchers.IO) {
                            val vehicle = vm.repo.vehicles.value.find { it.id == tr.vehicleId }
                            TripExport.writeZip(java.io.File(ctx.cacheDir, "exports"), tr, vehicle, vm.repo.points(tr.id), vm.repo.samples(tr.id))
                        }
                    }.getOrNull()
                    exporting = false
                    if (file == null) vm.showSnack("Échec de l'export du trajet") else shareFile(ctx, file, "application/zip", "Exporter le trajet")
                }
            }, Modifier.shadow(4.dp, CircleShape), c.on, c.sf3)
            IconBtn(Icons.Rounded.Delete, "Supprimer le trajet", { vm.clearDeleteError(); confirmDelete = true }, Modifier.shadow(4.dp, CircleShape), c.on, c.sf3)
        }
        // Sous le bouton retour : légende de la consommation.
        if (colors != null && (points?.size ?: 0) >= 2) Box(Modifier.padding(top = 68.dp)) { TrackLegend() }
        // Évènement touché : sa fiche, en bas de la partie visible de la carte (au-dessus du panneau descendu).
        selected?.takeIf { t != null }?.let { e ->
            Box(Modifier.width(mapW).height(if (side) maxHeight else maxHeight * .54f).padding(12.dp), contentAlignment = Alignment.BottomCenter) {
                // Côte à côte, la fiche garde une largeur de téléphone au lieu de traverser toute la carte.
                Box(if (side) Modifier.widthIn(max = 420.dp) else Modifier) { EventCard(e, t!!.start) { selected = null } }
            }
        }

        // Panneau du trajet : 80 % de la hauteur, descendu à 46 % visibles. Il glisse (pas de recalcul de son contenu à chaque
        // image), se tire au doigt par sa poignée, et monte depuis le bas une fois le trajet chargé.
        val density = androidx.compose.ui.platform.LocalDensity.current
        val sheetH = maxHeight * .8f
        val hiddenPx = with(density) { sheetH.toPx() }
        val downPx = with(density) { (maxHeight * (.8f - .46f)).toPx() }
        val sheetOff = remember(id) { androidx.compose.animation.core.Animatable(hiddenPx) }
        val sheetSpring = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.85f, stiffness = 420f)
        fun moveSheet(up: Boolean, velocity: Float = 0f) {
            sheetUp = up
            scope.launch { sheetOff.animateTo(if (up) 0f else downPx, sheetSpring, velocity) }
        }
        LaunchedEffect(t != null, downPx) { if (t != null) sheetOff.animateTo(if (sheetUp) 0f else downPx, sheetSpring) }
        val drag = androidx.compose.foundation.gestures.rememberDraggableState { d ->
            scope.launch { sheetOff.snapTo((sheetOff.value + d).coerceIn(0f, downPx)) }
        }
        if (t != null) {
            // Contenu du trajet, commun au panneau (portrait) et à la colonne de droite (paysage).
            val details: @Composable () -> Unit = {
                T("${t.from} → ${t.to}", 22, lineHeight = 28)
                T("${dayLabel(t.start)} · ${timeHm(t.start)} – ${timeHm(t.end)}", 14, c.onv, modifier = Modifier.padding(top = 4.dp))
                ReplayBar(
                    t, replayT, playing, speedX,
                    onPlay = { if (replayT == null || replayT!! >= t.end) replayT = t.start; playing = !playing; selected = null; if (sheetUp) moveSheet(false) },
                    onSeek = { f -> replayT = t.start + ((t.end - t.start) * f).toLong() },
                    onSpeed = { speedX = REPLAY_SPEEDS[(REPLAY_SPEEDS.indexOf(speedX) + 1) % REPLAY_SPEEDS.size] },
                    onStop = { playing = false; replayT = null; selected = null },
                )
                val stats = listOf(
                    "Durée" to durationLabel(t.end - t.start), "Distance" to "${fr(t.distanceKm, 1)} km", "Vit. moyenne" to "${fr(t.avgKmh)} km/h",
                    "Vit. max" to "${fr(t.maxKmh)} km/h",
                )
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    stats.chunked(2).forEachIndexed { i, row ->
                        Row(Modifier.rise(i), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { (l, v) ->
                                Column(Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 16.dp, vertical = 12.dp)) { T(l, 12, c.onv); T(v, 20, weight = 500, modifier = Modifier.padding(top = 2.dp), lineHeight = 28, maxLines = 1) }
                            }
                            // Nombre impair de cases : la dernière prend toute la largeur (pas de trou à droite).
                        }
                    }
                }
                FuelCards(vm, t, samples) { trip = it }
                events?.let { DrivingEvents(t, it, selected) { e -> select(e); moveSheet(false) } }
                EngineHistory(t, samples, replayT)
            }
            if (side) Column(
                Modifier.align(Alignment.TopEnd).width(paneW).fillMaxHeight().background(c.sf1)
                    .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 20.dp),
            ) { details() }
            else Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(sheetH)
                    .offset { androidx.compose.ui.unit.IntOffset(0, sheetOff.value.roundToInt()) }
                    .shadow(8.dp, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(c.sf1),
            ) {
                Box(
                    Modifier.fillMaxWidth()
                        .draggable(
                            drag, androidx.compose.foundation.gestures.Orientation.Vertical,
                            onDragStopped = { v ->
                                // Lancé franc : on suit le sens du geste ; sinon, la position la plus proche.
                                val up = if (kotlin.math.abs(v) > 900f) v < 0 else sheetOff.value < downPx / 2
                                moveSheet(up, v)
                            },
                        )
                        .named(if (sheetUp) "Réduire le panneau" else "Agrandir le panneau").clickable { moveSheet(!sheetUp) }.padding(top = 16.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.width(32.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.onv.copy(alpha = .5f)))
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp)) {
                    details()
                    // Panneau descendu : sa partie basse est hors de l'écran, cet espace laisse défiler jusqu'au dernier élément.
                    Box(Modifier.layout { m, _ -> val h = sheetOff.value.roundToInt().coerceIn(0, downPx.roundToInt()); m.measure(androidx.compose.ui.unit.Constraints.fixed(0, 0)); layout(0, h) {} })
                }
            }
        }
    }

    // La fenêtre se ferme avec la page, une fois le trajet supprimé.
    if (confirmDelete && vm.stack.any { it == Screen.Trip(id) }) {
        AlertDialog(
            onDismissRequest = { if (!vm.deleting) confirmDelete = false },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Supprimer ce trajet ?", 22, lineHeight = 28) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    T("Le tracé et les données de ce trajet seront définitivement supprimés.", 14, c.onv, lineHeight = 20)
                    DeleteStatus(vm)
                }
            },
            confirmButton = { TextButton({ vm.deleteTrip(id) }, enabled = !vm.deleting) { T("Supprimer", 14, if (vm.deleting) c.onv else c.e, 600) } },
            dismissButton = { TextButton({ confirmDelete = false }, enabled = !vm.deleting) { T("Annuler", 14, c.p, 500) } },
        )
    }
}

/** Consommation moyenne et coût du trajet (prix du carburant en temps réel, fixé à la fin du trajet). */
@Composable
private fun FuelCards(vm: AppViewModel, t: Trip, samples: Map<String, List<Sample>>, onTrip: (Trip) -> Unit) {
    val c = Cd.c
    val fuel = t.fuelType ?: vm.repo.fuelFor(t.vehicleId)
    val liters = remember(samples, fuel) { TripFuel.liters(samples, fuel) }
    var loading by remember(t.id) { mutableStateOf(false) }
    var failed by remember(t.id) { mutableStateOf(false) }
    var choose by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun price(f: FuelType) {
        loading = true
        failed = false
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { FuelPrices.priceTrip(vm.repo, t, f) } }
            loading = false
            r.onSuccess(onTrip).onFailure { failed = true }
        }
    }
    LaunchedEffect(t.id) { if (t.fuelPrice == null) price(fuel) }

    val conso = if (liters != null && t.distanceKm > 0.5) liters / t.distanceKm * 100 else null
    val cost = t.fuelPrice?.let { p -> liters?.let { it * p } }
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f).rise(2).clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 16.dp, vertical = 12.dp)) {
            T("Conso. moyenne", 12, c.onv)
            T(conso?.let { "${fr(it, 1)} L/100 km" } ?: "—", 20, weight = 500, modifier = Modifier.padding(top = 2.dp), lineHeight = 28)
            T(liters?.let { "${fr(it, 1)} L consommés" } ?: TripFuel.missing(fuel), 11, c.onv, lineHeight = 14)
        }
        Column(Modifier.weight(1f).rise(2).clip(RoundedCornerShape(20.dp)).background(c.pc).clickable { if (failed) price(fuel) else choose = true }.padding(horizontal = 16.dp, vertical = 12.dp)) {
            T("Coût du trajet", 12, c.opc)
            T(
                when {
                    cost != null -> "${fr(cost, 2)} €"
                    loading -> "…"
                    else -> "—"
                },
                20, c.opc, 500, modifier = Modifier.padding(top = 2.dp), lineHeight = 28,
            )
            T(
                when {
                    loading -> "Recherche du prix…"
                    failed -> "Prix indisponible · toucher pour réessayer"
                    t.fuelPrice != null -> "${fuel.label} · ${fr(t.fuelPrice, 3)} €/L"
                    else -> fuel.label
                },
                11, if (failed) c.e else c.opc, lineHeight = 14,
            )
        }
    }

    if (choose) {
        AlertDialog(
            onDismissRequest = { choose = false },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Carburant", 22, lineHeight = 28) },
            text = {
                Column {
                    t.fuelPriceInfo?.let { T("Prix actuel : $it (prix-carburants.gouv.fr).", 13, c.onv, lineHeight = 18, modifier = Modifier.padding(bottom = 8.dp)) }
                    FuelType.entries.forEach { f ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                                choose = false
                                vm.repo.setFuel(t.vehicleId, f)
                                price(f)
                            }.padding(vertical = 10.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (f == fuel) c.p else c.onv, CircleShape), contentAlignment = Alignment.Center) {
                                if (f == fuel) Box(Modifier.size(10.dp).clip(CircleShape).background(c.p))
                            }
                            T(f.label, 16)
                        }
                    }
                    T("Le choix s'applique aux prochains trajets du véhicule. Le prix est relevé à nouveau, au tarif du moment.", 12, c.onv, lineHeight = 16, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { TextButton({ choose = false }) { T("Fermer", 14, c.p, 500) } },
        )
    }
}

private fun dot(ctx: Context, sizeDp: Int, fill: Int, border: Int): BitmapDrawable {
    val d = ctx.resources.displayMetrics.density
    val px = (sizeDp * d).toInt()
    val bmp = createBitmap(px, px)
    val cv = Canvas(bmp)
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.color = border
    cv.drawCircle(px / 2f, px / 2f, px / 2f, p)
    p.color = fill
    cv.drawCircle(px / 2f, px / 2f, px / 2f - 3 * d, p)
    return bmp.toDrawable(ctx.resources)
}

// ---------------------------------------------------------------- Couleurs du tracé et évènements de conduite

private fun eventColor(t: DriveEventType): Color = when (t) {
    DriveEventType.Acceleration -> Color(0xFFF59E0B)
    DriveEventType.Freinage -> Color(0xFFE5484D)
    DriveEventType.VirageGauche, DriveEventType.VirageDroite -> Color(0xFF8B5CF6)
}

private fun eventIcon(t: DriveEventType): ImageVector = when (t) {
    DriveEventType.Acceleration -> Icons.Rounded.KeyboardDoubleArrowUp
    DriveEventType.Freinage -> Icons.Rounded.KeyboardDoubleArrowDown
    DriveEventType.VirageGauche -> Icons.Rounded.TurnLeft
    DriveEventType.VirageDroite -> Icons.Rounded.TurnRight
}

/** « 0,42 g · 68 → 12 km/h » (accélération, freinage) ou « 0,51 g · à 45 km/h » (virage). */
private fun eventDetail(e: DriveEvent): String =
    if (e.type.turn) "${fr(e.g, 2)} g · à ${fr(e.kmh)} km/h" else "${fr(e.g, 2)} g · ${fr(e.fromKmh)} → ${fr(e.toKmh)} km/h"

/** Pastille d'un évènement sur la carte : disque de couleur cerclé de blanc, icône blanche, légère ombre. */
private fun badge(ctx: Context, icon: Painter, fill: Int, sizeDp: Int): BitmapDrawable {
    val d = ctx.resources.displayMetrics.density
    val px = (sizeDp * d).roundToInt()
    val img = ImageBitmap(px, px)
    CanvasDrawScope().draw(Density(d), LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(img), Size(px.toFloat(), px.toFloat())) {
        val r = size.minDimension / 2
        drawCircle(Color.Black.copy(alpha = .25f), r - d, center + Offset(0f, d))
        drawCircle(Color.White, r - 1.5f * d)
        drawCircle(Color(fill), r - 3.5f * d)
        val iconPx = size.minDimension * .56f
        translate((size.width - iconPx) / 2, (size.height - iconPx) / 2) {
            with(icon) { draw(Size(iconPx, iconPx), colorFilter = ColorFilter.tint(Color.White)) }
        }
    }
    return img.asAndroidBitmap().toDrawable(ctx.resources)
}

/** Légende du tracé : consommation basse, dégradé, consommation haute et unité. */
@Composable
private fun TrackLegend() {
    val c = Cd.c
    Row(
        Modifier.padding(start = 12.dp, top = 4.dp).shadow(3.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp)).background(c.sf3)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Ico(Icons.Rounded.LocalGasStation, 16, c.onv)
        T(fr(TrackColors.MIN), 12, c.onv)
        Box(Modifier.width(96.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Brush.horizontalGradient(TrackPalettes.HEAT.map { Color(it) })))
        T(fr(TrackColors.MAX), 12, c.onv)
        T(TrackColors.UNIT, 12, c.onv)
    }
}

/** Fiche de l'évènement choisi sur la carte. */
@Composable
private fun EventCard(e: DriveEvent, tripStart: Long, onClose: () -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().shadow(6.dp, RoundedCornerShape(20.dp)).clip(RoundedCornerShape(20.dp)).background(c.sf3)
            .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(eventColor(e.type)), contentAlignment = Alignment.Center) { Ico(eventIcon(e.type), 22, Color.White) }
        Column(Modifier.weight(1f)) {
            T(e.type.label, 15, weight = 600, lineHeight = 20)
            T(eventDetail(e), 13, c.on, lineHeight = 18)
            T("${timeHm(e.t)} · ${clock(e.t - tripStart)} depuis le départ", 12, c.onv, lineHeight = 16)
        }
        IconBtn(Icons.Rounded.Close, "Fermer", onClose, tint = c.onv)
    }
}

/** Évènements de conduite du trajet : compteurs par type, puis la liste (toucher un évènement le montre sur la carte). */
@Composable
private fun DrivingEvents(t: Trip, events: List<DriveEvent>, selected: DriveEvent?, onSelect: (DriveEvent) -> Unit) {
    val c = Cd.c
    T("Évènements de conduite", 16, weight = 500, modifier = Modifier.padding(top = 20.dp))
    T("Repérés sur le tracé GPS. Touchez-en un pour le voir sur la carte.", 12, c.onv, lineHeight = 16, modifier = Modifier.padding(top = 2.dp, bottom = 8.dp))
    if (events.isEmpty()) {
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Ico(Icons.Rounded.CheckCircle, 22, c.g)
            T("Aucun évènement marquant : conduite souple.", 14, c.on, lineHeight = 20)
        }
        return
    }
    val counts = listOf(
        Triple(DriveEventType.Acceleration, "Accélérations", events.count { it.type == DriveEventType.Acceleration }),
        Triple(DriveEventType.Freinage, "Freinages", events.count { it.type == DriveEventType.Freinage }),
        Triple(DriveEventType.VirageDroite, "Virages", events.count { it.type.turn }),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        counts.forEach { (type, label, n) ->
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(eventColor(type)), contentAlignment = Alignment.Center) { Ico(eventIcon(type), 18, Color.White) }
                T("$n", 20, weight = 500, lineHeight = 24)
                T(label, 12, c.onv, maxLines = 1)
            }
        }
    }
    var all by remember(t.id) { mutableStateOf(false) }
    val shown = if (all || events.size <= 5) events else events.take(5)
    Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        shown.forEach { e ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (e == selected) c.sc else c.sf3).clickable { onSelect(e) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(eventColor(e.type)), contentAlignment = Alignment.Center) { Ico(eventIcon(e.type), 20, Color.White) }
                Column(Modifier.weight(1f)) {
                    T(e.type.label, 14, if (e == selected) c.osc else c.on, 500, lineHeight = 18)
                    T(eventDetail(e), 12, if (e == selected) c.osc else c.onv, lineHeight = 16)
                }
                T(timeHm(e.t), 12, if (e == selected) c.osc else c.onv)
            }
        }
    }
    if (events.size > 5) TextBtn(if (all) "Réduire" else "Tout afficher (${events.size})", { all = !all })
}

/**
 * Carte OpenStreetMap avec le tracé GPS réel, le départ et l'arrivée. [colors] = couleur de chaque point du tracé (null :
 * couleur unie), [events] = évènements de conduite affichés, [selected] = celui qui est choisi (plus grand, au premier plan).
 */
@Composable
private fun TripMap(
    tripId: Long, points: List<TripPoint>, modifier: Modifier,
    cursor: GeoPoint? = null, follow: Boolean = false,
    colors: IntArray? = null, events: List<DriveEvent> = emptyList(), selected: DriveEvent? = null,
    onEvent: (DriveEvent) -> Unit = {},
) {
    val c = Cd.c
    val ctx = LocalContext.current
    val onEventNow by rememberUpdatedState(onEvent)
    val painters = DriveEventType.entries.associateWith { rememberVectorPainter(eventIcon(it)) }
    val selectedMarker = remember { arrayOfNulls<Marker>(1) }
    val centeredOn = remember { arrayOfNulls<Long>(1) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val map = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
        }
    }
    DisposableEffect(lifecycle) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                else -> {}
            }
        }
        lifecycle.addObserver(obs)
        map.onResume()
        onDispose {
            lifecycle.removeObserver(obs)
            map.onPause()
            map.onDetach()
        }
    }
    val geo = remember(tripId, points) { points.map { GeoPoint(it.lat, it.lon) } }
    var fitted by remember(tripId) { mutableStateOf(false) }
    // Signature des calques fixes : on ne les reconstruit que si elle change (pas à chaque image du replay).
    val staticSig = remember { arrayOf("") }
    val cursorMarker = remember { Marker(map).apply { setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER); infoWindow = null } }
    // Marge du cadrage du tracé : plus grande en paysage, où les boutons partager et supprimer flottent sur la carte
    // (la fin du trajet passerait dessous). Le téléphone en portrait garde 48 dp.
    val fitPadDp = if (isWide()) 72 else 48

    AndroidView(factory = { map }, modifier = modifier, update = { m ->
        val density = m.resources.displayMetrics.density
        val sig = "$tripId|${c.dark}|${c.p.toArgb()}|${colors?.contentHashCode()}|${events.size}|${events.firstOrNull()?.t}|${selected?.t}"
        if (sig != staticSig[0]) {
        staticSig[0] = sig
        m.overlayManager.tilesOverlay.setColorFilter(if (c.dark) TilesOverlay.INVERT_COLORS else null)
        m.overlays.clear()
        cursorMarker.setIcon(dot(ctx, 26, c.t.toArgb(), android.graphics.Color.WHITE))
        fun stroke(width: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = width * density
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            this.color = color
        }
        m.overlays.add(Polyline(m).apply {
            setPoints(geo)
            infoWindow = null
            if (colors == null) {
                outlinePaint.set(stroke(6f, c.p.toArgb()))
            } else {
                // Liseré sous la couleur (lisible sur toutes les teintes de la carte), puis chaque segment de sa couleur.
                // Les listes de pinceaux remplacent le pinceau simple : outlinePaint ne doit plus être lu ensuite.
                outlinePaintLists.add(MonochromaticPaintList(stroke(9f, if (c.dark) 0xCC000000.toInt() else android.graphics.Color.WHITE)))
                outlinePaintLists.add(PolychromaticPaintList(stroke(6f, 0), ColorMapping { i -> colors.getOrElse(i) { TrackPalettes.NONE } }, false))
            }
        })
        val white = android.graphics.Color.WHITE
        fun marker(p: GeoPoint, icon: BitmapDrawable, onClick: (() -> Unit)? = null) = Marker(m).apply {
            position = p
            setIcon(icon)
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            infoWindow = null
            setOnMarkerClickListener { _, _ -> onClick?.invoke(); true }
        }
        m.overlays.add(marker(geo.first(), dot(ctx, 18, c.g.toArgb(), white)))
        m.overlays.add(marker(geo.last(), dot(ctx, 22, c.p.toArgb(), white)))
        // Évènements de conduite : pastille de couleur et icône ; celui qui est choisi, plus grand, passe devant.
        selectedMarker[0] = null
        events.sortedBy { it == selected }.forEach { e ->
            val sel = e == selected
            val mk = marker(GeoPoint(e.lat, e.lon), badge(ctx, painters.getValue(e.type), eventColor(e.type).toArgb(), if (sel) 40 else 30)) { onEventNow(e) }
            m.overlays.add(mk)
            if (sel) selectedMarker[0] = mk
        }
        }
        // Marqueur du replay
        if (cursor != null) {
            cursorMarker.position = cursor
            if (cursorMarker !in m.overlays) m.overlays.add(cursorMarker)
            if (follow) m.controller.setCenter(cursor)
        } else {
            m.overlays.remove(cursorMarker)
        }
        // L'évènement choisi reste devant le curseur du replay (placé au même endroit) ; la carte s'y rend une fois.
        selectedMarker[0]?.let { mk -> m.overlays.remove(mk); m.overlays.add(mk) }
        if (selected == null) centeredOn[0] = null
        else if (centeredOn[0] != selected.t && fitted) {
            centeredOn[0] = selected.t
            m.controller.animateTo(GeoPoint(selected.lat, selected.lon))
        }
        if (!fitted) {
            fitted = true
            val box = BoundingBox.fromGeoPointsSafe(geo)
            val pad = (fitPadDp * density).toInt()
            if (m.width > 0) m.zoomToBoundingBox(box, false, pad) else m.addOnFirstLayoutListener { _, _, _, _, _ -> m.zoomToBoundingBox(box, false, pad) }
        }
        m.invalidate()
    })
}

// ---------------------------------------------------------------- Replay et historique moteur

private val REPLAY_SPEEDS = listOf(1, 5, 10, 30, 60)

/** Position interpolée sur le tracé GPS à l'instant [t]. */
private fun positionAt(points: List<TripPoint>, t: Long): GeoPoint {
    if (t <= points.first().t) return GeoPoint(points.first().lat, points.first().lon)
    if (t >= points.last().t) return GeoPoint(points.last().lat, points.last().lon)
    var i = points.binarySearchBy(t) { it.t }
    if (i >= 0) return GeoPoint(points[i].lat, points[i].lon)
    i = -i - 1
    val a = points[i - 1]
    val b = points[i]
    val f = (t - a.t).toDouble() / (b.t - a.t).coerceAtLeast(1)
    return GeoPoint(a.lat + (b.lat - a.lat) * f, a.lon + (b.lon - a.lon) * f)
}

/** Dernière valeur connue à l'instant [t]. */
private fun valueAt(s: List<Sample>, t: Long): Double? {
    var i = s.binarySearchBy(t) { it.t }
    if (i >= 0) return s[i].v
    i = -i - 2
    return s.getOrNull(i)?.v
}

private fun clock(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    return if (sec >= 3600) "%d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60) else "%d:%02d".format(sec / 60, sec % 60)
}

@Composable
private fun ReplayBar(t: Trip, replayT: Long?, playing: Boolean, speedX: Int, onPlay: () -> Unit, onSeek: (Float) -> Unit, onSpeed: () -> Unit, onStop: () -> Unit) {
    val c = Cd.c
    if (replayT == null) {
        Row(
            Modifier.padding(top = 14.dp).height(44.dp).clip(RoundedCornerShape(22.dp)).background(c.p).clickable(onClick = onPlay).padding(start = 14.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { Ico(Icons.Rounded.PlayArrow, 22, c.op); T("Rejouer le trajet", 14, c.op, 500) }
        return
    }
    val total = (t.end - t.start).coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 8.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBtn(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (playing) "Pause" else "Rejouer le trajet", onPlay, tint = c.p)
            Slider(
                value = ((replayT - t.start).toFloat() / total).coerceIn(0f, 1f), onValueChange = onSeek, modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(thumbColor = c.p, activeTrackColor = c.p, inactiveTrackColor = c.sf4),
            )
            Box(Modifier.padding(start = 6.dp).height(32.dp).clip(RoundedCornerShape(8.dp)).background(c.sc).clickable(onClick = onSpeed).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                T("×$speedX", 13, c.osc, 600)
            }
            IconBtn(Icons.Rounded.Close, "Arrêter la lecture", onStop, tint = c.onv)
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            T("${timeHm(replayT)} · ${clock(replayT - t.start)}", 12, c.onv)
            T(clock(total), 12, c.onv)
        }
    }
}

/**
 * Données du moment : les valeurs relevées à l'instant du replay (au départ du trajet tant que le replay n'est pas lancé),
 * par catégorie. Chaque valeur est la dernière mesure connue à cet instant.
 */
@Composable
private fun EngineHistory(t: Trip, samples: Map<String, List<Sample>>, cursor: Long?) {
    val c = Cd.c
    val at = cursor ?: t.start
    T("Données du moment", 16, weight = 500, modifier = Modifier.padding(top = 20.dp))
    T(
        if (cursor == null) "Au départ du trajet. Lancez le replay pour voir les données évoluer." else "${timeHm(at)} · ${clock(at - t.start)} depuis le départ",
        12, c.onv, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
    )
    val series = samples.mapNotNull { (id, list) -> pidById(id)?.let { it to list } }.filter { it.second.isNotEmpty() }
    if (series.isEmpty()) {
        T("Aucune donnée moteur enregistrée pour ce trajet.", 13, c.onv, lineHeight = 18)
        return
    }
    val order = StdPids.CATEGORIES
    series.groupBy { it.first.category }.toList().sortedBy { (cat, _) -> order.indexOf(cat).let { if (it < 0) order.size else it } }.forEach { (cat, list) ->
        T(cat, 14, c.p, 500, Modifier.padding(start = 4.dp, top = 14.dp, bottom = 8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            list.chunked(2).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { (p, s) -> MomentCard(p, valueAt(s, at), Modifier.weight(1f)) }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MomentCard(p: PidDef, value: Double?, modifier: Modifier) {
    val c = Cd.c
    Column(modifier.clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Ico(p.icon, 16, c.onv)
            T(p.label, 12, c.onv, lineHeight = 16, modifier = Modifier.weight(1f))
        }
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            T(value?.let { p.text(it) } ?: "—", 20, weight = 500, lineHeight = 26)
            if (p.states == null) T(p.unit, 12, c.onv, modifier = Modifier.padding(bottom = 3.dp))
        }
    }
}

/** Ouvre le menu de partage Android pour l'archive exportée. */
