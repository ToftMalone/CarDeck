package com.cardeck.app.car

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Troubleshoot
import androidx.compose.ui.graphics.vector.ImageVector
import com.cardeck.app.data.DashGauges
import com.cardeck.app.data.DtcCatalog
import com.cardeck.app.data.DtcScan
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.Gauge
import com.cardeck.app.data.PerfKind
import com.cardeck.app.data.PerfRun
import com.cardeck.app.data.PerfTimer
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.VehicleProfile
import com.cardeck.app.data.agoLabel
import com.cardeck.app.data.fr
import com.cardeck.app.data.tr

/*
 * Contenu de CarDeck sur l'écran de la voiture (Android Auto), sans rien d'Android : rubriques, données et textes. Les
 * écrans à modèles (CarScreens) le mettent en forme. Règle d'Android Auto : un écran peut se rafraîchir autant qu'il veut
 * tant que le nombre d'éléments et leurs titres ne changent pas. Le titre d'un élément est donc le nom de la donnée (qui
 * ne bouge pas) et sa valeur est le texte en dessous.
 */
object CarContent {
    const val DASH = "dash"
    const val SPORT = "sport"
    const val DATA = "data"
    const val DIAG = "diag"
    const val PERF = "perf"
    const val EXPLORER = "explorer"
    const val VEHICLES = "vehicles"

    private const val STD_CAT = "c:s:"
    private const val TPL_CAT = "c:t:"
    const val NO_VALUE = "—"

    /** Ce que CarDeck sait à un instant donné. [status] : état du suivi (texte du service de trajets), null s'il est arrêté. */
    class State(
        val vehicle: VehicleProfile?,
        val connected: Boolean,
        val supported: Set<Int>?,
        val values: Map<String, Double>,
        val status: String?,
    )

    /** Élément d'un écran : rubrique à ouvrir ([browsable]) ou donnée ([title] = son nom, [text] = sa valeur). */
    data class Node(val id: String, val title: String, val text: String? = null, val browsable: Boolean = false, val icon: ImageVector? = null)

    /**
     * Cartes de l'accueil, les mêmes que sur le téléphone (sans les trajets), plus le choix du véhicule. [codes] : défauts
     * du dernier diagnostic (null : jamais fait).
     */
    fun home(s: State, codes: Int?): List<Node> = listOf(
        Node(DASH, tr("Tableau de bord"), blocked(s)?.first ?: tr("Connecté"), true, Icons.Rounded.Dashboard),
        Node(DATA, tr("Données OBD2"), null, true, Icons.Rounded.Memory),
        Node(DIAG, tr("Diagnostic"), codes?.let { faults(it) }, true, Icons.Rounded.Troubleshoot),
        Node(PERF, tr("Performances"), null, true, Icons.Rounded.Timer),
        Node(EXPLORER, tr("Explorateur"), null, true, Icons.Rounded.TravelExplore),
        Node(VEHICLES, tr("Véhicule"), s.vehicle?.nickname, true, Icons.Rounded.DirectionsCar),
    )

    /** Ces cartes ont besoin de données en direct : elles ne s'ouvrent pas tant qu'il n'y a rien à lire. */
    fun needsData(id: String) = id == DASH || id == DATA

    // ------------------------------------------------------------ Diagnostic

    fun faults(n: Int): String = if (n == 0) tr("Aucun défaut") else tr("$n défaut(s)")

    /** Dernier diagnostic : nombre de défauts et date. */
    fun diagLast(scan: DtcScan?): String = scan?.let { "${faults(it.codes.size)} · ${tr(agoLabel(it.t))}" } ?: tr("Aucun diagnostic pour l'instant")

    /** Ligne « Lancer un diagnostic » : étape en cours, ou ce qui empêche de le lancer, ou rien. */
    fun diagRun(scanning: Boolean, step: Int, steps: List<String>, connected: Boolean, moving: Boolean): String? = when {
        scanning -> "${(step + 1).coerceAtMost(steps.size)}/${steps.size} · ${tr(steps.getOrElse(step) { steps.last() })}"
        !connected -> tr("Boîtier non connecté")
        moving -> tr("Disponible uniquement à l'arrêt")
        else -> null
    }

    fun codeTitle(c: FoundCode, brand: String?): String = "${c.code} · ${tr(DtcCatalog.info(c.code, brand).title)}"

    fun codeText(c: FoundCode, brand: String?): String = "${tr(c.status.label)} · ${tr(DtcCatalog.info(c.code, brand).sev.label)}"

    /** Fiche d'un code défaut : système, gravité, description, causes et recommandations. */
    fun codeDetail(c: FoundCode, brand: String?): String {
        val d = DtcCatalog.info(c.code, brand)
        return buildString {
            append("${tr(d.sys.label)} · ${tr(d.sev.label)} · ${tr(c.status.label)}")
            d.desc?.let { append("\n\n${tr(it)}") }
            if (d.causes.isNotEmpty()) append("\n\n" + d.causes.joinToString("\n") { "• ${tr(it)}" })
            if (d.recos.isNotEmpty()) append("\n\n" + d.recos.joinToString("\n") { "• ${tr(it)}" })
        }
    }

    // ------------------------------------------------------------ Performances

    private fun secs(ms: Long) = "${fr(ms / 1000.0, 2)} s"

    /** Résultat d'un essai : distance d'arrêt pour un freinage, temps sinon. */
    private fun result(kind: PerfKind, timeMs: Long, distanceM: Double?): String =
        if (kind.braking && distanceM != null) "${fr(distanceM, 1)} m · ${secs(timeMs)}" else secs(timeMs)

    /** Meilleur essai enregistré de l'épreuve, ou un tiret. */
    fun perfBest(kind: PerfKind, runs: List<PerfRun>): String =
        runs.filter { it.kind == kind }.minByOrNull { it.score }?.let { result(kind, it.timeMs, it.distanceM) } ?: NO_VALUE

    /** Où en est le chrono : ce qu'il attend, prêt, ou en cours (avec le temps écoulé [elapsedMs]). */
    fun perfState(kind: PerfKind, st: PerfTimer.State, elapsedMs: Long): String {
        val from = kind.fromKmh.toInt()
        return when (st.phase) {
            PerfTimer.Phase.Running -> "${tr("Chrono en cours…")} ${secs(elapsedMs)}"
            PerfTimer.Phase.Ready -> tr(
                when {
                    kind.standing -> "Prêt : accélérez à fond, le chrono part tout seul"
                    kind.braking -> "Prêt : freinez à fond, le chrono part sous $from km/h"
                    else -> "Prêt : accélérez à fond, le chrono part à $from km/h"
                },
            )
            PerfTimer.Phase.Waiting -> tr(
                when {
                    kind.standing -> "Arrêtez-vous complètement pour lancer un essai"
                    kind.braking -> "Dépassez $from km/h pour lancer un essai"
                    else -> "Passez sous $from km/h pour lancer un essai"
                },
            )
        }
    }

    /** Dernier essai de la séance : résultat, abandon et sa raison, ou un tiret. */
    fun perfLast(kind: PerfKind, out: PerfTimer.Outcome?): String = when (out) {
        is PerfTimer.Outcome.Done -> result(kind, out.timeMs, out.distanceM)
        is PerfTimer.Outcome.Failed -> tr("Essai abandonné : ${out.reason}")
        null -> NO_VALUE
    }

    // ------------------------------------------------------------ Explorateur

    /** État de l'exploration : mode et étape en cours, message de fin, ou invitation à la lancer. */
    fun explorerState(running: Boolean, mode: String?, stepIndex: Int, stepTotal: Int, stepName: String, done: String?): String = when {
        running -> listOfNotNull(mode?.let { tr(it) }, if (stepTotal > 0) "$stepIndex/$stepTotal" else null, stepName.takeIf { it.isNotBlank() }?.let { tr(it) })
            .joinToString(" · ").ifBlank { tr("Exploration en cours…") }
        done != null -> tr(done)
        else -> tr("Aucune exploration en cours")
    }

    /** Ce qui empêche d'afficher des données (titre, explication), null si tout va bien. */
    fun blocked(s: State): Pair<String, String>? = when {
        s.vehicle == null -> tr("Aucun véhicule") to tr("Ajoutez un véhicule dans CarDeck, sur le téléphone.")
        !s.connected -> tr("Boîtier non connecté") to (s.status?.let { tr(it) } ?: tr("Ouvrez CarDeck sur le téléphone."))
        s.supported == null -> tr("Lecture des données disponibles…") to tr("Mettez le contact.")
        else -> null
    }

    /** Ligne d'état de l'accueil : ce qui manque, sinon l'état du suivi (trajet en cours…). */
    fun status(s: State): String = blocked(s)?.let { "${it.first} · ${it.second}" } ?: s.status?.let { tr(it) } ?: tr("Connecté")

    /** Contenu de la rubrique [parent] ; null si elle n'existe pas ou s'il n'y a rien à lire ([blocked]). */
    fun children(parent: String, s: State): List<Node>? = when {
        blocked(s) != null -> null
        parent == DASH || parent == SPORT -> gauges(s, parent == SPORT).map { node(it) }
        parent == DATA -> categories(s)
        parent.startsWith(STD_CAT) -> stdDefs(s).filter { it.category == parent.removePrefix(STD_CAT) }.takeIf { it.isNotEmpty() }?.map { node(it, s) }
        parent.startsWith(TPL_CAT) -> s.vehicle?.template?.pids?.filter { it.category == parent.removePrefix(TPL_CAT) }?.takeIf { it.isNotEmpty() }?.map { node(it, s) }
        else -> null
    }

    private fun gauges(s: State, sport: Boolean): List<Gauge> {
        val tpl = s.vehicle!!.template
        return DashGauges.gauges(sport, s.values, s.supported, tpl.pids.map { it.id }.toSet(), if (sport) tpl.pids.filter { it.id in tpl.dashSport } else emptyList())
    }

    private fun stdDefs(s: State): List<PidDef> = s.supported?.let { StdPids.forSupported(it) }.orEmpty()

    private fun categories(s: State): List<Node> {
        val std = stdDefs(s)
        val tpl = s.vehicle?.template
        return StdPids.CATEGORIES.filter { cat -> std.any { it.category == cat } }.map { Node(STD_CAT + it, tr(it), browsable = true) } +
            tpl?.pids.orEmpty().map { it.category }.distinct().map { Node(TPL_CAT + it, tr(it) + " · " + tpl!!.model, browsable = true) }
    }

    /** La consommation change d'unité (L/100 km en roulant, L/h à l'arrêt) : c'est le même élément. */
    private fun key(id: String) = if (id == DashGauges.CONSO_H.id) DashGauges.CONSO_100.id else id

    private fun node(g: Gauge) = Node(key(g.def.id), tr(g.def.label), valueText(g.def, g.value), icon = g.def.icon)

    private fun node(d: PidDef, s: State) = Node(d.id, tr(d.label), valueText(d, s.values[d.id]), icon = d.icon)

    /** « 92 km/h », « Enfoncée », ou un tiret tant que la donnée n'a pas été lue. */
    fun valueText(d: PidDef, v: Double?): String {
        if (v == null || v.isNaN()) return NO_VALUE
        return if (d.states != null) tr(d.text(v)) else "${d.text(v)} ${tr(d.unit)}".trim()
    }
}
