package com.cardeck.app.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.SettingsInputHdmi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.cardeck.app.AppViewModel
import com.cardeck.app.data.DashGauges
import com.cardeck.app.data.Gauge
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.fr
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.Motion
import com.cardeck.app.ui.T
import com.cardeck.app.ui.Text
import com.cardeck.app.ui.gs
import com.cardeck.app.ui.rf
import com.cardeck.app.ui.rise
import com.cardeck.app.ui.scrolledPast

/** Fraction d'une valeur entre les bornes de sa donnée. */
private fun frac(def: PidDef, v: Double?) = v?.let { ((it - def.min) / (def.max - def.min)).toFloat().coerceIn(0f, 1f) }

/**
 * Tableau de bord (Standard ou Sport) : grille de jauges circulaires, deux par ligne sur un téléphone, au design d'All Radio
 * Tools (cartes, couleur de la rubrique, polices, entrées en cascade, arcs à ressort). Sur un écran large, cartes carrées de
 * taille téléphone et plus de colonnes.
 */
@Composable
fun DashboardScreen(vm: AppViewModel) {
    val c = Cd.c
    val acc = Cd.acc
    val v = rememberActiveVehicle(vm) ?: return
    val (_, connKind) = connStatus(vm, v)
    val connected = connKind == ConnKind.Ok
    val supported by vm.obd.supported.collectAsState()
    val lastValues by vm.obd.live.collectAsState()
    val ecu by vm.obd.ecu.collectAsState()
    // Boîtier pris par une exploration, le terminal ou un diagnostic : aucune jauge figée sur une ancienne valeur.
    val pause = readingPause(vm)
    val values = if (pause == null) lastValues else emptyMap()
    val sport = vm.dashSport
    val fuel = remember(v) { vm.repo.fuelFor(v.id) }

    // Toutes les données sont lues en permanence par le service : l'écran affiche les dernières valeurs.
    LaunchedEffect(Unit) { vm.obd.keepReading() }

    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize()) {
        com.cardeck.app.ui.PageBar(if (sport) "Tableau Sport" else "Tableau de bord", v.nickname, { vm.back() }, scrolled = scroll.scrolledPast()) {
            ModeSelector(sport) { vm.updateDashSport(it) }
        }
        // Hauteur visible de la page : sur un autoradio, toutes les jauges doivent tenir sans défiler.
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val viewH = maxHeight - 28.dp
            Column(
                Modifier.fillMaxSize().verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val sup = supported
                // Jauges vides : la raison est dite (lecture en pause, ou voiture qui ne répond plus).
                if (connected && sup != null) (pause ?: ecuText(ecu).takeIf { ecu != com.cardeck.app.obd.EcuState.Online })?.let {
                    T(it, 13, c.onv, lineHeight = 18, modifier = Modifier.padding(start = 4.dp))
                }
                // Non connecté → lecture des données disponibles → jauges : passage en fondu, pas d'un coup.
                val phase = when { !connected -> 0; sup == null -> 1; else -> 2 }
                com.cardeck.app.ui.StateSwap(phase) { ph -> when {
                    ph == 0 -> {
                        com.cardeck.app.ui.EmptyStateCard(
                            if (v.adapter == null) Icons.Rounded.SettingsInputHdmi else Icons.Rounded.LinkOff,
                            "Boîtier non connecté", "Connectez le boîtier OBD2 pour afficher les données du moteur.",
                        ) {
                            if (v.adapter == null) {
                                androidx.compose.foundation.layout.Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                                    com.cardeck.app.ui.TonalBtn("Associer un boîtier", { vm.pairActive() })
                                    com.cardeck.app.ui.TextBtn("Où est la prise OBD2 ?", { vm.go(com.cardeck.app.Screen.PortGuide) })
                                }
                            } else com.cardeck.app.ui.TonalBtn("Se connecter", { vm.connectNow() })
                        }
                    }
                    ph == 1 || sup == null -> com.cardeck.app.ui.EmptyStateCard(
                        Icons.Rounded.HourglassEmpty, pause ?: if (ecu == com.cardeck.app.obd.EcuState.Online) "Lecture des données disponibles…" else ecuText(ecu),
                        if (pause != null) "Les valeurs reviendront dès que le boîtier sera libre." else "Mettez le contact. CarDeck interroge le véhicule pour savoir quelles données il fournit.",
                    )
                    else -> {
                        // Changement Standard / Sport : les cartes se renouvellent en fondu enchaîné. Chaque tableau calcule ses
                        // jauges selon son propre mode : celui qui s'efface garde les siennes jusqu'au bout.
                        AnimatedContent(
                            sport, label = "dash",
                            transitionSpec = { (fadeIn(tween(400, 90, Motion.Emphasized)) + androidx.compose.animation.slideInVertically(tween(400, 90, Motion.Emphasized)) { it / 30 }) togetherWith fadeOut(tween(90)) },
                        ) { isSport ->
                            val gauges = DashGauges.gauges(isSport, values, sup, v.template.pids.map { it.id }.toSet(), v.template.pids.filter { it.provisional }.map { it.id }.toSet(), fuel)
                            BoxWithConstraints(Modifier.fillMaxWidth()) {
                                if (maxWidth < 600.dp) {
                                    // Téléphone en portrait : disposition d'origine, deux par ligne.
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        gauges.chunked(2).forEachIndexed { i, row ->
                                            Row(Modifier.height(IntrinsicSize.Min).rise(i), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                row.forEach { g -> GaugeCard(g, Modifier.weight(1f).fillMaxHeight()) }
                                                if (row.size == 1) Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                } else {
                                    // Écran large : cartes carrées, jamais étirées, grille centrée.
                                    val (cols, side) = gaugeGrid(maxWidth.value, viewH.value, gauges.size)
                                    val cell = side.dp
                                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        gauges.chunked(cols).forEachIndexed { i, row ->
                                            Row(Modifier.width(cell * cols + 8.dp * (cols - 1)).rise(i), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                row.forEach { g -> GaugeCard(g, Modifier.size(cell), square = true, big = cell >= 170.dp, side = side) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } }
            }
        }
    }
}

/**
 * Grille des jauges d'un écran large : nombre de colonnes et côté des cartes carrées (dp), au plus [maxCell] (taille
 * téléphone). Si possible toutes les jauges tiennent dans la hauteur [height] sans défiler (autoradio) ; à taille égale,
 * des rangées complètes puis le plus de colonnes.
 */
internal fun gaugeGrid(width: Float, height: Float, count: Int, gap: Float = 8f, minCell: Float = 120f, maxCell: Float = 200f): Pair<Int, Float> {
    val n = count.coerceAtLeast(1)
    fun wCell(cols: Int) = minOf(maxCell, (width - gap * (cols - 1)) / cols)
    fun hCell(cols: Int) = ((n + cols - 1) / cols).let { rows -> (height - gap * (rows - 1)) / rows }
    val all = (minOf(2, n)..n).toList()
    val fit = all.filter { minOf(wCell(it), hCell(it)) >= minCell }
    // Rien ne tient dans la hauteur : la page défile, seule la largeur compte.
    fun cell(cols: Int) = if (fit.isEmpty()) wCell(cols) else minOf(wCell(cols), hCell(cols))
    val pool = fit.ifEmpty { all }
    val best = pool.maxOf { cell(it) }
    val top = pool.filter { cell(it) >= best - 0.5f }
    val cols = top.filter { n % it == 0 }.maxOrNull() ?: top.max()
    return cols to cell(cols)
}

/** Marge d'une carte carrée de [side] dp : réduite sur les petites cartes, pour laisser la place à la jauge. */
internal fun gaugePad(side: Float) = if (side < 152f) 10f else 14f

/**
 * Largeur (dp) offerte à la valeur au milieu de l'arc d'une carte carrée de [side] dp : la jauge a ce qui reste sous un
 * libellé de deux lignes et, s'il y en a une, au-dessus de la [note]. [fontScale] : taille du texte réglée dans Android.
 */
internal fun gaugeRoom(side: Float, note: Boolean, fontScale: Float = 1f): Float {
    val dial = side - 2 * gaugePad(side) - maxOf(28f, 32f * fontScale) - 6f - if (note) 4f + 14f * fontScale else 0f
    return maxOf(dial - 32f, dial * 0.62f)
}

/** Réduction (1 = aucune) d'une valeur large de [wide] pour tenir dans [room], avec une petite marge. */
internal fun fitScale(wide: Float, room: Float): Float = if (wide <= room) 1f else (room / wide * 0.98f).coerceAtLeast(0.1f)

/**
 * Style [style] réduit juste ce qu'il faut pour que [text] tienne dans [room] dp. La taille est réglée sur la plus longue des
 * valeurs possibles de la donnée : elle ne change pas quand la valeur gagne un chiffre.
 */
@Composable
private fun fitted(style: androidx.compose.ui.text.TextStyle, p: PidDef, text: String, room: Float): androidx.compose.ui.text.TextStyle {
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val density = androidx.compose.ui.platform.LocalDensity.current
    val longest = listOf(p.text(p.min), p.text(p.max), text).maxBy { it.length }
    val k = remember(longest, style, density, room) {
        fitScale(with(density) { measurer.measure(longest, style, softWrap = false, maxLines = 1).size.width.toDp().value }, room)
    }
    return if (k == 1f) style else style.copy(fontSize = style.fontSize * k, lineHeight = style.lineHeight * k)
}

/**
 * Carte de jauge (même disposition qu'avant) au design d'All Radio Tools : icône dans un carré arrondi à la couleur de la
 * rubrique, arc de 270° qui se remplit depuis zéro à l'apparition puis suit la valeur avec un ressort, point au bout de
 * l'arc, grande valeur en chiffres alignés, bornes sous les extrémités. [side] : côté (dp) d'une carte carrée.
 */
@Composable
private fun GaugeCard(g: Gauge, modifier: Modifier, square: Boolean = false, big: Boolean = true, side: Float = 0f) {
    val c = Cd.c
    val acc = Cd.acc
    val p = g.def
    val value = g.value
    val text = value?.let { p.text(it) } ?: "—"
    // Téléphone en portrait : arc de 138 dp, dont 16 dp de marge de chaque côté de la valeur.
    val room = if (square) gaugeRoom(side, g.note != null, androidx.compose.ui.platform.LocalDensity.current.fontScale) else 106f
    val style = fitted(if (big) gs(30, 36, 500, -0.5f, tnum = true) else gs(22, 28, 500, -0.3f, tnum = true), p, text, room)
    Column(
        modifier.clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(if (square) gaugePad(side).dp else 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            com.cardeck.app.ui.LeadingIcon(p.icon, acc.container, acc.onContainer, size = 28.dp, iconSize = 16, shape = RoundedCornerShape(10.dp))
            Text(p.label, Modifier.weight(1f), style = rf(12, 16, 500), color = c.onv, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        // Carte carrée : la jauge prend la hauteur qui reste (note comprise), sans dépasser la largeur.
        val gaugeMod = if (square) Modifier.padding(top = 6.dp).weight(1f).aspectRatio(1f, matchHeightConstraintsFirst = true) else Modifier.padding(top = 6.dp).size(138.dp)
        Box(gaugeMod, contentAlignment = Alignment.Center) {
            com.cardeck.app.ui.ArcGauge(frac(p, value) ?: 0f, acc.accent, 10f, Modifier.fillMaxSize(), track = c.sf3, knob = if (value != null) acc.onAccent else null)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(text, style = style, color = c.on, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(p.unit, style = if (square && side < 152f) rf(10, 13) else rf(12, 16), color = c.onv, maxLines = 1)
            }
            val dec = if (p.max - p.min < 10) 1 else 0
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(fr(p.min, dec), style = rf(10, 12, tnum = true), color = c.onv)
                Text(fr(p.max, dec), style = rf(10, 12, tnum = true), color = c.onv)
            }
        }
        if (g.note != null) Text(g.note, Modifier.padding(top = 4.dp), style = rf(11, 14), color = c.onv, textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = if (square) 1 else 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** Sélecteur Standard / Sport, en haut à droite. */
@Composable
private fun ModeSelector(sport: Boolean, onChange: (Boolean) -> Unit) {
    val c = Cd.c
    val acc = Cd.acc
    val haptics = Cd.haptics
    Row(Modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp)).background(c.sf3).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(false to "Standard", true to "Sport").forEach { (isSport, label) ->
            val sel = isSport == sport
            val bg by animateColorAsState(if (sel) acc.accent else c.sf3, tween(250, easing = Motion.Emphasized), label = "mode")
            val fg by animateColorAsState(if (sel) acc.onAccent else c.onv, tween(250, easing = Motion.Emphasized), label = "modeFg")
            Box(
                Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(bg).clickable { if (!sel) { haptics.segment(); onChange(isSport) } }.padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { T(label, 13, fg, 600, maxLines = 1) }
        }
    }
}
