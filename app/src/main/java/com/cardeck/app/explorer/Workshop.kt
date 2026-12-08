package com.cardeck.app.explorer

import com.cardeck.app.obd.Elm327
import kotlin.math.roundToLong

/**
 * Commande à trouver dans l'atelier de décodage : ses positions ([states], la première étant le repos), l'ordre où elles sont
 * demandées à chaque tour ([sequence]) et la consigne ([hint]).
 */
data class WorkshopScenario(
    val id: String,
    val emoji: String,
    val label: String,
    val group: String,
    val states: List<String>,
    val hint: String,
    /** Deux positions : repos, action, repos, action (une coïncidence passe rarement deux fois). */
    val sequence: List<Int> = if (states.size == 2) listOf(0, 1, 0, 1) else states.indices.toList(),
    /** Clignotant, feux de détresse : au repos le bit est fixe, en marche il bat. */
    val blinking: Boolean = false,
    /** Accélérateur : moteur coupé, contact mis (sinon le moteur monterait en régime). */
    val engineOff: Boolean = false,
)

/**
 * Consigne de l'atelier : position à prendre ([state], étape [step] sur [total]) ou, avec [findings], résultat d'un tour.
 * [warning] : la position est redemandée (moteur tournant alors qu'il doit être coupé).
 */
data class WorkshopPrompt(
    val scenario: WorkshopScenario,
    val state: Int,
    val step: Int,
    val total: Int,
    val findings: List<Workshop.Candidate>? = null,
    val warning: String? = null,
)

/** Réponse à une consigne : position prise (relever), un tour de plus, ou fin. */
enum class WorkshopAction { Ready, More, Finish }

/** Atelier déjà fait : dossier atelier/<dossier>/, commande, positions, nombre de relevés et pistes trouvées. */
data class WorkshopRun(
    val folder: String,
    val scenario: String,
    val label: String,
    val states: List<String>,
    val readings: Int,
    val candidates: List<Workshop.Candidate>,
)

/**
 * Atelier de décodage, voiture à l'arrêt : l'utilisateur met une commande dans chaque position (pédale relâchée puis enfoncée,
 * volant au centre puis tourné…) ; l'explorateur relève chaque fois tout ce qu'il sait lire (blocs constructeur, mesures OBD,
 * trames du bus) et [analyze] cherche les bits et octets qui suivent la position, et elle seule :
 *  - fixes dans chaque position et différents d'une position à l'autre (contacteur, portière…) ;
 *  - qui bougent un peu mais restent dans des plages bien séparées (volant, pédale) ;
 *  - qui battent dans la position « en marche » et restent fixes au repos (clignotant).
 * Ce qui bouge pendant qu'une position est tenue (compteur, mesure du moteur) est écarté. Chaque position est relevée deux fois
 * de suite, et les positions alternent (repos, action, repos, action…) : une coïncidence ne passe pas les deux tests.
 */
object Workshop {
    val SCENARIOS = listOf(
        WorkshopScenario(
            "frein", "🦶", "Pédale de frein", "Pédales", listOf("Pédale de frein relâchée", "Pédale de frein enfoncée"),
            "Appuyez franchement sur la pédale et gardez-la enfoncée pendant toute la lecture.",
        ),
        WorkshopScenario(
            "embrayage", "🦶", "Pédale d'embrayage", "Pédales", listOf("Embrayage relâché", "Embrayage enfoncé"),
            "Boîte manuelle : pédale enfoncée jusqu'au plancher pendant toute la lecture.",
        ),
        WorkshopScenario(
            "accelerateur", "🦶", "Pédale d'accélérateur", "Pédales", listOf("Accélérateur relâché", "Accélérateur à fond"),
            "Moteur coupé, contact mis : pédale au plancher pendant toute la lecture.", engineOff = true,
        ),
        WorkshopScenario(
            "volant", "🛞", "Volant", "Direction et boîte", listOf("Volant droit", "Volant tourné à gauche", "Volant tourné à droite"),
            "Moteur tournant de préférence (direction assistée) : un demi-tour de volant, tenu pendant toute la lecture.",
            sequence = listOf(0, 1, 0, 2),
        ),
        WorkshopScenario(
            "frein_main", "🅿️", "Frein à main", "Direction et boîte", listOf("Frein à main desserré", "Frein à main serré"),
            "Pied sur le frein pendant la lecture si la voiture est en pente.",
        ),
        WorkshopScenario(
            "marche_arriere", "↩️", "Marche arrière", "Direction et boîte", listOf("Point mort (ou P)", "Marche arrière engagée (R)"),
            "Pied sur le frein (et sur l'embrayage en boîte manuelle) pendant toute la lecture.",
        ),
        WorkshopScenario(
            "porte_conducteur", "🚪", "Portière conducteur", "Carrosserie", listOf("Portière conducteur fermée", "Portière conducteur ouverte"),
            "Portière grande ouverte pendant toute la lecture.",
        ),
        WorkshopScenario(
            "porte_passager", "🚪", "Portière passager", "Carrosserie", listOf("Portière passager fermée", "Portière passager ouverte"),
            "Portière grande ouverte pendant toute la lecture.",
        ),
        WorkshopScenario("coffre", "🧳", "Coffre", "Carrosserie", listOf("Coffre fermé", "Coffre ouvert"), "Coffre ouvert pendant toute la lecture."),
        WorkshopScenario("capot", "🔧", "Capot", "Carrosserie", listOf("Capot fermé", "Capot ouvert"), "Capot ouvert et maintenu pendant toute la lecture."),
        WorkshopScenario(
            "ceinture", "🔒", "Ceinture conducteur", "Carrosserie", listOf("Ceinture détachée", "Ceinture bouclée"),
            "Ceinture du conducteur bouclée pendant toute la lecture.",
        ),
        WorkshopScenario(
            "feux", "💡", "Feux de croisement", "Éclairage", listOf("Feux éteints", "Feux de croisement allumés"),
            "Commodo sur les feux de croisement pendant toute la lecture.",
        ),
        WorkshopScenario(
            "clignotant_gauche", "⬅️", "Clignotant gauche", "Éclairage", listOf("Clignotants éteints", "Clignotant gauche en marche"),
            "Laissez clignoter pendant toute la lecture.", blinking = true,
        ),
        WorkshopScenario(
            "clignotant_droit", "➡️", "Clignotant droit", "Éclairage", listOf("Clignotants éteints", "Clignotant droit en marche"),
            "Laissez clignoter pendant toute la lecture.", blinking = true,
        ),
        WorkshopScenario(
            "warnings", "⚠️", "Feux de détresse", "Éclairage", listOf("Feux de détresse éteints", "Feux de détresse en marche"),
            "Laissez clignoter pendant toute la lecture.", blinking = true,
        ),
        WorkshopScenario(
            "clim", "❄️", "Climatisation", "Confort", listOf("Climatisation coupée", "Climatisation en marche"),
            "Moteur tournant : touche A/C allumée pendant toute la lecture.",
        ),
        WorkshopScenario(
            "autre", "🎛️", "Autre commande", "Confort", listOf("Position 1", "Position 2"),
            "Choisissez une commande (bouton, levier, réglage) : tenez la position 1, puis la position 2.",
        ),
    )

    fun scenario(id: String): WorkshopScenario? = SCENARIOS.firstOrNull { it.id == id }

    /** Un relevé : position tenue ([state]), instant (ms depuis le début) et ce qui a été lu, par source (une ou plusieurs trames). */
    data class Reading(val state: Int, val t: Long, val values: Map<String, List<IntArray>>)

    enum class Kind { Bit, Byte, Analog, Blink }

    /**
     * Piste. [key] = source (« 7E0:2101 » bloc d'un calculateur, « OBD:0111 » mesure OBD, « bus:2A0 » trame du bus) ;
     * [byte] = octet, compté à partir de 0 (après l'écho de la requête pour un bloc) ; [bit] = bit (7 = poids fort) ;
     * [pairWith] = octet voisin qui bouge aussi (valeur peut-être sur 16 bits) ; [signed] = valeur signée ;
     * [values] = ce qu'on lit dans chaque position (« — » si elle n'a pas été relevée) ; [readings] = relevés pris en compte ;
     * [switches] = changements de position suivis ; [clarity] = netteté (10 = tout ou rien, sans bruit).
     */
    data class Candidate(
        val key: String,
        val kind: Kind,
        val byte: Int,
        val bit: Int? = null,
        val pairWith: Int? = null,
        val signed: Boolean = false,
        val values: List<String>,
        val readings: Int,
        val switches: Int,
        val clarity: Double,
    )

    /** Netteté minimale d'une mesure : l'écart entre positions doit dépasser nettement la dispersion dans une position. */
    private const val MIN_CLARITY = 1.5

    /** Pistes gardées par source (une source qui change en entier ne doit pas noyer les autres). */
    private const val PER_SOURCE = 3

    /** Pistes, les plus sûres d'abord : celles qui ont suivi le plus de changements de position, puis les plus nettes. */
    fun analyze(s: WorkshopScenario, readings: List<Reading>, max: Int = 12): List<Candidate> {
        val covered = readings.map { it.state }.toSortedSet()
        if (covered.size < 2) return emptyList()
        val found = ArrayList<Candidate>()
        for (key in readings.flatMap { it.values.keys }.toSortedSet()) {
            val rs = readings.filter { !it.values[key].isNullOrEmpty() }
            if (rs.map { it.state }.toSet() != covered) continue
            // Au moins deux relevés par position : une valeur vue une seule fois ne prouve rien.
            if (covered.any { st -> rs.count { it.state == st } < 2 }) continue
            val switches = rs.sortedBy { it.t }.zipWithNext().count { (a, b) -> a.state != b.state }
            val frames = covered.associateWith { st -> rs.filter { it.state == st }.flatMap { it.values.getValue(key) } }
            val len = frames.values.flatten().minOf { it.size }
            val list = ArrayList<Candidate>()
            val analog = java.util.TreeMap<Int, Pair<Double, Boolean>>()
            for (i in 0 until len) list += byteCandidates(s, key, i, frames, rs.size, switches, analog)
            val (m, paired) = measures(s, key, len, frames, analog, rs.size, switches)
            // Les octets d'une mesure sur 16 bits ne sont pas des indicateurs : leurs bits ne sont pas des pistes à part.
            list.removeAll { it.byte in paired }
            list += m
            found += list.sortedByDescending { it.clarity }.take(PER_SOURCE)
        }
        return found.sortedWith(
            compareByDescending<Candidate> { it.switches }.thenByDescending { it.clarity }.thenBy { it.key }.thenBy { it.byte }.thenByDescending { it.bit ?: -1 },
        ).take(max)
    }

    /** Pistes d'un octet : bit ou octet fixe dans chaque position, bit qui bat ; une mesure est notée dans [analog] (netteté, signée). */
    private fun byteCandidates(
        s: WorkshopScenario, key: String, i: Int, frames: Map<Int, List<IntArray>>, readings: Int, switches: Int,
        analog: MutableMap<Int, Pair<Double, Boolean>>,
    ): List<Candidate> {
        val v = frames.mapValues { (_, fs) -> fs.map { it[i] } }
        val sets = v.mapValues { it.value.toSet() }
        fun values(f: (Int) -> String) = s.states.indices.map { st -> if (st in frames) f(st) else "—" }

        // 1) Octet fixe dans chaque position et différent d'une position à l'autre : un bit seul, ou l'octet entier.
        if (sets.values.all { it.size == 1 }) {
            val per = sets.mapValues { it.value.single() }
            if (per.values.toSet().size < 2) return emptyList()
            val first = per.values.first()
            val changed = per.values.fold(0) { acc, x -> acc or (x xor first) }
            if (Integer.bitCount(changed) == 1) {
                val b = Integer.numberOfTrailingZeros(changed)
                return listOf(Candidate(key, Kind.Bit, i, b, values = values { "${(per.getValue(it) shr b) and 1}" }, readings = readings, switches = switches, clarity = 10.0))
            }
            return listOf(Candidate(key, Kind.Byte, i, values = values { "%02X".format(per.getValue(it)) }, readings = readings, switches = switches, clarity = 10.0))
        }

        // 2) Valeur qui bouge un peu dans chaque position mais reste dans des plages séparées : une mesure (volant, pédale),
        // regroupée ensuite avec un octet voisin si elle est sur 16 bits ([measures]).
        val unsigned = separation(v)
        val signed = if (unsigned == null) separation(v.mapValues { (_, xs) -> xs.map(::s8) }) else null
        val clarity = unsigned ?: signed
        if (clarity != null) {
            analog[i] = clarity to (unsigned == null)
            return emptyList()
        }

        // 3) Bits fixes dans chaque position au milieu d'un octet qui bouge (compteur, autre mesure), ou bits qui battent.
        val moving = sets.values.fold(0) { acc, set -> acc or set.fold(0) { a, x -> a or (x xor set.first()) } }
        val out = ArrayList<Candidate>()
        for (b in 7 downTo 0) {
            val mask = 1 shl b
            val bits = v.mapValues { (_, xs) -> xs.map { (it shr b) and 1 }.toSet() }
            if (moving and mask != 0) {
                // Clignotant : fixe au repos (première position), il bat dans toutes les autres.
                if (s.blinking && 0 in bits && bits.getValue(0).size == 1 && bits.filterKeys { it != 0 }.values.all { it.size == 2 }) {
                    val rest = bits.getValue(0).single()
                    out += Candidate(key, Kind.Blink, i, b, values = values { if (it == 0) "fixe à $rest" else "clignote" }, readings = readings, switches = switches, clarity = 8.0)
                }
                continue
            }
            val per = bits.mapValues { it.value.single() }
            if (per.values.toSet().size < 2) continue
            // Entre deux bits qui bougent, c'est la retenue d'un compteur qui avance au rythme des relevés : une coïncidence.
            val below = b > 0 && moving and (mask shr 1) != 0
            val above = b < 7 && moving and (mask shl 1) != 0
            if (below && above) continue
            // Au-dessus ou au-dessous de ce qui bouge (indicateur à côté d'un compteur) : plausible ; au milieu : à confirmer.
            val clarity = when {
                moving < mask -> 6.0
                moving and (mask - 1) == 0 -> 5.0
                else -> 3.0
            }
            out += Candidate(key, Kind.Bit, i, b, values = values { "${per.getValue(it)}" }, readings = readings, switches = switches, clarity = clarity)
        }
        return out
    }

    /**
     * Mesures d'une source. Sur 16 bits : deux octets voisins qui bougent tous les deux pendant qu'une position est tenue, et
     * dont la valeur combinée reste serrée dans chaque position (moins d'un demi-pas de l'octet de poids fort : le poids faible
     * compense le poids fort, c'est une seule mesure) tout en séparant les positions ; dans l'ordre et le signe les plus nets.
     * Sinon, chaque octet qui sépare seul les positions ([analog]). Renvoie aussi les octets des mesures sur 16 bits.
     */
    private fun measures(
        s: WorkshopScenario, key: String, len: Int, frames: Map<Int, List<IntArray>>, analog: Map<Int, Pair<Double, Boolean>>, readings: Int, switches: Int,
    ): Pair<List<Candidate>, Set<Int>> {
        fun moves(j: Int) = frames.values.any { fs -> fs.map { it[j] }.toSet().size > 1 }
        fun values(f: (IntArray) -> Int) = s.states.indices.map { st -> frames[st]?.let { fs -> "≈ ${fs.map(f).average().roundToLong()}" } ?: "—" }
        val pairs = ArrayList<Triple<Pair<Int, Int>, Boolean, Double>>()
        for (i in 0 until len - 1) {
            if (!moves(i) || !moves(i + 1)) continue
            var best: Triple<Pair<Int, Int>, Boolean, Double>? = null
            for (p in listOf(i to i + 1, i + 1 to i)) for (sg in listOf(false, true)) {
                val w = frames.mapValues { (_, fs) -> fs.map { word(it, p.first, p.second, sg) } }
                if (w.values.any { xs -> xs.max() - xs.min() >= 128 }) continue
                val c = separation(w) ?: continue
                if (best == null || c > best.third) best = Triple(p, sg, c)
            }
            best?.let { pairs += it }
        }
        val out = ArrayList<Candidate>()
        val used = HashSet<Int>()
        for ((p, sg, c) in pairs.sortedByDescending { it.third }) {
            if (p.first in used || p.second in used) continue
            used += p.first; used += p.second
            out += Candidate(
                key, Kind.Analog, p.first, pairWith = p.second, signed = sg, values = values { word(it, p.first, p.second, sg) },
                readings = readings, switches = switches, clarity = c.coerceAtMost(9.0),
            )
        }
        for ((i, single) in analog) {
            if (i in used) continue
            val (c, sg) = single
            out += Candidate(
                key, Kind.Analog, i, signed = sg, values = values { if (sg) s8(it[i]) else it[i] },
                readings = readings, switches = switches, clarity = c.coerceAtMost(9.0),
            )
        }
        return out to used
    }

    private fun s8(x: Int) = if (x >= 0x80) x - 0x100 else x

    /** Valeur sur 16 bits : octet [hi] puis [lo], signée ou non. */
    private fun word(f: IntArray, hi: Int, lo: Int, signed: Boolean): Int {
        val w = (f[hi] shl 8) or f[lo]
        return if (signed && w >= 0x8000) w - 0x10000 else w
    }

    /** Positions dans des plages disjointes ? Netteté = plus petit écart entre deux positions ÷ (plus grande dispersion + 1). */
    private fun separation(v: Map<Int, List<Int>>): Double? {
        val ranges = v.values.map { xs -> xs.min() to xs.max() }.sortedBy { (lo, hi) -> lo.toLong() + hi }
        val gap = ranges.zipWithNext().minOf { (a, b) -> b.first - a.second }
        if (gap < 2) return null
        val spread = ranges.maxOf { it.second - it.first }
        val clarity = gap.toDouble() / (spread + 1)
        return if (clarity >= MIN_CLARITY) clarity else null
    }

    /** Réponse groupée du service 01 (41, puis PID et données à la suite) découpée par PID ; null si elle ne se découpe pas. */
    fun splitMode01(p: IntArray): Map<Int, IntArray>? {
        if (p.isEmpty() || p[0] != 0x41) return null
        val out = LinkedHashMap<Int, IntArray>()
        var i = 1
        while (i < p.size) {
            val pid = p[i]
            val n = Elm327.PID_LEN[pid] ?: return null
            if (i + 1 + n > p.size) return null
            out[pid] = p.copyOfRange(i + 1, i + 1 + n)
            i += 1 + n
        }
        return out
    }

    // ------------------------------------------------------------------ Textes

    /** Confiance d'une piste selon les changements de position qu'elle a suivis. */
    fun confidence(c: Candidate): String = when {
        c.switches >= 5 && c.clarity >= 6 -> "très probable"
        c.switches >= 3 && c.clarity >= 3 -> "probable"
        else -> "à confirmer"
    }

    /** D'où vient la piste : bloc d'un calculateur, mesure OBD ou trame du bus. */
    fun source(key: String, names: Map<String, String> = emptyMap()): String {
        val c = key.substringBefore(':')
        val req = key.substringAfter(':')
        return when (c) {
            "bus" -> "Trame du bus 0x$req"
            "OBD" -> "OBD, PID ${req.drop(2)}" + (req.drop(2).toIntOrNull(16)?.let { Explore.PIDS[it]?.name }?.let { " ($it)" } ?: "")
            else -> "Calculateur $c" + (names[c]?.let { " ($it)" } ?: "") + ", bloc ${req.chunked(2).joinToString(" ")}"
        }
    }

    /** Où regarder dans la source. */
    fun where(c: Candidate): String = when (c.kind) {
        Kind.Bit -> "octet ${c.byte}, bit ${c.bit} (masque 0x%02X)".format(1 shl (c.bit ?: 0))
        Kind.Blink -> "octet ${c.byte}, bit ${c.bit} (masque 0x%02X), clignote".format(1 shl (c.bit ?: 0))
        Kind.Byte -> "octet ${c.byte}"
        Kind.Analog -> (c.pairWith?.let { "octets ${c.byte} et $it (16 bits, poids fort en ${c.byte})" } ?: "octet ${c.byte}") +
            (if (c.signed) ", signé" else "")
    }

    fun kindLabel(k: Kind): String = when (k) {
        Kind.Bit -> "bit"
        Kind.Byte -> "octet"
        Kind.Analog -> "mesure"
        Kind.Blink -> "clignotement"
    }

    /** Relevés bruts, une ligne par trame : instant (ms), position, source, octets. */
    fun csv(s: WorkshopScenario, readings: List<Reading>): String {
        val sb = StringBuilder("t_ms,position,source,hex\n")
        for (r in readings) for ((key, frames) in r.values) for (f in frames) {
            sb.append(r.t).append(',').append(s.states[r.state].replace(',', ';')).append(',').append(key).append(',').append(Explore.hex(f)).append('\n')
        }
        return sb.toString()
    }

    /** Tableau Markdown des pistes (une colonne par position). */
    fun table(s: WorkshopScenario, list: List<Candidate>, names: Map<String, String>): String {
        val sb = StringBuilder()
        sb.append("| Source | Où | Type | ").append(s.states.joinToString(" | ")).append(" | Confiance |\n")
        sb.append("|---|---|---|").append(s.states.joinToString("") { "---|" }).append("---|\n")
        for (c in list) {
            sb.append("| ${source(c.key, names)} | ${where(c)} | ${kindLabel(c.kind)} | ").append(c.values.joinToString(" | ") { "`$it`" })
                .append(" | ${confidence(c)} (${c.switches} changements, ${c.readings} relevés) |\n")
        }
        return sb.toString()
    }

    fun markdown(s: WorkshopScenario, readings: List<Reading>, found: List<Candidate>, names: Map<String, String>, vehicle: String, version: String, date: String): String {
        val sb = StringBuilder()
        fun a(x: String = "") = sb.append(x).append('\n')
        a("# Atelier de décodage — ${s.label}")
        a()
        a("$vehicle · $date · CarDeck $version, en lecture seule, voiture à l'arrêt.")
        a()
        a("Positions : " + s.states.withIndex().joinToString(" · ") { (i, st) -> "${i + 1}) $st (${readings.count { it.state == i }} relevés)" })
        a()
        if (found.isEmpty()) {
            a("Aucune piste : rien de ce qui a été lu ne suit la position. La commande passe peut-être par un calculateur ou une trame que " +
                "l'explorateur ne connaît pas encore (relancez un balayage à l'arrêt), ou il faut un tour de plus.")
        } else {
            a("## Pistes")
            a()
            a("Octets comptés à partir de 0 (après l'écho de la requête pour les blocs), bit 7 = poids fort. **Ce sont des pistes** : " +
                "un tour de plus les confirme ou les écarte.")
            a()
            sb.append(table(s, found, names))
        }
        a()
        a("Relevés bruts : releves.csv (une ligne par trame lue).")
        return sb.toString()
    }
}
