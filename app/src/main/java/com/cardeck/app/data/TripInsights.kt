package com.cardeck.app.data

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Lecture d'un trajet enregistré : couleur du tracé selon une mesure (consommation, vitesse, régime…) et évènements de
 * conduite (accélérations, freinages et virages forts). Tout se calcule à partir du tracé GPS et des données moteur déjà
 * enregistrées : les anciens trajets en profitent aussi.
 */

/** Palettes du tracé (ARGB), du bas au haut de la plage. */
object TrackPalettes {
    /** Vert → jaune → orange → rouge : sobre à gourmand. */
    val HEAT = intArrayOf(0xFF2FBF71.toInt(), 0xFFF2C230.toInt(), 0xFFF2862E.toInt(), 0xFFE5484D.toInt())

    /** Bleu → cyan → vert → jaune → rouge : lent à rapide. */
    val SPEED = intArrayOf(0xFF3B82F6.toInt(), 0xFF22B8CF.toInt(), 0xFF2FBF71.toInt(), 0xFFF2C230.toInt(), 0xFFE5484D.toInt())

    /** Pas de donnée à cet endroit (arrêt pour la consommation, liaison perdue…). */
    val NONE = 0xFF9AA0A6.toInt()
}

/**
 * Mesure qui colore le tracé. La plage [min]..[max] est fixe : une même couleur veut dire la même chose d'un trajet à
 * l'autre. [pid] = donnée moteur lue (null : calculée).
 */
enum class TrackMetric(val key: String, val label: String, val unit: String, val min: Double, val max: Double, internal val pid: String?) {
    Conso("fuel", "Consommation", "L/100 km", 3.0, 15.0, null),
    Vitesse("speed", "Vitesse", "km/h", 0.0, 130.0, null),
    Regime("rpm", "Régime", "tr/min", 1000.0, 5000.0, "std0C"),
    Charge("load", "Charge moteur", "%", 0.0, 100.0, "std04"),
    Papillon("throttle", "Papillon", "%", 0.0, 100.0, "std11");

    val palette: IntArray get() = if (this == Vitesse) TrackPalettes.SPEED else TrackPalettes.HEAT

    companion object {
        fun of(key: String?): TrackMetric? = entries.firstOrNull { it.key == key }
    }
}

object TrackColors {
    /** Consommation sur ±15 s autour du point : assez pour lisser les reprises et les coupures d'injection. */
    private const val FUEL_HALF_WINDOW_MS = 15_000L

    /** Données moteur moyennées sur ±3 s (pas de scintillement d'un point à l'autre). */
    private const val ENGINE_HALF_WINDOW_MS = 3_000L

    /** Mesure moteur la plus proche acceptée quand la fenêtre est vide. */
    private const val MAX_SAMPLE_GAP_MS = 10_000L

    /** Au-delà, l'écart entre deux mesures de débit est un trou : il ne compte pas dans la consommation. */
    private const val MAX_FUEL_GAP_MS = 10_000L

    /** Distance minimale sur la fenêtre (en dessous, la voiture est à l'arrêt : pas de consommation aux 100 km). */
    private const val MIN_FUEL_DISTANCE_M = 30.0

    /** Mesures proposées pour ce trajet : celles qui ont des données. */
    fun available(points: List<TripPoint>, samples: Map<String, List<Sample>>): List<TrackMetric> =
        TrackMetric.entries.filter { m ->
            when (m) {
                TrackMetric.Vitesse -> points.any { it.speedKmh > 0 }
                TrackMetric.Conso -> points.size >= 2 && ((samples["std5E"]?.size ?: 0) >= 2 || (samples["std10"]?.size ?: 0) >= 2)
                else -> (samples[m.pid]?.size ?: 0) >= 2
            }
        }

    /** Couleur (ARGB) de chaque point du tracé ; le segment qui part d'un point prend sa couleur. */
    fun colors(m: TrackMetric, points: List<TripPoint>, samples: Map<String, List<Sample>>, fuel: FuelType): IntArray {
        val v = values(m, points, samples, fuel)
        return IntArray(v.size) { color(m, v[it]) }
    }

    /** Valeur de [m] à chaque point du tracé (null : inconnue). */
    fun values(m: TrackMetric, points: List<TripPoint>, samples: Map<String, List<Sample>>, fuel: FuelType): List<Double?> = when (m) {
        TrackMetric.Vitesse -> points.map { it.speedKmh }
        TrackMetric.Conso -> consumption(points, samples, fuel)
        else -> smoothed(points, samples[m.pid].orEmpty())
    }

    /** Couleur d'une valeur : sa place dans la plage de la mesure, sur la palette. */
    fun color(m: TrackMetric, v: Double?): Int {
        if (v == null || v.isNaN()) return TrackPalettes.NONE
        return ramp(m.palette, ((v - m.min) / (m.max - m.min)).coerceIn(0.0, 1.0))
    }

    /** Couleur à la fraction [f] (0..1) d'une palette, interpolée entre ses couleurs. */
    fun ramp(p: IntArray, f: Double): Int {
        val x = f.coerceIn(0.0, 1.0) * (p.size - 1)
        val i = x.toInt().coerceAtMost(p.size - 2)
        return lerp(p[i], p[i + 1], x - i)
    }

    private fun lerp(a: Int, b: Int, t: Double): Int {
        fun ch(shift: Int): Int {
            val ca = a ushr shift and 0xFF
            val cb = b ushr shift and 0xFF
            return (ca + (cb - ca) * t).roundToInt() shl shift
        }
        return ch(24) or ch(16) or ch(8) or ch(0)
    }

    /** Moyenne des mesures à ±3 s de chaque point (points et mesures triés par instant), sinon la mesure la plus proche. */
    private fun smoothed(points: List<TripPoint>, s: List<Sample>): List<Double?> {
        if (s.isEmpty()) return points.map { null }
        val out = ArrayList<Double?>(points.size)
        var lo = 0
        var hi = 0
        var sum = 0.0
        for (p in points) {
            while (hi < s.size && s[hi].t <= p.t + ENGINE_HALF_WINDOW_MS) { sum += s[hi].v; hi++ }
            while (lo < hi && s[lo].t < p.t - ENGINE_HALF_WINDOW_MS) { sum -= s[lo].v; lo++ }
            out += if (hi > lo) sum / (hi - lo) else nearest(s, p.t)
        }
        return out
    }

    private fun nearest(s: List<Sample>, t: Long): Double? {
        var i = s.binarySearchBy(t) { it.t }
        if (i >= 0) return s[i].v
        i = -i - 1
        val best = listOfNotNull(s.getOrNull(i - 1), s.getOrNull(i)).minByOrNull { abs(it.t - t) } ?: return null
        return best.v.takeIf { abs(best.t - t) <= MAX_SAMPLE_GAP_MS }
    }

    /**
     * Consommation (L/100 km) autour de chaque point : carburant brûlé sur la fenêtre ÷ distance parcourue. Carburant :
     * débit du PID 5E (L/h) si le véhicule le donne, sinon débit d'air ÷ rapport air/carburant ÷ masse volumique, comme
     * pour la consommation moyenne du trajet.
     */
    private fun consumption(points: List<TripPoint>, samples: Map<String, List<Sample>>, fuel: FuelType): List<Double?> {
        val direct = samples["std5E"].orEmpty()
        val maf = samples["std10"].orEmpty()
        val (s, perSecond) = when {
            direct.size >= 2 -> direct to { v: Double -> v / 3600 }
            maf.size >= 2 -> maf to { v: Double -> v / fuel.afr / fuel.density }
            else -> return points.map { null }
        }
        if (points.size < 2) return points.map { null }
        // Cumuls : litres et durée couverte par des mesures (aux instants des mesures), distance (aux points GPS).
        val ft = LongArray(s.size) { s[it].t }
        val liters = DoubleArray(s.size)
        val covered = DoubleArray(s.size)
        for (i in 1 until s.size) {
            val dt = s[i].t - s[i - 1].t
            val ok = dt in 1..MAX_FUEL_GAP_MS
            liters[i] = liters[i - 1] + if (ok) (perSecond(s[i - 1].v) + perSecond(s[i].v)) / 2 * dt / 1000.0 else 0.0
            covered[i] = covered[i - 1] + if (ok) dt.toDouble() else 0.0
        }
        val pt = LongArray(points.size) { points[it].t }
        val dist = DoubleArray(points.size)
        for (i in 1 until points.size) dist[i] = dist[i - 1] + Geo.meters(points[i - 1], points[i])
        val start = max(pt.first(), ft.first())
        val end = min(pt.last(), ft.last())
        return points.map { p ->
            val a = (p.t - FUEL_HALF_WINDOW_MS).coerceAtLeast(start)
            val b = (p.t + FUEL_HALF_WINDOW_MS).coerceAtMost(end)
            if (b - a < 2_000) return@map null
            val cov = at(ft, covered, b) - at(ft, covered, a)
            if (cov < (b - a) * 0.5) return@map null
            val l = (at(ft, liters, b) - at(ft, liters, a)) * (b - a) / cov
            val m = at(pt, dist, b) - at(pt, dist, a)
            if (m < MIN_FUEL_DISTANCE_M) null else l / (m / 1000.0) * 100
        }
    }

    /** Cumul interpolé à l'instant [t] (instants triés). */
    private fun at(ts: LongArray, cum: DoubleArray, t: Long): Double {
        if (t <= ts.first()) return cum.first()
        if (t >= ts.last()) return cum.last()
        var i = java.util.Arrays.binarySearch(ts, t)
        if (i >= 0) return cum[i]
        i = -i - 1
        val f = (t - ts[i - 1]).toDouble() / (ts[i] - ts[i - 1])
        return cum[i - 1] + (cum[i] - cum[i - 1]) * f
    }
}

/** Distances au sol. */
internal object Geo {
    private const val R = 6_371_000.0

    /** Déplacement de [a] vers [b] en mètres : (vers l'est, vers le nord). Assez précis sur quelques centaines de mètres. */
    fun delta(a: TripPoint, b: TripPoint): Pair<Double, Double> {
        val k = PI / 180 * R
        val lat = (a.lat + b.lat) / 2 * PI / 180
        return (b.lon - a.lon) * k * cos(lat) to (b.lat - a.lat) * k
    }

    fun meters(a: TripPoint, b: TripPoint): Double = delta(a, b).let { (x, y) -> hypot(x, y) }
}

enum class DriveEventType(val label: String) {
    Acceleration("Accélération forte"),
    Freinage("Freinage fort"),
    VirageGauche("Virage fort à gauche"),
    VirageDroite("Virage fort à droite");

    val turn: Boolean get() = this == VirageGauche || this == VirageDroite
}

/**
 * Évènement de conduite. [t], [lat], [lon] et [kmh] : au plus fort ; [g] : accélération au plus fort (en g, valeur
 * absolue, longitudinale ou latérale selon le type) ; [fromKmh] → [toKmh] : vitesses au début et à la fin ([startT]..[endT]).
 */
data class DriveEvent(
    val type: DriveEventType, val t: Long, val lat: Double, val lon: Double, val g: Double, val kmh: Double,
    val fromKmh: Double, val toKmh: Double, val startT: Long, val endT: Long,
)

/**
 * Évènements de conduite repérés sur le tracé GPS (un point par seconde) : accélération et freinage par la variation de
 * la vitesse GPS, virage par la variation du cap multipliée par la vitesse (v·ω). Il faut au moins deux relevés d'affilée
 * au-delà du seuil (un effort soutenu, pas un à-coup ni une erreur GPS) ; un virage doit en plus tourner pour de bon.
 */
object DriveEvents {
    /** Seuils, en m/s² (1 g = 9,81 m/s²). */
    const val ACCEL = 2.8
    const val BRAKE = 3.5
    const val TURN = 4.0

    /** Vitesse minimale d'un virage : plus lentement, l'imprécision du GPS fausse le cap. */
    const val TURN_MIN_KMH = 20.0

    /** Changement de cap minimal d'un virage : un écart de trajectoire ou un point GPS aberrant n'en est pas un. */
    const val TURN_MIN_DEG = 25.0

    /** Au-delà, la mesure est une erreur du GPS : aucune voiture de série n'en est capable. */
    private const val IMPLAUSIBLE = 12.0

    /** Au-delà, deux points ne se suivent pas (tunnel, perte du signal) : rien n'est calculé entre eux. */
    private const val MAX_STEP_MS = 3_000L

    /** Saut de position plus rapide (m/s, 250 km/h) : point aberrant, écarté de la même façon. */
    private const val MAX_STEP_SPEED = 70.0

    /** Segment trop court pour donner un cap fiable (voiture presque arrêtée). */
    private const val MIN_SEGMENT_M = 2.0

    /** Deux évènements du même type plus proches sont un seul et même évènement. */
    private const val MERGE_MS = 2_500L

    private const val G = 9.80665

    fun detect(points: List<TripPoint>): List<DriveEvent> {
        val pts = points.sortedBy { it.t }.distinctBy { it.t }
        val found = runs(pts).flatMap { detectRun(it) }.sortedBy { it.t }
        return merge(found)
    }

    /** Morceaux du tracé sans trou ni saut aberrant. */
    private fun runs(pts: List<TripPoint>): List<List<TripPoint>> {
        val out = ArrayList<List<TripPoint>>()
        var cur = ArrayList<TripPoint>()
        for (p in pts) {
            val last = cur.lastOrNull()
            if (last != null) {
                val dt = p.t - last.t
                if (dt > MAX_STEP_MS || Geo.meters(last, p) / (dt / 1000.0) > MAX_STEP_SPEED) {
                    out += cur
                    cur = ArrayList()
                }
            }
            cur += p
        }
        out += cur
        return out.filter { it.size >= 3 }
    }

    private fun detectRun(run: List<TripPoint>): List<DriveEvent> {
        val n = run.size
        val ts = DoubleArray(n) { (run[it].t - run[0].t) / 1000.0 }
        // Vitesse GPS (m/s). Un relevé sans vitesse (0 en roulant) prend celle déduite des positions voisines ;
        // puis médiane sur trois relevés : une valeur isolée aberrante disparaît.
        val raw = DoubleArray(n) { run[it].speedKmh / 3.6 }
        for (i in 1 until n - 1) {
            if (raw[i] > 0) continue
            val fromPos = (Geo.meters(run[i - 1], run[i]) + Geo.meters(run[i], run[i + 1])) / (ts[i + 1] - ts[i - 1])
            if (fromPos > 2.0) raw[i] = fromPos
        }
        val v = DoubleArray(n) { i -> if (i == 0 || i == n - 1) raw[i] else median(raw[i - 1], raw[i], raw[i + 1]) }

        // Accélération longitudinale (différence centrée).
        val lon = arrayOfNulls<Double>(n)
        for (i in 1 until n - 1) {
            val a = (v[i + 1] - v[i - 1]) / (ts[i + 1] - ts[i - 1])
            if (abs(a) <= IMPLAUSIBLE) lon[i] = a
        }

        // Cap de chaque segment (radians, sens trigonométrique depuis l'est), puis variation de cap à chaque point et
        // accélération latérale v·ω (positive : vers la gauche), moyennée sur trois relevés.
        val heading = arrayOfNulls<Double>(n - 1)
        for (k in 0 until n - 1) {
            val (dx, dy) = Geo.delta(run[k], run[k + 1])
            if (hypot(dx, dy) >= MIN_SEGMENT_M) heading[k] = atan2(dy, dx)
        }
        val turnRad = DoubleArray(n)
        val latRaw = arrayOfNulls<Double>(n)
        for (i in 1 until n - 1) {
            val h0 = heading[i - 1] ?: continue
            val h1 = heading[i] ?: continue
            val d = wrap(h1 - h0)
            turnRad[i] = d
            if (v[i] < TURN_MIN_KMH / 3.6) continue
            val a = v[i] * d / ((ts[i + 1] - ts[i - 1]) / 2)
            if (abs(a) <= IMPLAUSIBLE) latRaw[i] = a
        }
        val lat = arrayOfNulls<Double>(n)
        for (i in 0 until n) {
            if (latRaw[i] == null) continue
            lat[i] = (i - 1..i + 1).mapNotNull { latRaw.getOrNull(it) }.average()
        }

        val minTurn = TURN_MIN_DEG * PI / 180
        fun turned(r: IntRange) = (max(r.first - 1, 1)..min(r.last + 1, n - 2)).sumOf { turnRad[it] }
        val out = ArrayList<DriveEvent>()
        spans(lon) { it >= ACCEL }.forEach { out += event(DriveEventType.Acceleration, run, it, lon, v) }
        spans(lon) { it <= -BRAKE }.forEach { out += event(DriveEventType.Freinage, run, it, lon, v) }
        spans(lat) { it >= TURN }.filter { turned(it) >= minTurn }.forEach { out += event(DriveEventType.VirageGauche, run, it, lat, v) }
        spans(lat) { it <= -TURN }.filter { turned(it) <= -minTurn }.forEach { out += event(DriveEventType.VirageDroite, run, it, lat, v) }
        return out
    }

    /** Suites d'au moins deux relevés consécutifs qui passent le test. */
    private fun spans(values: Array<Double?>, test: (Double) -> Boolean): List<IntRange> {
        val out = ArrayList<IntRange>()
        var start = -1
        for (i in 0..values.size) {
            val ok = i < values.size && values[i]?.let(test) == true
            if (ok && start < 0) start = i
            if (!ok && start >= 0) {
                if (i - start >= 2) out += start until i
                start = -1
            }
        }
        return out
    }

    private fun event(type: DriveEventType, run: List<TripPoint>, r: IntRange, values: Array<Double?>, v: DoubleArray): DriveEvent {
        val peak = r.maxBy { abs(values[it]!!) }
        val first = max(r.first - 1, 0)
        val last = min(r.last + 1, run.lastIndex)
        val p = run[peak]
        return DriveEvent(
            type, p.t, p.lat, p.lon, abs(values[peak]!!) / G, v[peak] * 3.6,
            v[first] * 3.6, v[last] * 3.6, run[first].t, run[last].t,
        )
    }

    /** Fusionne les évènements du même type qui se touchent (le plus fort donne le point et la valeur). */
    private fun merge(events: List<DriveEvent>): List<DriveEvent> {
        val out = ArrayList<DriveEvent>()
        for (e in events) {
            val i = out.indexOfLast { it.type == e.type }
            val prev = out.getOrNull(i)
            if (prev != null && e.startT - prev.endT <= MERGE_MS) {
                val strong = if (e.g > prev.g) e else prev
                out[i] = strong.copy(fromKmh = prev.fromKmh, toKmh = e.toKmh, startT = prev.startT, endT = max(prev.endT, e.endT))
            } else out += e
        }
        return out.sortedBy { it.t }
    }

    private fun median(a: Double, b: Double, c: Double) = max(min(a, b), min(max(a, b), c))

    private fun wrap(d: Double): Double {
        var x = d
        while (x > PI) x -= 2 * PI
        while (x <= -PI) x += 2 * PI
        return x
    }
}
