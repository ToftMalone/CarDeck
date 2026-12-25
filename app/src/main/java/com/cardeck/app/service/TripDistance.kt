package com.cardeck.app.service

import com.cardeck.app.data.Sample
import com.cardeck.app.data.TripPoint
import com.cardeck.app.data.haversineKm

/**
 * Distance d'un trajet : celle du GPS, complétée par la vitesse de la voiture là où il n'y a pas de position (signal pas
 * encore trouvé au départ, tunnel, parking couvert, localisation coupée ou refusée).
 *
 * Un trou (plus de [GAP_MS] sans position) n'est compté qu'une fois. Au retour du signal, la ligne droite entre les deux
 * positions et la distance d'après la vitesse mesurent le même tronçon : la plus grande est retenue, car une ligne droite
 * n'est jamais plus longue que la route, et la vitesse n'a pas forcément été lue tout du long.
 *
 * Les instants (ms) sont tous sur la même horloge.
 */
internal class TripDistance(start: Long) {
    /** Mètres parcourus d'après la vitesse de la voiture, depuis le départ. */
    private class Car(val t: Long, val m: Double)

    /** État après un relevé GPS : [m] mètres comptés, dernier point compté à l'instant [ref] ; [hole] : ce qui a suivi [ref] est un trou. */
    private class Gps(val t: Long, val m: Double, val ref: Long, val hole: Boolean)

    // Une entrée par seconde au plus : quelques dizaines de milliers pour une journée de route.
    private val car = ArrayList<Car>()
    private val gps = arrayListOf(Gps(start, 0.0, start, false))
    private var speedT = 0L
    private var speedKmh = 0.0

    /**
     * Vitesse lue sur la voiture. Entre deux lectures, la voiture est supposée rouler à la moyenne des deux vitesses, même
     * si l'écart est long (terminal, explorateur, liaison perdue) : jamais tout un trou à la seule vitesse lue après lui.
     */
    @Synchronized
    fun onSpeed(t: Long, kmh: Double) {
        val prev = car.lastOrNull()
        if (prev == null) car += Car(t, 0.0)
        else {
            val dt = t - speedT
            if (dt <= 0) return
            val m = if (dt > MAX_HOLE_MS) prev.m else prev.m + (speedKmh + kmh) / 2 / 3.6 * dt / 1000.0
            if (car.size >= 2 && t - car[car.size - 2].t < 1000) car[car.lastIndex] = Car(t, m) else car += Car(t, m)
        }
        speedT = t
        speedKmh = kmh
    }

    /**
     * Relevé GPS à [d] mètres du dernier point compté (null : premier relevé du trajet) ; [moved] : cet écart est un
     * déplacement, pas une dérive (voir [GpsDistance]). Renvoie true si ce relevé devient le dernier point compté.
     */
    @Synchronized
    fun onFix(t: Long, d: Double?, moved: Boolean): Boolean {
        val s = gps.last()
        val at = maxOf(t, s.t)
        val step = maxOf(road(s, at), if (d != null && moved) d else 0.0)
        val counted = d == null || step > 0
        gps += Gps(at, s.m + step, if (counted) at else s.ref, false)
        return counted
    }

    /**
     * Le GPS se rallume après une pause à l'arrêt : le temps de la pause n'est pas un trou. Sauf si la voiture avait roulé
     * sans position avant de s'arrêter (feu dans un tunnel) : ce tronçon reste à compter au retour du signal.
     */
    @Synchronized
    fun onResume(t: Long) {
        val s = gps.last()
        val at = maxOf(t, s.t)
        gps += Gps(at, s.m, s.ref, driven(s.ref, at) > 0)
    }

    /** Distance (km) à l'instant [at], sans rien de ce qui a été reçu après lui. */
    @Synchronized
    fun km(at: Long): Double {
        val s = gps.lastOrNull { it.t <= at } ?: gps.first()
        return (s.m + road(s, at)) / 1000
    }

    /** Mètres faits sans position depuis l'état [s], d'après la vitesse (0 : le GPS suit). */
    private fun road(s: Gps, at: Long): Double = if (s.hole || at - s.t > GAP_MS) driven(s.ref, at) else 0.0

    /** Mètres d'après la vitesse entre deux instants ; 0 sous [MIN_M] : l'ordre de grandeur de l'imprécision du GPS. */
    private fun driven(from: Long, to: Long): Double = (carAt(to) - carAt(from)).takeIf { it > MIN_M } ?: 0.0

    private fun carAt(t: Long): Double {
        val last = car.lastOrNull() ?: return 0.0
        if (t >= last.t) return last.m
        val i = car.binarySearch { it.t.compareTo(t) }
        if (i >= 0) return car[i].m
        val b = car[-i - 1]
        val a = car.getOrNull(-i - 2) ?: return b.m
        return a.m + (b.m - a.m) * (t - a.t) / (b.t - a.t)
    }

    /** Trajet interrompu, refait à partir de ce qui a été enregistré. */
    class Recovered(val end: Long, val km: Double, val maxKmh: Double)

    companion object {
        /** Sans position au-delà (le GPS en donne une par seconde), la distance vient de la vitesse de la voiture. */
        const val GAP_MS = 5_000L

        /** Sous cette distance (m), un trou est laissé au GPS. */
        private const val MIN_M = 30.0

        /** Vitesse non lue au-delà, ou horloge remise à l'heure en route : plus rien ne dit ce que la voiture a parcouru. */
        private const val MAX_HOLE_MS = 3_600_000L

        /** Écart toléré entre l'heure du GPS et celle de l'appareil. */
        private const val CLOCK_MS = 30_000L

        /**
         * Trajet resté ouvert (CarDeck arrêtée net) commencé à [start] : même calcul qu'en direct, à partir du tracé et des
         * vitesses enregistrés, triés dans le temps. Null s'il fait moins de 200 m.
         */
        fun recover(start: Long, points: List<TripPoint>, speeds: List<Sample>): Recovered? {
            // Tracé à l'heure du GPS, vitesses à celle de l'appareil : si elles ne concordent pas (autoradio pas à l'heure),
            // chacun est compté seul et le plus long est gardé.
            val sameClock = points.isEmpty() || speeds.isEmpty() ||
                (points.first().t >= start - CLOCK_MS && points.last().t <= speeds.last().t + CLOCK_MS)
            val found = if (sameClock) replay(start, points, speeds)
            else listOfNotNull(replay(start, emptyList(), speeds), replay(start, points, emptyList())).maxByOrNull { it.km }
            return found?.takeIf { it.km >= 0.2 }
        }

        private fun replay(start: Long, points: List<TripPoint>, speeds: List<Sample>): Recovered? {
            val end = maxOf(points.lastOrNull()?.t ?: 0L, speeds.lastOrNull()?.t ?: 0L)
            if (end == 0L) return null
            val dist = TripDistance(start)
            speeds.forEach { dist.onSpeed(it.t, it.v) }
            // Un GPS qui ne donne jamais la vitesse est enregistré à 0 partout : vitesse inconnue, pas voiture à l'arrêt.
            val hasSpeed = points.any { it.speedKmh > 0 }
            var ref: TripPoint? = null
            var prev: TripPoint? = null
            for (p in points) {
                val same = prev?.let { it.lat == p.lat && it.lon == p.lon && p.t - it.t > GAP_MS } == true
                // Point d'arrêt répété au redémarrage : fin d'une pause du GPS (voir TripRecorder).
                if (same && p.speedKmh == 0.0) dist.onResume(p.t)
                else {
                    val d = ref?.let { haversineKm(it.lat, it.lon, p.lat, p.lon) * 1000 }
                    val moved = d != null && GpsDistance.counts(d.toFloat(), if (hasSpeed) (p.speedKmh / 3.6).toFloat() else null, null)
                    if (dist.onFix(p.t, d, moved)) ref = p
                }
                prev = p
            }
            return Recovered(end, dist.km(end), maxOf(points.maxOfOrNull { it.speedKmh } ?: 0.0, speeds.maxOfOrNull { it.v } ?: 0.0))
        }
    }
}
