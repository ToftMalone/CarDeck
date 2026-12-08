package com.cardeck.app.car

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.ui.graphics.vector.ImageVector
import com.cardeck.app.data.DashGauges
import com.cardeck.app.data.Gauge
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.VehicleProfile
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

    /** Rubriques de l'accueil. */
    fun tabs(): List<Node> = listOf(
        Node(DASH, tr("Tableau de bord"), browsable = true, icon = Icons.Rounded.Speed),
        Node(SPORT, tr("Tableau Sport"), browsable = true, icon = Icons.Rounded.Bolt),
        Node(DATA, tr("Données"), browsable = true, icon = Icons.AutoMirrored.Rounded.FormatListBulleted),
    )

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
