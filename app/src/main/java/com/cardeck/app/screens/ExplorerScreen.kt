package com.cardeck.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Science
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.cardeck.app.AppViewModel
import com.cardeck.app.explorer.Bus
import com.cardeck.app.explorer.Explore
import com.cardeck.app.explorer.ExplorerData
import com.cardeck.app.explorer.Workshop
import com.cardeck.app.explorer.WorkshopAction
import com.cardeck.app.explorer.WorkshopPrompt
import com.cardeck.app.explorer.WorkshopRun
import com.cardeck.app.explorer.WorkshopScenario
import com.cardeck.app.ui.BackBar
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.FilledBtn
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.PillBtn
import com.cardeck.app.ui.Radar
import com.cardeck.app.ui.T
import com.cardeck.app.ui.TextBtn
import com.cardeck.app.ui.TonalBtn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Résumé des découvertes enregistrées pour un véhicule. */
private class Summary(
    val ecus: Int, val can11: Int, val can29: Int, val k: Int, val answers: Int, val blocks: Int, val bus: Int, val snaps: Int, val drives: Int,
    val knocks: Int, val clues: Int, val uds: List<Pair<String, Int>>, val names: Map<String, String>, val workshops: List<WorkshopRun>,
    /** L'atelier a de quoi relever : des blocs de calculateurs (hors ligne K), des mesures OBD ou des trames du bus. */
    val readable: Boolean,
)

private fun summarize(d: ExplorerData) = Summary(
    d.ecus.size, d.ecus.values.count { it.bus == Bus.Can11 }, d.ecus.values.count { it.bus == Bus.Can29 }, d.ecus.values.count { it.bus == Bus.K },
    d.answers.size, d.dataBlocks().size, d.bus.size, d.history.size, d.drives.size, d.knocks.size, d.mergedDriveClues().size,
    d.ecus.values.filter { it.proto == "uds" && it.bus != Bus.K && it.key !in ExplorerData.UDS_SKIPPED }.map { it.key to (d.progress["22:${it.key}"] ?: 0) },
    d.names(), d.workshops.toList(),
    d.bus.isNotEmpty() || d.answers.keys.any { it.startsWith("OBD:01") } || d.dataBlocks().any { d.ecus[it.first]?.bus != Bus.K },
)

/** Explorateur : balayage à l'arrêt ou enregistrement en roulant, choisi selon l'état de la voiture au lancement. */
@Composable
fun ExplorerScreen(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm) ?: return
    val ex = vm.explorer
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val (_, connKind) = connStatus(vm, v)
    val connected = connKind == ConnKind.Ok
    val scroll = rememberScrollState()
    var summary by remember { mutableStateOf<Summary?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    LaunchedEffect(v.id, ex.refresh) {
        summary = withContext(Dispatchers.IO) { summarize(ExplorerData.load(java.io.File(vm.explorerDir(v.id), "decouvertes.json"))) }
    }
    // Écran allumé pendant l'exploration : elle peut durer longtemps.
    val view = LocalView.current
    DisposableEffect(ex.running) {
        view.keepScreenOn = ex.running
        onDispose { view.keepScreenOn = false }
    }

    Column(Modifier.fillMaxSize()) {
        BackBar("Explorateur", scroll.value > 48, { vm.back() })
        Column(Modifier.weight(1f).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            T(
                "Explorez ${v.nickname} : l'explorateur découvre tous ses calculateurs et tout ce qu'ils acceptent de donner, " +
                    "puis vous pouvez exporter les résultats. Voiture à l'arrêt, c'est le balayage complet ; voiture qui roule, " +
                    "c'est l'enregistrement en roulant.",
                14, c.onv, lineHeight = 20,
            )
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.sf1).padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Ico(Icons.Rounded.Lock, 20, c.onv)
                T(
                    "Lecture seule garantie : seuls les services de lecture partent vers la voiture, jamais d'effacement, d'écriture, de pilotage ni de déverrouillage. " +
                        "Les adresses 7F1 / 7F9 (airbags, ISO 26021) ne sont jamais interrogées.",
                    13, c.onv, lineHeight = 18,
                )
            }

            if (ex.running) Running(vm, summary?.names.orEmpty())
            else {
                ex.done?.let { msg ->
                    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.sc).padding(14.dp)) { T(msg, 14, c.osc, lineHeight = 20) }
                }
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(88.dp).clip(CircleShape).background(c.pc), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.TravelExplore, 44, c.opc) }
                    T("🅿️ À l'arrêt : balayage complet", 15, weight = 600, modifier = Modifier.padding(top = 16.dp))
                    T(
                        "Contact mis, moteur au ralenti de préférence. Recherche des calculateurs (CAN 11 et 29 bits, ligne K), identification, " +
                            "blocs constructeur, identifiants UDS par tranches de 10 000, lecture mémoire, carte du bus. Interrompu, il reprend où il s'était arrêté.",
                        13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 4.dp),
                    )
                    T("🚗 En roulant : enregistrement", 15, weight = 600, modifier = Modifier.padding(top = 14.dp))
                    T(
                        "Lancez une fois parti : mesures OBD, blocs constructeur et bus enregistrés ensemble, puis pistes de décodage et cartes moteur. " +
                            "Il s'arrête quand vous le demandez ou au contact coupé.",
                        13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 4.dp),
                    )
                    Box(Modifier.padding(top = 20.dp)) {
                        FilledBtn("Lancer l'exploration", { vm.startExplore() }, enabled = connected)
                    }
                    if (!connected) T("Connectez d'abord le boîtier OBD2.", 12, c.onv, modifier = Modifier.padding(top = 6.dp))
                }
                // Recherche ciblée : les octets des blocs du moteur qui réagissent comme un retard d'allumage dû au cliquetis.
                // Réservée aux voitures qui ont été rétro-ingéniées pour ça (Swift Sport ZC33S).
                if (v.template.knockSearch) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(72.dp).clip(CircleShape).background(c.tc), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.Whatshot, 36, c.otc) }
                    T("💥 Recherche du cliquetis", 15, weight = 600, modifier = Modifier.padding(top = 14.dp))
                    T(
                        "Moteur chaud, en roulant : lancez, puis faites plusieurs reprises franches en 3e ou 4e, pied au plancher de 1 500 à 4 000 tr/min, " +
                            "sur une route dégagée et sans regarder l'écran. CarDeck lit au plus vite l'avance à l'allumage, la charge et les blocs du moteur, " +
                            "puis classe les octets qui réagissent comme un retard dû au cliquetis. Partagez ensuite les résultats.",
                        13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 4.dp),
                    )
                    Box(Modifier.padding(top = 16.dp)) {
                        FilledBtn("Lancer la recherche", { vm.startExplore(knock = true) }, enabled = connected)
                    }
                }
                // Atelier : à l'arrêt, une commande mise dans chaque position à la demande, pour trouver l'octet qui la suit.
                val readable = summary?.readable == true
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(72.dp).clip(CircleShape).background(c.sc), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.Science, 36, c.osc) }
                    T("🧪 Atelier : trouver une commande", 15, weight = 600, modifier = Modifier.padding(top = 14.dp))
                    T(
                        "Voiture à l'arrêt : choisissez une commande (pédale, volant, portière, clignotant…), puis mettez-la dans chaque position " +
                            "quand CarDeck vous le demande. Il relève les blocs des calculateurs, les mesures OBD et les trames du bus, " +
                            "et cherche les octets qui suivent la commande.",
                        13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 4.dp),
                    )
                    Box(Modifier.padding(top = 16.dp)) {
                        FilledBtn("Choisir une commande", { picker = true }, enabled = connected && readable)
                    }
                    if (summary != null && !readable) T("Lancez d'abord un balayage à l'arrêt : il trouve ce que l'atelier relève.", 12, c.onv, align = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
                }
                summary?.let { s -> Results(s) }
                if ((summary?.answers ?: 0) > 0 || (summary?.ecus ?: 0) > 0) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                        TextBtn("Partager les résultats", {
                            scope.launch {
                                val zip = withContext(Dispatchers.IO) { runCatching { vm.explorerZip(v.id) }.getOrNull() }
                                if (zip != null) shareFile(ctx, zip, "application/zip", "Résultats de l'exploration") else vm.showSnack("Rien à partager pour l'instant")
                            }
                        }, Icons.Rounded.Share)
                        TextBtn("Tout effacer", { confirmClear = true }, Icons.Rounded.DeleteOutline, color = c.e)
                    }
                }
            }
        }
    }

    if (picker) {
        AlertDialog(
            onDismissRequest = { picker = false },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Quelle commande ?", 22, lineHeight = 28) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    T("Voiture à l'arrêt, contact mis. L'atelier s'arrête si elle se met à rouler.", 13, c.onv, lineHeight = 18)
                    Workshop.SCENARIOS.groupBy { it.group }.forEach { (group, list) ->
                        T(group, 13, c.p, 600, modifier = Modifier.padding(top = 14.dp, bottom = 2.dp))
                        list.forEach { sc ->
                            ScenarioRow(sc) { picker = false; vm.startExplore(workshop = sc) }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton({ picker = false }) { T("Annuler", 14, c.p, 500) } },
        )
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Effacer les découvertes ?", 22, lineHeight = 28) },
            text = { T("Calculateurs trouvés, réponses, enregistrements en roulant, ateliers et rapport de ${v.nickname} seront supprimés. Le prochain balayage repartira de zéro.", 14, c.onv, lineHeight = 20) },
            confirmButton = { TextButton({ confirmClear = false; vm.clearExplorer(v.id) }) { T("Effacer", 14, c.e, 600) } },
            dismissButton = { TextButton({ confirmClear = false }) { T("Annuler", 14, c.p, 500) } },
        )
    }
}

@Composable
private fun ScenarioRow(sc: WorkshopScenario, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        T(sc.emoji, 18)
        T(sc.label, 15)
    }
}

@Composable
private fun Running(vm: AppViewModel, names: Map<String, String>) {
    val c = Cd.c
    val ex = vm.explorer
    val prompt = ex.prompt
    if (prompt != null && prompt.findings != null) WorkshopFindings(vm, prompt, prompt.findings, names)
    else if (prompt != null) WorkshopStep(vm, prompt)
    else Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Radar(
            160.dp, true,
            when {
                ex.mode == "Enregistrement en roulant" -> Icons.Rounded.DirectionsCar
                ex.mode?.startsWith("Atelier") == true -> Icons.Rounded.Science
                else -> Icons.Rounded.Memory
            },
        )
        T(ex.mode ?: "Préparation…", 18, weight = 600, modifier = Modifier.padding(top = 12.dp))
        if (ex.stepTotal > 0) T("Étape ${ex.stepIndex}/${ex.stepTotal} · ${ex.stepName}", 14, c.onv, align = TextAlign.Center, modifier = Modifier.padding(top = 2.dp))
        else T(ex.stepName, 14, c.onv)
        ex.detailText?.let { T(it, 12, c.onv, mono = true, align = TextAlign.Center, modifier = Modifier.padding(top = 6.dp), lineHeight = 16) }
        ex.progress?.let { p ->
            Box(Modifier.fillMaxWidth().padding(top = 12.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(c.sf4)) {
                Box(Modifier.fillMaxWidth(p.coerceIn(0f, 1f)).fillMaxSize().background(c.p))
            }
        }
        Row(
            Modifier.padding(top = 16.dp).height(48.dp).clip(RoundedCornerShape(24.dp)).background(c.e).clickable { vm.stopExplore() }.padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { Ico(Icons.Rounded.Stop, 20, c.oe); T("Arrêter", 14, c.oe, 600) }
        T("Tout ce qui est trouvé est enregistré au fur et à mesure.", 12, c.onv, modifier = Modifier.padding(top = 8.dp))
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        T("Journal", 14, weight = 600)
        if (ex.lines.isEmpty()) T("…", 12, c.onv)
        ex.lines.take(60).forEachIndexed { i, l -> T(l, 12, c.on, mono = true, lineHeight = 16, modifier = Modifier.alpha(if (i < 8) 1f else .7f)) }
    }
}

/** Atelier : position à prendre, puis relevé quand l'utilisateur confirme. */
@Composable
private fun WorkshopStep(vm: AppViewModel, p: WorkshopPrompt) {
    val c = Cd.c
    val sc = p.scenario
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T(sc.emoji, 20)
            T(sc.label, 16, weight = 600)
        }
        T("Étape ${p.step}/${p.total}", 13, c.onv, modifier = Modifier.padding(top = 2.dp))
        Box(
            Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(24.dp)).background(c.pc).padding(horizontal = 16.dp, vertical = 24.dp),
            contentAlignment = Alignment.Center,
        ) { T(sc.states[p.state], 22, c.opc, 600, align = TextAlign.Center, lineHeight = 28) }
        T(sc.hint, 13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 12.dp))
        p.warning?.let { w ->
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(16.dp)).background(c.ec).padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { T("⚠️", 14); T(w, 13, c.oec, lineHeight = 18) }
        }
        Box(Modifier.padding(top = 18.dp)) { FilledBtn("C'est fait : relever", { vm.explorer.answer(WorkshopAction.Ready) }) }
        T("Gardez la position jusqu'à la fin du relevé.", 12, c.onv, align = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        Box(Modifier.padding(top = 6.dp)) { TextBtn("Arrêter l'atelier", { vm.stopExplore() }, Icons.Rounded.Stop, color = c.e) }
    }
}

/** Atelier : pistes après un tour, puis un tour de plus ou la fin. */
@Composable
private fun WorkshopFindings(vm: AppViewModel, p: WorkshopPrompt, found: List<Workshop.Candidate>, names: Map<String, String>) {
    val c = Cd.c
    val sc = p.scenario
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.sf1).padding(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T(sc.emoji, 20)
            T(sc.label, 16, weight = 600)
        }
        T("${p.step} positions relevées", 13, c.onv, modifier = Modifier.padding(top = 2.dp))
        if (found.isEmpty()) {
            T(
                "Aucune piste pour l'instant : rien de ce qui a été lu ne suit la commande. Faites un tour de plus, ou relancez un balayage " +
                    "à l'arrêt si elle passe par un calculateur pas encore trouvé.",
                13, c.onv, align = TextAlign.Center, lineHeight = 18, modifier = Modifier.padding(top = 14.dp),
            )
        } else {
            Column(Modifier.fillMaxWidth().padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                found.take(6).forEach { f -> Clue(sc, f, names) }
            }
            if (found.size > 6) T("Et ${found.size - 6} autre(s) dans les résultats.", 12, c.onv, modifier = Modifier.padding(top = 6.dp))
        }
        T(
            "Un tour de plus confirme les bonnes pistes et écarte les coïncidences.",
            12, c.onv, align = TextAlign.Center, lineHeight = 16, modifier = Modifier.padding(top = 12.dp),
        )
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            TonalBtn("Encore un tour", { vm.explorer.answer(WorkshopAction.More) }, Icons.Rounded.Refresh)
            PillBtn("Terminer", { vm.explorer.answer(WorkshopAction.Finish) }, icon = Icons.Rounded.Check, height = 40.dp)
        }
    }
}

/** Une piste : source, où regarder, valeur lue dans chaque position, confiance. */
@Composable
private fun Clue(sc: WorkshopScenario, f: Workshop.Candidate, names: Map<String, String>) {
    val c = Cd.c
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.sf3).padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T(Workshop.source(f.key, names), 13, weight = 600, modifier = Modifier.weight(1f))
            val conf = Workshop.confidence(f)
            T(conf, 11, if (conf == "à confirmer") c.onv else c.p, 600)
        }
        T(Workshop.where(f), 12, c.onv, mono = true)
        sc.states.forEachIndexed { i, st ->
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                T(st, 12, c.onv, modifier = Modifier.weight(1f))
                T(f.values.getOrElse(i) { "—" }, 12, weight = 500, mono = true)
            }
        }
    }
}

@Composable
private fun Results(s: Summary) {
    val c = Cd.c
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        T("Découvertes", 16, weight = 600, modifier = Modifier.padding(bottom = 4.dp))
        if (s.ecus == 0 && s.answers == 0) { T("Rien pour l'instant : lancez un balayage à l'arrêt.", 13, c.onv); return@Column }
        Line("Calculateurs", "${s.ecus}" + listOfNotNull(
            s.can11.takeIf { it > 0 }?.let { "$it CAN 11 bits" }, s.can29.takeIf { it > 0 }?.let { "$it CAN 29 bits" }, s.k.takeIf { it > 0 }?.let { "$it ligne K" },
        ).joinToString(", ").let { if (it.isEmpty()) "" else " ($it)" })
        Line("Réponses positives", "${s.answers}")
        Line("Blocs constructeur", "${s.blocks}")
        Line("Identifiants actifs sur le bus", "${s.bus}")
        Line("Instantanés pour la corrélation", "${s.snaps}")
        Line("Enregistrements en roulant", "${s.drives}")
        if (s.drives > 0) Line("Pistes de décodage en roulant", "${s.clues}")
        if (s.knocks > 0) Line("Recherches du cliquetis", "${s.knocks}")
        if (s.workshops.isNotEmpty()) Line("Ateliers de décodage", "${s.workshops.size}")
        s.uds.forEach { (k, n) -> Line("UDS $k", "$n / ${Explore.UDS_TOTAL}" + if (n >= Explore.UDS_TOTAL) " ✅" else "") }
        if (s.workshops.isNotEmpty()) {
            T("Pistes des ateliers", 13, weight = 600, modifier = Modifier.padding(top = 6.dp))
            s.workshops.forEach { r ->
                val sc = Workshop.scenario(r.scenario)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    T(sc?.emoji ?: "🧪", 13)
                    Column(Modifier.weight(1f)) {
                        T(r.label, 13, weight = 500)
                        val best = r.candidates.firstOrNull()
                        if (best == null) T("Aucune piste", 12, c.onv)
                        else T("${Workshop.source(best.key, s.names)} · ${Workshop.where(best)} · ${Workshop.confidence(best)}", 12, c.onv, lineHeight = 16)
                    }
                }
            }
        }
        if (s.names.isNotEmpty()) {
            T("Identifiés", 13, weight = 600, modifier = Modifier.padding(top = 6.dp))
            s.names.forEach { (k, n) -> T("$k → $n", 12, c.onv, mono = true) }
        }
    }
}

@Composable
private fun Line(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        T(label, 13, Cd.c.onv, modifier = Modifier.weight(1f))
        T(value, 13, weight = 500)
    }
}

