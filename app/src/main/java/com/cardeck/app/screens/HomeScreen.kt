package com.cardeck.app.screens

import android.Manifest
import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SettingsInputHdmi
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Troubleshoot
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.LocalContentColor
import com.cardeck.app.ui.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.cardeck.app.AppViewModel
import com.cardeck.app.LocalOrigins
import com.cardeck.app.Perms
import com.cardeck.app.Screen
import com.cardeck.app.obd.EcuState
import com.cardeck.app.service.TripService
import com.cardeck.app.ui.AccentRoles
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.IconBtn
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.Motion
import com.cardeck.app.ui.PulseRing
import com.cardeck.app.ui.Section
import com.cardeck.app.ui.SectionCard
import com.cardeck.app.ui.ShapeBadge
import com.cardeck.app.ui.StatusChip
import com.cardeck.app.ui.T
import com.cardeck.app.ui.TextBtn
import com.cardeck.app.ui.accentRoles
import com.cardeck.app.ui.cloverShape
import com.cardeck.app.ui.cookieShape
import com.cardeck.app.ui.gs
import com.cardeck.app.ui.isShort
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.rememberSpin
import com.cardeck.app.ui.rf
import com.cardeck.app.ui.rise
import com.cardeck.app.ui.spinning

private data class Tile(
    val id: String,
    val label: String,
    val description: String,
    val icon: ImageVector,
    val section: Section,
    /** Écran ouvert, pour que la page « grandisse » depuis la carte. */
    val screen: Screen,
    val onClick: () -> Unit,
    val badge: String = "",
)

/**
 * Accueil, à la manière d'All Radio Tools : grand titre et message du jour, puis une grille de cartes colorées (une couleur
 * par rubrique) avec leur badge animé. Toucher une carte l'agrandit jusqu'à sa page.
 */
@Composable
fun HomeScreen(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm)
    val scan = rememberLastScan(vm, v?.id)
    val (connLabel, connKind) = connStatus(vm, v)
    val codes = scan?.codes?.size ?: 0
    val tiles = listOf(
        Tile("dash", "Tableau de bord", "Vitesse, régime, températures et turbo en direct", Icons.Rounded.Dashboard, Section.Dash, Screen.Dash, { vm.go(Screen.Dash) }),
        Tile("obd", "Données OBD2", "Toutes les valeurs que le moteur sait donner", Icons.Rounded.Memory, Section.Obd, Screen.ObdData, { vm.go(Screen.ObdData) }),
        Tile("diag", "Diagnostic", "Codes défaut, effacement et contrôle technique", Icons.Rounded.Troubleshoot, Section.Diag, Screen.Diag, { vm.go(Screen.Diag) }, if (codes > 0) codes.toString() else ""),
        Tile("trips", "Trajets", "Tracés, consommation et coût de chaque trajet", Icons.Rounded.Route, Section.Trips, Screen.Trips, { vm.go(Screen.Trips) }),
        Tile("perf", "Performances", "0 à 100 km/h, reprise de 80 à 120 et 400 m chronométrés", Icons.Rounded.Timer, Section.Perf, Screen.Perf, { vm.go(Screen.Perf) }),
        Tile("explorer", "Explorateur", "Tous les calculateurs de votre voiture et ce qu'ils savent donner", Icons.Rounded.TravelExplore, Section.Explorer, Screen.Explorer, { vm.go(Screen.Explorer) }),
    )
    Column(Modifier.fillMaxSize().background(c.sf)) {
        // Défilement gardé par le ViewModel : au retour d'une page, chaque carte est là où la page va rentrer.
        Column(Modifier.weight(1f).verticalScroll(vm.homeScroll)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 12.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text("CarDeck", style = gs(32, 40, 500, -0.3f), color = c.on, maxLines = 1)
                    Text(vm.greeting, Modifier.padding(top = 4.dp), style = rf(14, 20), color = c.onv)
                }
                IconBtn(Icons.Rounded.Settings, "Paramètres", { vm.go(Screen.Settings) }, tint = c.onv, bg = c.sf3)
            }
            val wide = isWide()
            // Écran bas (autoradio) : moins d'espace sous le titre, pour voir les cartes sans défiler.
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = if (isShort()) 8.dp else 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val vehicle: @Composable (Modifier) -> Unit = { m ->
                    if (v != null) {
                        SectionCard(m.rise(0), shape = RoundedCornerShape(28.dp), padding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                ShapeBadge(Icons.Rounded.DirectionsCar, cookieShape(), 48.dp, c.p, c.op, 24.dp, spinMs = 30_000)
                                Column(Modifier.weight(1f)) {
                                    Text(v.nickname, style = rf(16, 22, 600), color = c.on, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        listOf(v.template.fullName, v.plate).filter { it.isNotBlank() }.joinToString(" · "),
                                        style = rf(13, 18), color = c.onv, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                StatusChip(
                                    connLabel,
                                    when (connKind) { ConnKind.Ok -> c.g; ConnKind.Busy -> c.w; ConnKind.Off -> c.ol },
                                    blink = connKind != ConnKind.Off,
                                ) { if (v.adapter == null) vm.pairActive() else if (connKind == ConnKind.Off) vm.connectNow() }
                            }
                        }
                    }
                }
                if (wide) {
                    // Paysage : véhicule et autorisation côte à côte, chacun sur une moitié (cartes non étirées, hauteur gagnée).
                    // Carte du véhicule centrée en hauteur face à celle des autorisations, plus haute.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { vehicle(Modifier) }
                        TripPermissionCard(Modifier.weight(1f), keepSlot = true)
                    }
                } else {
                    vehicle(Modifier)
                    TripPermissionCard()
                }
                TileGrid(tiles)
            }
        }
        ConnectionStrip(vm)
    }
}

/** Invite à accorder localisation (« toujours ») + notifications pour l'enregistrement automatique des trajets. */
@Composable
private fun TripPermissionCard(modifier: Modifier = Modifier, keepSlot: Boolean = false) {
    val c = Cd.c
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { tick++ }
    val ok = remember(tick) { Perms.tripsOk(ctx) }
    val askBackground = rememberPermissionRequest { tick++; TripService.start(ctx) }
    val ask = rememberPermissionRequest {
        tick++
        if (Perms.locationOk(ctx) && !Perms.backgroundLocationOk(ctx)) askBackground(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), true)
        TripService.start(ctx)
    }
    // [keepSlot] : la place reste réservée à côté de la carte du véhicule, qui garde sa demi-largeur.
    if (ok) { if (keepSlot) Spacer(modifier); return }
    Row(
        modifier.fillMaxWidth().rise(1).clip(RoundedCornerShape(24.dp)).background(c.tc).padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ico(Icons.Rounded.LocationOn, 22, c.otc)
        Column(Modifier.weight(1f)) {
            Text("Enregistrement automatique des trajets", style = rf(15, 20, 600), color = c.otc)
            Text(
                "Autorisez la localisation « Toujours » et les notifications pour que CarDeck enregistre vos trajets dès que le moteur démarre.",
                Modifier.padding(top = 2.dp), style = rf(13, 18), color = c.otc,
            )
            Box(Modifier.padding(top = 4.dp)) {
                TextBtn("Autoriser", {
                    if (!Perms.locationOk(ctx) || !Perms.notificationsOk(ctx)) {
                        val list = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.POST_NOTIFICATIONS
                        ask(list.toTypedArray(), true)
                    } else if (Build.VERSION.SDK_INT >= 29) {
                        askBackground(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), true)
                    }
                }, color = c.otc)
            }
        }
    }
}

/**
 * Nombre de colonnes de la grille d'accueil pour une largeur [width] (dp) : les cartes restent carrées, entre [minCell] et
 * [maxCell] de côté ; un écran plus large (tablette, autoradio) a plus de colonnes, jamais des cartes étirées. Parmi les
 * nombres possibles, celui qui remplit toutes les rangées est préféré (6 cartes : 2, 3 ou 6 colonnes), sinon le plus grand.
 */
internal fun tileColumns(width: Float, count: Int, gap: Float = 12f, minCell: Float = 140f, maxCell: Float = 230f): Int {
    fun cell(n: Int) = (width - gap * (n - 1)) / n
    val fit = (2..8).filter { cell(it) in minCell..maxCell }
    return fit.filter { count % it == 0 }.maxOrNull() ?: fit.maxOrNull() ?: if (cell(2) < minCell) 2 else (2..8).last { cell(it) >= minCell }
}

/**
 * Grille de cartes, dans un ordre fixe.
 *  - Téléphone en portrait : 2 colonnes de cartes de 176 dp de haut, comme toujours (l'accueil tient sans défiler).
 *  - Écran large (téléphone couché, tablette, autoradio) : cartes carrées, avec plus de colonnes, jamais étirées.
 */
@Composable
private fun TileGrid(tiles: List<Tile>) {
    val density = LocalDensity.current
    val origins = LocalOrigins.current
    val gap = 12.dp
    // Texte agrandi dans les réglages d'Android : cartes plus grandes (nom et description lisibles).
    val grow = (density.fontScale - 1f).coerceIn(0f, 1f)
    val short = com.cardeck.app.ui.isShort()
    val names = tiles.map { com.cardeck.app.data.tr(it.label) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth < 600.dp && !com.cardeck.app.ui.isWide()) {
            // Téléphone en portrait : disposition d'origine.
            val cellH = 176.dp + 72.dp * grow
            val sizes = tileNameSizes(names, (maxWidth - gap) / 2, compact = false, tiny = false)
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                tiles.chunked(2).forEachIndexed { r, row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        row.forEachIndexed { c, t ->
                            key(t.id) {
                                TileCard(
                                    t, t.onClick, compact = false, tiny = false, square = false, nameSize = sizes[r * 2 + c],
                                    modifier = Modifier.weight(1f).height(cellH).rise(r * 2 + c + 2)
                                        // Position de la carte : la page s'ouvre en grandissant depuis elle, et y rentre au retour.
                                        .onGloballyPositioned { origins[t.screen] = it.boundsInRoot() },
                                )
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            return@BoxWithConstraints
        }
        // Écran bas (autoradio, téléphone couché) : toutes les cartes sur une rangée dès qu'elles y tiennent, pour les voir
        // sans défiler ; sinon le nombre de colonnes qui garde les cartes carrées et lisibles.
        val oneRow = (maxWidth.value - gap.value * (tiles.size - 1)) / tiles.size
        val cols = if (short && oneRow >= 110f + 40f * grow) tiles.size
        else tileColumns(maxWidth.value, tiles.size, gap.value, 140f + 60f * grow, 230f + 60f * grow)
        val cell = (maxWidth - gap * (cols - 1)) / cols
        val sizes = tileNameSizes(names, cell, compact = cols > 2 && cell < 170.dp, tiny = cols > 2 && cell < 135.dp)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            tiles.chunked(cols).forEachIndexed { r, row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { c, t ->
                        key(t.id) {
                            TileCard(
                                t, t.onClick, compact = cols > 2 && cell < 170.dp, tiny = cols > 2 && cell < 135.dp, square = true, nameSize = sizes[r * cols + c],
                                modifier = Modifier.size(cell).rise(r * cols + c + 2)
                                    .onGloballyPositioned { origins[t.screen] = it.boundsInRoot() },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Taille du nom sur les cartes (sp) : normale, petite carte ([compact]), très petite ([tiny]). */
private fun tileNameSize(compact: Boolean, tiny: Boolean) = if (tiny) 13f else if (compact) 15f else 18f

/**
 * Largeur nécessaire pour écrire [name] sur [lines] lignes sans couper de mot ([width] : largeur d'un texte). Sur deux lignes,
 * c'est la meilleure coupure entre deux mots.
 */
internal fun nameWidth(name: String, lines: Int, width: (String) -> Float): Float {
    val words = name.split(' ')
    if (lines < 2 || words.size < 2) return width(name)
    return minOf(width(name), (1 until words.size).minOf { maxOf(width(words.take(it).joinToString(" ")), width(words.drop(it).joinToString(" "))) })
}

/**
 * Taille du nom de chaque carte : [base], réduite seulement si un nom est coupé ([widths] : place demandée par chaque nom à la
 * taille [base], [room] : place offerte). Tous les noms sont réduits ensemble, jusqu'à 90 % ; au-delà, seul le nom trop long l'est.
 */
internal fun nameSizes(widths: List<Float>, room: Float, base: Float): List<Float> {
    fun fit(w: Float) = if (w <= room) base else kotlin.math.floor(base * room / w * 2) / 2
    val common = maxOf(widths.minOfOrNull { fit(it) } ?: base, kotlin.math.floor(base * 1.8f) / 2)
    return widths.map { minOf(common, fit(it)) }
}

/** Tailles des noms [names] pour des cartes de côté [cell] (voir [nameSizes]). */
@Composable
private fun tileNameSizes(names: List<String>, cell: androidx.compose.ui.unit.Dp, compact: Boolean, tiny: Boolean): List<Float> {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = LocalDensity.current
    val base = tileNameSize(compact, tiny)
    return remember(names, cell, base, density) {
        val style = rf(base, base, 600)
        val widths = names.map { n -> nameWidth(n, if (compact) 2 else 1) { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width.toFloat() } }
        nameSizes(widths, with(density) { (cell - if (compact) 24.dp else 32.dp).toPx() }, base)
    }
}

/**
 * Carte d'une rubrique : conteneur de son accent, badge animé, nom et description ; légère pression au toucher.
 * [compact] : petite carte (6 colonnes d'un autoradio), nom sur deux lignes et sans description ; [tiny] : nom plus petit,
 * pour qu'un mot long (« Performances ») tienne sur une ligne au lieu d'être coupé ; [square] : carte carrée (écran large) ;
 * [nameSize] : taille du nom (sp), réduite s'il ne tient pas.
 */
@Composable
private fun TileCard(t: Tile, onClick: () -> Unit, compact: Boolean, tiny: Boolean, square: Boolean, nameSize: Float, modifier: Modifier) {
    val c = Cd.c
    val roles = accentRoles(t.section, c.dark)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, Motion.standard(), label = "cardScale")
    val shape = RoundedCornerShape(28.dp)
    Box(
        modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(roles.container)
            .clickable(interactionSource = interaction, indication = androidx.compose.material3.ripple(), onClick = onClick),
    ) {
        CompositionLocalProvider(LocalContentColor provides roles.onContainer) {
            Column(Modifier.fillMaxSize().padding(if (compact) 12.dp else 16.dp)) { TileContent(t, roles, compact, tiny, square, nameSize) }
        }
        if (t.badge.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(14.dp).size(28.dp).clip(CircleShape).background(c.e),
                contentAlignment = Alignment.Center,
            ) { Text(t.badge, style = rf(13, 16, 700, tnum = true), color = c.oe) }
        }
    }
}

@Composable
private fun ColumnScope.TileContent(t: Tile, roles: AccentRoles, compact: Boolean, tiny: Boolean, square: Boolean, nameSize: Float) {
    TileIcon(t, roles)
    Spacer(Modifier.weight(1f))
    Text(t.label, style = rf(nameSize, if (tiny) 17 else if (compact) 20 else 24, 600), color = roles.onContainer, maxLines = if (compact) 2 else 1, overflow = TextOverflow.Ellipsis)
    if (!compact) Text(
        t.description, Modifier.padding(top = 4.dp).graphicsLayer { alpha = 0.85f },
        // Carte carrée et texte agrandi dans les réglages d'Android : une ligne de description, pour ne rien couper.
        style = rf(13, 18), color = roles.onContainer, maxLines = if (square && LocalDensity.current.fontScale > 1.15f) 1 else 2, overflow = TextOverflow.Ellipsis,
    )
}

/** Badge animé de chaque rubrique (formes qui tournent lentement, ondes), comme les cartes d'All Radio Tools. */
@Composable
private fun TileIcon(t: Tile, roles: AccentRoles) {
    when (t.section) {
        Section.Dash -> ShapeBadge(t.icon, cookieShape(), 56.dp, roles.accent, roles.onAccent, 28.dp, spinMs = 30_000)
        Section.Obd -> Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            PulseRing(roles.accent, 40.dp, periodMs = 1800)
            Box(Modifier.size(48.dp).spinning(rememberSpin(24_000, reverse = true)).clip(RoundedCornerShape(16.dp)).background(roles.accent))
            Ico(t.icon, 26, roles.onAccent)
        }
        Section.Diag -> ShapeBadge(t.icon, cloverShape(), 56.dp, roles.accent, roles.onAccent, 28.dp, spinMs = 40_000, reverse = true)
        Section.Trips -> {
            val spin = rememberSpin(8_000)
            val dash = remember { PathEffect.dashPathEffect(floatArrayOf(10f, 8f)) }
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(roles.accent))
                Canvas(Modifier.size(56.dp).spinning(spin)) {
                    drawCircle(roles.accent, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx(), pathEffect = dash))
                }
                Ico(t.icon, 26, roles.onAccent)
            }
        }
        Section.Adapter -> Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(48.dp).spinning(rememberSpin(30_000)).clip(RoundedCornerShape(18.dp)).background(roles.accent))
            PulseRing(roles.accent, 40.dp, periodMs = 2400)
            Ico(t.icon, 28, roles.onAccent)
        }
        Section.Perf -> {
            // Chrono : cadran en pointillés qui tourne vite autour du badge.
            val spin = rememberSpin(3_000)
            val dash = remember { PathEffect.dashPathEffect(floatArrayOf(4f, 10f)) }
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                ShapeBadge(t.icon, cookieShape(), 46.dp, roles.accent, roles.onAccent, 26.dp, spinMs = 24_000, reverse = true)
                Canvas(Modifier.size(56.dp).spinning(spin)) {
                    drawCircle(roles.accent, size.minDimension / 2 - 1.dp.toPx(), style = Stroke(2.dp.toPx(), pathEffect = dash))
                }
            }
        }
        Section.Explorer -> Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
            PulseRing(roles.accent, 44.dp, periodMs = 1600)
            Box(Modifier.size(46.dp).spinning(rememberSpin(20_000)).clip(cloverShape()).background(roles.accent))
            Ico(t.icon, 26, roles.onAccent)
        }
        Section.Settings -> ShapeBadge(t.icon, cookieShape(), 56.dp, roles.accent, roles.onAccent, 28.dp, spinMs = 36_000, reverse = true)
    }
}

/** Bandeau « Appli — OBD2 — ECU » reflétant l'état réel de la liaison. */
@Composable
private fun ConnectionStrip(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm)
    val ecuState by vm.obd.ecu.collectAsState()
    val ecu = ecuState == EcuState.Online
    // Le boîtier du véhicule affiché, pas celui d'une autre voiture encore connecté.
    val obdOk = connStatus(vm, v).second == ConnKind.Ok
    // Écran large : bandeau limité et centré (pas de liaisons longues de plusieurs centaines de dp) ; plus bas sur un autoradio.
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1)
                .height(if (isShort()) 56.dp else 72.dp).padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StripNode(Icons.Rounded.Smartphone, "Appli", true)
            StripLink(Modifier.weight(1f), obdOk)
            StripNode(Icons.Rounded.SettingsInputHdmi, "OBD2", obdOk)
            StripLink(Modifier.weight(1f), obdOk && ecu)
            StripNode(Icons.Rounded.Memory, "ECU", obdOk && ecu)
        }
    }
}

@Composable
private fun StripNode(icon: ImageVector, label: String, on: Boolean) {
    val c = Cd.c
    // Allumage du nœud en fondu (et petit rebond) quand la liaison s'établit.
    val bg by androidx.compose.animation.animateColorAsState(if (on) c.gc else c.sf3, tween(350, easing = Motion.Emphasized), label = "node")
    val fg by androidx.compose.animation.animateColorAsState(if (on) c.ogc else c.onv, tween(350, easing = Motion.Emphasized), label = "nodeFg")
    val scale by animateFloatAsState(if (on) 1f else 0.92f, Motion.bouncy(), label = "nodeScale")
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
            if (on) PulseRing(c.g, 28.dp, periodMs = 2400)
            Box(Modifier.size(36.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).background(bg), contentAlignment = Alignment.Center) { Ico(icon, 20, fg) }
        }
        T(label, 11, c.onv, 600)
    }
}

@Composable
private fun StripLink(modifier: Modifier, on: Boolean) {
    val c = Cd.c
    // La liaison se remplit de gauche à droite quand elle s'établit, et se vide dans l'autre sens quand elle tombe.
    val fill by animateFloatAsState(if (on) 1f else 0f, tween(500, easing = Motion.Emphasized), label = "link")
    Canvas(modifier.height(20.dp)) {
        val y = size.height / 2 - 9.dp.toPx()
        val w = 2.dp.toPx()
        drawLine(c.olv, Offset(0f, y), Offset(size.width, y), strokeWidth = w)
        if (fill > 0.001f) drawLine(c.g.copy(alpha = .9f), Offset(0f, y), Offset(size.width * fill, y), strokeWidth = w)
    }
}
