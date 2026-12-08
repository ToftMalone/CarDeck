package com.cardeck.app.car

import com.cardeck.app.R
import com.cardeck.app.data.DashGauges
import com.cardeck.app.data.Gauge
import com.cardeck.app.data.PidDef
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.VehicleProfile
import com.cardeck.app.data.tr

/*
 * CarDeck sur l'écran de la voiture (Android Auto), présentée comme une application « média » : c'est la seule forme
 * qu'Android Auto accepte pour une application installée hors Google Play (option développeur « Sources inconnues »).
 * Les onglets et les listes tiennent lieu de menus, chaque donnée est un « titre », et l'écran de lecture affiche en grand
 * la donnée choisie. Ici, le contenu seul (sans Android) : arborescence, textes et donnée affichée.
 */
object CarMedia {
    const val ROOT = "root"
    const val DASH = "dash"
    const val SPORT = "sport"
    const val DATA = "data"

    /** Élément affiché quand il n'y a rien à lire (pas de véhicule, boîtier non connecté, contact coupé). */
    const val STATUS = "status"

    private const val GAUGE = "g:"
    private const val STD_CAT = "c:s:"
    private const val TPL_CAT = "c:t:"
    const val NO_VALUE = "—"

    /** Autres valeurs rappelées sous la donnée affichée. */
    private const val SUMMARY = 3

    /** Ce que CarDeck sait à un instant donné. [status] : état du suivi (texte du service de trajets), null s'il est arrêté. */
    class State(
        val vehicle: VehicleProfile?,
        val connected: Boolean,
        val supported: Set<Int>?,
        val values: Map<String, Double>,
        val status: String?,
    )

    /** Élément d'une liste : onglet ou rubrique ([browsable]), sinon donnée ou état. [icon] : ressource (0 = aucune). */
    data class Node(val id: String, val title: String, val subtitle: String? = null, val browsable: Boolean = false, val icon: Int = 0)

    /** Écran de lecture. [live] : des données sont lues (sinon, [title] dit ce qui manque). */
    data class Playing(val id: String, val title: String, val subtitle: String, val live: Boolean, val gauge: Gauge?)

    /** Contenu de [parent], null s'il n'existe pas. */
    fun children(parent: String, s: State): List<Node>? = when {
        parent == ROOT -> listOf(
            Node(DASH, tr("Tableau de bord"), browsable = true, icon = R.drawable.ic_car_speed),
            Node(SPORT, tr("Tableau Sport"), browsable = true, icon = R.drawable.ic_car_sport),
            Node(DATA, tr("Données"), browsable = true, icon = R.drawable.ic_car_list),
        )
        parent == DASH || parent == SPORT -> gauges(s, parent == SPORT)?.map { node(it) } ?: listOf(blocked(s)!!)
        parent == DATA -> blocked(s)?.let { listOf(it) } ?: categories(s)
        parent.startsWith(STD_CAT) -> stdDefs(s).filter { it.category == parent.removePrefix(STD_CAT) }.takeIf { it.isNotEmpty() }?.map { node(it, s) }
        parent.startsWith(TPL_CAT) -> s.vehicle?.template?.pids?.filter { it.category == parent.removePrefix(TPL_CAT) }?.takeIf { it.isNotEmpty() }?.map { node(it, s) }
        else -> null
    }

    /** Écran de lecture pour la donnée [focus] (identifiant d'élément) ; la vitesse si elle n'est pas choisie ou plus fournie. */
    fun playing(s: State, focus: String?): Playing {
        blocked(s)?.let { return Playing(STATUS, it.title, it.subtitle.orEmpty(), false, null) }
        val g = find(s, focus) ?: find(s, GAUGE + "std0D") ?: dash(s).first()
        // Sous la donnée choisie : son nom, puis les autres valeurs du tableau de bord. La carte média d'Android Auto (sous la
        // navigation, par exemple) n'affiche que ces deux lignes : elle donne ainsi l'essentiel sans ouvrir CarDeck.
        val others = gauges(s, false).orEmpty().filter { key(it.def.id) != key(g.def.id) && it.value != null }.take(SUMMARY).map { valueText(it.def, it.value) }
        return Playing(GAUGE + key(g.def.id), valueText(g.def, g.value), (listOf(tr(g.def.label)) + others).joinToString(" · "), true, g)
    }

    /** Donnée suivante ([step] = 1) ou précédente (−1) parmi celles des deux tableaux de bord ; null s'il n'y a rien à lire. */
    fun next(s: State, focus: String?, step: Int): String? {
        if (blocked(s) != null) return null
        val ids = dash(s).map { GAUGE + key(it.def.id) }.distinct()
        if (ids.isEmpty()) return null
        val i = ids.indexOf(playing(s, focus).id)
        return ids[if (i < 0) 0 else Math.floorMod(i + step, ids.size)]
    }

    /** Un élément désigne-t-il une donnée (et non un onglet, une rubrique ou l'état) ? */
    fun isGauge(id: String?): Boolean = id != null && id.startsWith(GAUGE)

    // ------------------------------------------------------------ Détail

    /** Ce qui empêche d'afficher des données, null si tout va bien. */
    private fun blocked(s: State): Node? = when {
        s.vehicle == null -> Node(STATUS, tr("Aucun véhicule"), tr("Ajoutez un véhicule dans CarDeck, sur le téléphone."))
        !s.connected -> Node(STATUS, tr("Boîtier non connecté"), s.status?.let { tr(it) } ?: tr("Appuyez pour lancer la connexion."))
        s.supported == null -> Node(STATUS, tr("Lecture des données disponibles…"), tr("Mettez le contact."))
        else -> null
    }

    private fun gauges(s: State, sport: Boolean): List<Gauge>? {
        val v = s.vehicle ?: return null
        if (blocked(s) != null) return null
        val tpl = v.template
        return DashGauges.gauges(sport, s.values, s.supported, tpl.pids.map { it.id }.toSet(), if (sport) tpl.pids.filter { it.id in tpl.dashSport } else emptyList())
    }

    private fun dash(s: State): List<Gauge> = gauges(s, false).orEmpty() + gauges(s, true).orEmpty()

    private fun stdDefs(s: State): List<PidDef> = s.supported?.let { StdPids.forSupported(it) }.orEmpty()

    private fun categories(s: State): List<Node> {
        val std = stdDefs(s)
        val tpl = s.vehicle?.template
        return StdPids.CATEGORIES.filter { cat -> std.any { it.category == cat } }.map { Node(STD_CAT + it, tr(it), browsable = true) } +
            tpl?.pids.orEmpty().map { it.category }.distinct().map { Node(TPL_CAT + it, tr(it) + " · " + tpl!!.model, browsable = true) }
    }

    /** La consommation change d'unité (L/100 km en roulant, L/h à l'arrêt) : c'est la même donnée pour l'écran de lecture. */
    private fun key(id: String) = if (id == DashGauges.CONSO_H.id) DashGauges.CONSO_100.id else id

    private fun find(s: State, focus: String?): Gauge? {
        if (!isGauge(focus)) return null
        val id = focus!!.removePrefix(GAUGE)
        dash(s).firstOrNull { key(it.def.id) == id }?.let { return it }
        val def = stdDefs(s).firstOrNull { it.id == id } ?: s.vehicle?.template?.pids?.firstOrNull { it.id == id } ?: return null
        return Gauge(def, s.values[id], null)
    }

    private fun node(g: Gauge) = Node(GAUGE + key(g.def.id), valueText(g.def, g.value), listOfNotNull(tr(g.def.label), g.note?.let { tr(it) }).joinToString(" · "))

    private fun node(d: PidDef, s: State) = Node(GAUGE + d.id, valueText(d, s.values[d.id]), tr(d.label))

    /** « 92 km/h », « Enfoncée », ou un tiret tant que la donnée n'a pas été lue. */
    fun valueText(d: PidDef, v: Double?): String {
        if (v == null || v.isNaN()) return NO_VALUE
        return if (d.states != null) tr(d.text(v)) else "${d.text(v)} ${tr(d.unit)}".trim()
    }
}
