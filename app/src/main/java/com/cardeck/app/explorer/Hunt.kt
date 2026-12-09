package com.cardeck.app.explorer

import java.util.Locale
import kotlin.math.abs

/**
 * Chasse ciblée : retrouver, dans ce que la voiture donne (blocs de diagnostic et trames du bus), les données de la
 * Swift Sport qui manquent : kilométrage, niveau de carburant et température extérieure (valeurs lues au tableau de bord
 * par l'utilisateur), et la température d'huile (cherchée seule, autour de la température du liquide de refroidissement).
 *
 * Chaque chasse est gardée ([Session]) : une piste n'est sûre que si elle concorde sur plusieurs chasses faites à des
 * moments différents (autre kilométrage, autre niveau de carburant, moteur froid puis chaud…).
 */
object Hunt {
    enum class Target(val key: String, val label: String, val unit: String, val obdPid: Int) {
        Odometer("kilometrage", "Kilométrage", "km", 0xA6),
        Fuel("jauge", "Niveau de carburant", "%", 0x2F),
        Outside("exterieur", "Température extérieure", "°C", 0x46),
        Oil("huile", "Température d'huile", "°C", 0x5C),
    }

    /**
     * Une chasse : valeurs lues au tableau de bord ([inputs], par [Target.key]), repères OBD ([refs], noms de
     * [Explore.PIDS]), réponses complètes des blocs (« 7C6:2101 » → hex, écho compris) et dernière trame de chaque
     * identifiant du bus (« bus:4F1 » → hex), avec les octets qui ont bougé pendant l'écoute ([varying]).
     */
    class Session(
        val t: String,
        val inputs: Map<String, Double>,
        val refs: Map<String, Double>,
        val sources: Map<String, String>,
        val varying: Map<String, List<Int>> = emptyMap(),
    )

    /** Formule essayée : [bytes] octets à partir de la position, [read] = valeur, ou null si hors de la donnée. */
    class Formula(val name: String, val bytes: Int, val read: (IntArray, Int) -> Double?)

    /** Piste : [source], octet de départ [start] (compté après l'écho de la requête, ou dans la trame), formule et valeur par chasse. */
    data class Candidate(val source: String, val start: Int, val formula: Formula, val values: List<Double?>, val hits: Int, val error: Double) {
        val bytes get() = if (formula.bytes == 1) "$start" else "$start-${start + formula.bytes - 1}"
    }

    private fun be(d: IntArray, i: Int, n: Int): Double? = if (i + n > d.size) null else (0 until n).fold(0L) { a, k -> (a shl 8) or d[i + k].toLong() }.toDouble()
    private fun le(d: IntArray, i: Int, n: Int): Double? = if (i + n > d.size) null else (n - 1 downTo 0).fold(0L) { a, k -> (a shl 8) or d[i + k].toLong() }.toDouble()
    private fun byte(d: IntArray, i: Int): Double? = d.getOrNull(i)?.toDouble()

    private val ODOMETER = buildList {
        for (n in listOf(3, 4, 2)) {
            add(Formula("$n octets, poids fort en tête", n) { d, i -> be(d, i, n) })
            add(Formula("$n octets, poids faible en tête", n) { d, i -> le(d, i, n) })
            add(Formula("$n octets, poids fort en tête ÷ 10", n) { d, i -> be(d, i, n)?.div(10) })
            add(Formula("$n octets, poids faible en tête ÷ 10", n) { d, i -> le(d, i, n)?.div(10) })
        }
    }

    private val PERCENT = listOf(
        Formula("octet × 100 ÷ 255", 1) { d, i -> byte(d, i)?.let { it * 100 / 255 } },
        Formula("octet × 100 ÷ 254", 1) { d, i -> byte(d, i)?.let { it * 100 / 254 } },
        Formula("octet × 100 ÷ 240", 1) { d, i -> byte(d, i)?.let { it * 100 / 240 } },
        Formula("octet ÷ 2", 1) { d, i -> byte(d, i)?.div(2) },
        Formula("octet", 1) { d, i -> byte(d, i) },
    )

    private val TEMPERATURE = listOf(
        Formula("octet − 40", 1) { d, i -> byte(d, i)?.minus(40) },
        Formula("octet ÷ 2 − 40", 1) { d, i -> byte(d, i)?.let { it / 2 - 40 } },
        Formula("octet × 0,75 − 48", 1) { d, i -> byte(d, i)?.let { it * 0.75 - 48 } },
        Formula("octet − 50", 1) { d, i -> byte(d, i)?.minus(50) },
        Formula("octet ÷ 2 − 50", 1) { d, i -> byte(d, i)?.let { it / 2 - 50 } },
        Formula("octet signé", 1) { d, i -> d.getOrNull(i)?.let { (if (it > 127) it - 256 else it).toDouble() } },
    )

    fun formulas(t: Target) = when (t) {
        Target.Odometer -> ODOMETER
        Target.Fuel -> PERCENT
        Target.Outside, Target.Oil -> TEMPERATURE
    }

    /** Écart accepté avec la valeur attendue : le tableau de bord arrondit (jauge en barres, kilomètres entiers). */
    fun tolerance(t: Target) = when (t) {
        Target.Odometer -> 3.0
        Target.Fuel -> 10.0
        Target.Outside -> 2.0
        Target.Oil -> 15.0
    }

    /**
     * Valeur attendue d'une chasse : lue au tableau de bord, ou pour l'huile la température du liquide de
     * refroidissement (huile proche de l'eau, à ± 15 °C). null : pas cherchée dans cette chasse.
     */
    fun expected(t: Target, s: Session): Double? = when (t) {
        Target.Oil -> s.refs["temp_eau"]
        else -> s.inputs[t.key]
    }

    /** Données d'une source, sans l'écho de la requête (blocs de diagnostic) ; null si illisible. */
    fun payload(source: String, hex: String): IntArray? {
        val d = runCatching { Explore.bytes(hex) }.getOrNull() ?: return null
        if (source.startsWith("bus:")) return d
        val req = source.substringAfter(':')
        val n = Explore.echoSize(req)
        return if (d.size > n) d.copyOfRange(n, d.size) else null
    }

    /**
     * Pistes pour [t], toutes chasses réunies : une piste doit concorder sur chaque chasse où la valeur est connue et la
     * source lue. Les octets qui bougeaient pendant l'écoute du bus sont écartés (sauf pour l'huile, qui peut chauffer).
     * Les plus sûres d'abord : concordances, puis écart moyen.
     */
    fun search(t: Target, sessions: List<Session>): List<Candidate> {
        val used = sessions.filter { expected(t, it) != null }
        if (used.isEmpty()) return emptyList()
        val tol = tolerance(t)
        val sources = used.flatMap { it.sources.keys }.toSortedSet()
        val out = ArrayList<Candidate>()
        for (src in sources) {
            val datas = used.map { s -> s.sources[src]?.let { payload(src, it) } }
            val size = datas.maxOf { it?.size ?: 0 }
            for (f in formulas(t)) for (i in 0 until size) {
                var hits = 0
                var misses = 0
                var err = 0.0
                val values = used.mapIndexed { k, s ->
                    val d = datas[k] ?: return@mapIndexed null
                    if (t != Target.Oil && (i until i + f.bytes).any { it in s.varying[src].orEmpty() }) { misses++; return@mapIndexed null }
                    val v = f.read(d, i) ?: return@mapIndexed null
                    val e = abs(v - expected(t, s)!!)
                    if (e <= tol) { hits++; err += e } else misses++
                    v
                }
                if (hits > 0 && misses == 0 && plausible(t, values, used)) out += Candidate(src, i, f, values, hits, err / hits)
            }
        }
        return out.sortedWith(compareByDescending<Candidate> { it.hits }.thenBy { it.error }.thenBy { it.formula.bytes }.thenBy { it.source }.thenBy { it.start })
    }

    /**
     * Écarte les pistes absurdes : un kilométrage nul, et pour l'huile une valeur qui ne bouge jamais quand le liquide a
     * changé de plus de 15 °C entre deux chasses (un octet constant colle par hasard à toutes les températures).
     */
    private fun plausible(t: Target, values: List<Double?>, used: List<Session>): Boolean {
        val v = values.filterNotNull()
        return when (t) {
            Target.Odometer -> v.all { it >= 1 }
            Target.Oil -> {
                val eau = used.mapNotNull { it.refs["temp_eau"] }
                eau.isEmpty() || eau.max() - eau.min() <= 15 || v.toSet().size > 1
            }
            else -> true
        }
    }

    /** Valeur mise en forme (« 87 412 km », « 50,2 % »). */
    fun text(t: Target, v: Double?): String =
        if (v == null) "—" else if (t == Target.Odometer) "%,.1f %s".format(Locale.FRANCE, v, t.unit).replace(' ', ' ').replace(' ', ' ')
        else "%.1f %s".format(Locale.FRANCE, v, t.unit)
}
