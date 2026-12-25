package com.cardeck.app.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cardeck.app.AppViewModel
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.standard
import com.cardeck.app.obd.EcuState
import com.cardeck.app.obd.ObdState
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.T
import com.cardeck.app.ui.TextBtn
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.rise
import com.cardeck.app.ui.scrolledPast

/** Liaison OBD2 + toutes les valeurs envoyées par le véhicule. */
@Composable
fun ObdDataScreen(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm) ?: return
    val tpl = v.template
    val (connLabel, connKind) = connStatus(vm, v)
    val st by vm.obd.state.collectAsState()
    val ecu by vm.obd.ecu.collectAsState()
    val protocol by vm.obd.protocol.collectAsState()
    val connected = connKind == ConnKind.Ok
    // Toutes les données sont lues en permanence par le service de suivi : l'écran affiche ses dernières mesures.
    // Rien d'une autre voiture, ni aucune valeur figée : seulement si le boîtier de ce véhicule est connecté, et lu en ce moment.
    val pause = readingPause(vm)
    val lastValues by vm.obd.live.collectAsState()
    val values = if (connected && pause == null) lastValues else emptyMap()
    val lastSupported by vm.obd.supported.collectAsState()
    val supported = lastSupported.takeIf { connected }

    val scroll = rememberScrollState()
    val a = v.adapter
    // Liaison
    val link: @Composable () -> Unit = {
        com.cardeck.app.ui.InfoList("Liaison OBD2", Modifier.rise(0)) {
            if (a == null) {
                T("Aucun boîtier n'est associé à ce véhicule.", 14, c.onv, modifier = Modifier.padding(vertical = 8.dp))
                TextBtn("Associer un boîtier", { vm.pairActive() })
            } else {
                com.cardeck.app.ui.InfoLine("Boîtier", "${a.name} · ${a.transport.label}")
                com.cardeck.app.ui.InfoLine("Interface", (st as? ObdState.Connected)?.version.takeIf { connected } ?: "—")
                com.cardeck.app.ui.InfoLine("Protocole", if (connected) protocol ?: "—" else "—")
                com.cardeck.app.ui.InfoLine("Véhicule", if (connected) ecuText(ecu) else "—")
                com.cardeck.app.ui.InfoLine("VIN", v.vin ?: "Non lu")
                if (connected && ecu == EcuState.Silent) {
                    T("Le boîtier OBD2 fonctionne, mais la voiture ne lui répond pas : mettez le contact. CarDeck réessaie en permanence.", 13, c.onv, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp), lineHeight = 18)
                }
                (st as? ObdState.Failed)?.takeIf { it.adapter.address == a.address }?.let {
                    T(it.message, 13, c.e, modifier = Modifier.padding(top = 8.dp), lineHeight = 18)
                }
                if (connKind == ConnKind.Off) Box(Modifier.padding(top = 4.dp, bottom = 8.dp)) { com.cardeck.app.ui.TonalBtn("Se connecter", { vm.connectNow() }) }
            }
        }
    }
    val wide = isWide()
    val terminal: @Composable () -> Unit = {
        com.cardeck.app.ui.TonalBtn("Terminal OBD", { vm.go(com.cardeck.app.Screen.Terminal) }, Modifier.fillMaxWidth().padding(top = 12.dp), Icons.Rounded.Terminal)
    }
    val all: @Composable () -> Unit = {
        // Toujours affichées, même boîtier déconnecté : données déclarées par le véhicule (dernière connexion),
        // ou toute la liste lue par CarDeck tant que le véhicule n'a jamais été interrogé.
        val cached = remember(v.id, supported) { vm.repo.supportedPids(v.id) }
        val known = supported ?: cached
        val std = tpl.standard(known?.let { StdPids.forSupported(it) } ?: StdPids.all)
        // Deux volets : le titre s'aligne sur le haut de la carte de liaison, à gauche.
        com.cardeck.app.ui.Text("Toutes les valeurs du véhicule", Modifier.padding(start = 4.dp, top = if (wide) 6.dp else 24.dp, bottom = 4.dp), style = com.cardeck.app.ui.gs(22, 28, 500), color = c.on)
        when {
            !connected -> T("Boîtier non connecté : les valeurs s'afficheront dès la connexion.", 13, c.onv, lineHeight = 18, modifier = Modifier.padding(bottom = 4.dp))
            pause != null -> T(pause, 13, c.onv, lineHeight = 18, modifier = Modifier.padding(bottom = 4.dp))
            supported == null -> T("Mettez le contact. CarDeck interroge le véhicule pour savoir quelles données il fournit.", 13, c.onv, lineHeight = 18, modifier = Modifier.padding(bottom = 4.dp))
        }
        if (std.isEmpty()) EmptyNote(Icons.Rounded.HourglassEmpty, "Aucune donnée standard", "Ce véhicule ne déclare aucun PID OBD2 standard.")
        StdPids.CATEGORIES.forEach { cat ->
            val inCat = std.filter { it.category == cat }
            if (inCat.isNotEmpty()) PidSection(cat, inCat, values)
        }
        tpl.pids.groupBy { it.category }.forEach { (cat, list) -> PidSection("$cat · ${tpl.model}", list, values) }
        T(
            if (known != null) "${std.size + tpl.pids.size} valeurs fournies par le véhicule" else "${std.size + tpl.pids.size} valeurs lues par CarDeck (le véhicule n'a pas encore été interrogé)",
            12, c.onv, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        )
    }
    Column(Modifier.fillMaxSize()) {
        com.cardeck.app.ui.PageBar("Données OBD2", v.nickname + " · " + v.plate.ifBlank { tpl.code }, { vm.back() }, scrolled = scroll.scrolledPast()) {
            com.cardeck.app.ui.StatusChip(connLabel, connDot(connKind), blink = connKind != ConnKind.Off)
        }
        if (wide) {
            // Paysage (tablette, autoradio) : la liaison reste visible à gauche, à largeur de lecture, et les valeurs
            // défilent à droite ; aucune ligne clé / valeur n'est étirée sur tout l'écran.
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 4.dp, bottom = 24.dp)) { link(); terminal() }
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(scroll).padding(end = 16.dp, top = 4.dp, bottom = 24.dp)) { all() }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp)) {
                link()
                terminal()
                all()
            }
        }
    }
}

/**
 * Colonnes de tuiles pour une largeur [width] (dp) : le plus de colonnes possible sans descendre sous [target], la taille
 * d'une tuile de téléphone (2 colonnes). Un écran plus large a plus de colonnes, jamais des tuiles étirées ni rétrécies.
 */
internal fun metricColumns(width: Float, gap: Float = 8f, target: Float = 180f): Int =
    (2..12).last { n -> n == 2 || (width - gap * (n - 1)) / n >= target }

/** Titre de catégorie (couleur de l'accent) + tuiles des données correspondantes, entrée en cascade. */
@Composable
private fun PidSection(title: String, pids: List<PidDef>, values: Map<String, Double>) {
    com.cardeck.app.ui.SectionLabel(title)
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
        val cols = metricColumns(maxWidth.value)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            pids.chunked(cols).forEachIndexed { i, row ->
                Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min).rise(i), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { p -> PidCard(p, values[p.id], Modifier.weight(1f).fillMaxHeight()) }
                    // Dernière rangée incomplète : les tuiles gardent la largeur des autres.
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** État vide (biscuit neutre qui tourne lentement), comme dans All Radio Tools. */
@Composable
internal fun EmptyNote(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) {
    com.cardeck.app.ui.EmptyStateCard(icon, title, text)
}

/** Tuile de mesure d'All Radio Tools : libellé, grande valeur alignée, unité, barre de niveau à la couleur de la rubrique. */
@Composable
private fun PidCard(p: PidDef, value: Double?, modifier: Modifier) {
    com.cardeck.app.ui.MetricTile(
        p.label, value?.let { p.text(it) } ?: "—",
        unit = p.unit, icon = p.icon,
        level = value?.let { ((it - p.min) / (p.max - p.min)).toFloat().coerceIn(0f, 1f) } ?: 0f,
        modifier = modifier,
    )
}
