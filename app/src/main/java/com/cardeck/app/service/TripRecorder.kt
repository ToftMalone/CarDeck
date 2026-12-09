package com.cardeck.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.os.SystemClock
import com.cardeck.app.Perms
import com.cardeck.app.data.FuelPrices
import com.cardeck.app.data.Repo
import com.cardeck.app.data.TripPoint
import java.util.Locale
import java.util.concurrent.Executors

/** Distance GPS : un écart entre deux relevés compte-t-il comme un déplacement ? */
internal object GpsDistance {
    /** Vitesse en dessous de laquelle la voiture est considérée à l'arrêt (≈ 3,6 km/h). */
    private const val STOPPED_MPS = 1f

    /**
     * [d] : écart en mètres depuis le dernier point compté ; [speedMps] et [accuracyM] : vitesse et précision du relevé, si connues.
     * En mouvement, tout écart de plus de 2 m compte ; à l'arrêt, seulement un écart plus grand que l'imprécision du relevé.
     */
    fun counts(d: Float, speedMps: Float?, accuracyM: Float?): Boolean {
        if (d <= 2f) return false
        val moving = speedMps == null || speedMps >= STOPPED_MPS
        return moving || d > maxOf(accuracyM ?: 10f, 10f)
    }
}

/**
 * GPS en pause à l'arrêt : il s'éteint après [delayMs] à 0 km/h (vitesse lue sur la voiture : feu rouge, bouchon, moteur
 * qui tourne) et se rallume dès qu'elle repart. Une vitesse non lue ne change rien : sans vitesse, le GPS reste allumé.
 */
internal class GpsPause(private val delayMs: Long = DELAY_MS) {
    enum class Action { Rien, Pause, Reprise }

    var paused = false
        private set

    /** Début de l'arrêt en cours (null : la voiture roule, ou vitesse pas encore lue). */
    private var zeroSince: Long? = null

    /** Vitesse [kmh] lue à l'instant [now] ; [fixed] : le GPS a déjà trouvé la position pendant ce trajet. */
    fun onSpeed(kmh: Int?, now: Long, fixed: Boolean): Action {
        if (kmh == null) return Action.Rien
        if (kmh > 0) {
            zeroSince = null
            return resume()
        }
        val since = zeroSince ?: now.also { zeroSince = it }
        // Jamais avant la première position : couper le GPS pendant sa recherche la ferait repartir de zéro.
        if (paused || !fixed || now - since < delayMs) return Action.Rien
        paused = true
        return Action.Pause
    }

    /** Vitesse plus lue (liaison avec le boîtier perdue, explorateur) : la voiture roule peut-être, le GPS reprend. */
    fun onSpeedUnknown(): Action {
        zeroSince = null
        return resume()
    }

    private fun resume(): Action {
        if (!paused) return Action.Rien
        paused = false
        return Action.Reprise
    }

    companion object {
        /** Arrêt (0 km/h) avant de couper le GPS. */
        const val DELAY_MS = 20_000L
    }
}

/** Valeurs moteur lues à un instant (ms) : (id de donnée, valeur). */
internal typealias SampleRow = Pair<Long, List<Pair<String, Double>>>

/**
 * Valeurs moteur gardées en mémoire puis écrites d'un coup : une écriture toutes les [periodMs], au lieu d'une à chaque
 * lecture (plusieurs par seconde). Si CarDeck est arrêtée net, au plus [periodMs] de valeurs sont perdues.
 */
internal class SampleBuffer(private val periodMs: Long = PERIOD_MS) {
    private val rows = ArrayList<SampleRow>()

    /** Ajoute les valeurs lues à l'instant [t] ; renvoie le lot à écrire quand il couvre [periodMs], sinon null. */
    fun add(t: Long, values: List<Pair<String, Double>>): List<SampleRow>? {
        if (values.isEmpty()) return null
        rows += t to values
        return if (t - rows.first().first >= periodMs || rows.size >= MAX_ROWS) drain() else null
    }

    /** Tout ce qui attend d'être écrit (fin du trajet). */
    fun drain(): List<SampleRow> = ArrayList(rows).also { rows.clear() }

    companion object {
        const val PERIOD_MS = 10_000L

        /** Garde-fou (horloge du téléphone reculée…) : bien plus que 10 s de lectures. */
        private const val MAX_ROWS = 1000
    }
}

/**
 * Enregistre un trajet : points GPS, distance, vitesses et données du moteur
 * (le tracé GPS est enregistré à part : pas de données GPS ni d'accélérations).
 */
class TripRecorder(private val ctx: Context, private val repo: Repo, private val vehicleId: Long) {
    private val io = Executors.newSingleThreadExecutor()
    private val lm = ctx.getSystemService(LocationManager::class.java)
    val start = System.currentTimeMillis()
    val tripId: Long = repo.startTrip(vehicleId, start)

    @Volatile var gpsKm = 0.0
        private set
    @Volatile private var obdKm = 0.0
    @Volatile private var maxKmh = 0.0
    private var lastObdT = 0L
    private var last: Location? = null
    private var firstFix: Location? = null

    /** Dernière position retenue : répétée au départ quand le GPS reprend après un arrêt. */
    private var lastFix: Location? = null
    private val pending = mutableListOf<TripPoint>()

    val distanceKm: Double get() = if (gpsKm > 0.05) gpsKm else obdKm

    private val listener = LocationListener { onLocation(it) }

    /** GPS suivi pendant ce trajet (autorisation accordée et localisation activée au départ). */
    private var gpsOn = false
    private val gpsPause = GpsPause()

    fun begin() {
        if (Perms.locationOk(ctx) && lm != null && lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) gpsOn = startGps()
    }

    /** Une position par seconde. */
    @SuppressLint("MissingPermission")
    private fun startGps(): Boolean {
        val m = lm ?: return false
        return runCatching { m.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, listener, Looper.getMainLooper()) }.isSuccess
    }

    @Volatile private var finished = false

    /** Valeurs moteur lues pendant le trajet : écrites par lots (voir [SampleBuffer]). */
    private val samples = SampleBuffer()

    @Synchronized
    fun addSamples(t: Long, values: List<Pair<String, Double>>) {
        if (finished) return
        samples.add(t, values)?.let { write(it) }
    }

    private fun write(rows: List<SampleRow>) {
        // Trajet effacé entre-temps (suppression, restauration d'une sauvegarde) : le lot est abandonné, sans erreur.
        if (rows.isNotEmpty()) runCatching { io.execute { runCatching { repo.addSamples(tripId, rows) } } }
    }

    /** Vitesse lue sur le véhicule (PID 0D) : distance de secours sans GPS, vitesse max et GPS en pause à l'arrêt. */
    @Synchronized
    fun onObdSpeed(kmh: Int?) {
        val now = System.currentTimeMillis()
        if (kmh != null) {
            if (lastObdT > 0) obdKm += kmh / 3600.0 * ((now - lastObdT) / 1000.0)
            maxKmh = maxOf(maxKmh, kmh.toDouble())
        }
        lastObdT = now
        if (gpsOn && !finished) follow(gpsPause.onSpeed(kmh, now, lastFix != null))
    }

    /** La vitesse n'est plus lue (liaison perdue, explorateur) : le GPS reprend s'il était en pause. */
    @Synchronized
    fun speedUnknown() {
        if (gpsOn && !finished) follow(gpsPause.onSpeedUnknown())
    }

    private fun follow(a: GpsPause.Action) {
        when (a) {
            GpsPause.Action.Pause -> runCatching { lm?.removeUpdates(listener) }
            GpsPause.Action.Reprise -> {
                // Point d'arrêt répété à l'instant du départ : sur le tracé et le replay, la voiture reste immobile pendant
                // la pause, et l'accélération du départ part bien de 0 km/h.
                lastFix?.let { pending += TripPoint(gpsNow(it), it.latitude, it.longitude, 0.0) }
                gpsOn = startGps()
            }
            GpsPause.Action.Rien -> Unit
        }
    }

    /** L'instant présent sur l'horloge des relevés GPS (celle des points du tracé). */
    private fun gpsNow(l: Location): Long =
        if (l.elapsedRealtimeNanos > 0) l.time + (SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
        else System.currentTimeMillis()

    @Synchronized
    private fun onLocation(loc: Location) {
        if (loc.hasAccuracy() && loc.accuracy > 35f) return
        if (firstFix == null) firstFix = loc
        lastFix = loc
        val prev = last
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        if (prev == null) {
            last = loc
        } else {
            val d = prev.distanceTo(loc)
            // À l'arrêt (feu, bouchon), la position dérive de quelques mètres à chaque relevé : ces écarts ne comptent pas.
            // Le point de référence ne bouge qu'avec un vrai déplacement, compté en entier une fois la dérive dépassée.
            if (GpsDistance.counts(d, if (loc.hasSpeed()) loc.speed else null, if (loc.hasAccuracy()) loc.accuracy else null)) {
                gpsKm += d / 1000.0
                last = loc
            }
        }
        pending += TripPoint(loc.time, loc.latitude, loc.longitude, kmh)
        if (pending.size >= 10) flush()
    }

    @Synchronized
    private fun flush() {
        if (pending.isEmpty()) return
        val batch = pending.toList()
        pending.clear()
        io.execute { repo.addPoints(tripId, batch) }
    }

    /** Termine le trajet ; les trajets de moins de 200 m sont supprimés. */
    @Synchronized
    fun finish(onDone: (saved: Boolean, km: Double) -> Unit = { _, _ -> }) {
        finished = true
        runCatching { lm?.removeUpdates(listener) }
        flush()
        // Avant la clôture (même file d'attente) : le prix du trajet relit la consommation enregistrée.
        write(samples.drain())
        val end = System.currentTimeMillis()
        val dist = distanceKm
        val first = firstFix
        val lastLoc = last
        val ptsMax = maxKmh
        io.execute {
            if (dist < 0.2) {
                repo.deleteTrip(tripId)
                onDone(false, dist)
            } else {
                val hours = (end - start) / 3_600_000.0
                val from = first?.let { place(it) } ?: "Position inconnue"
                val to = lastLoc?.let { place(it) } ?: "Position inconnue"
                val max = maxOf(ptsMax, repo.points(tripId).maxOfOrNull { it.speedKmh } ?: 0.0)
                repo.finishTrip(tripId, end, dist, if (hours > 0) dist / hours else 0.0, max, from, to)
                onDone(true, dist)
                // Coût : prix du carburant du jour, près de l'arrivée (sinon obtenu à la première ouverture du trajet).
                runCatching { repo.trip(tripId)?.let { FuelPrices.priceTrip(repo, it, repo.fuelFor(vehicleId)) } }
            }
        }
        io.shutdown()
    }

    /** Attend la fin de l'enregistrement (données, clôture, prix du carburant), au plus [ms] millisecondes. */
    fun awaitDone(ms: Long) = io.awaitTermination(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun place(l: Location): String = try {
        @Suppress("DEPRECATION")
        val a = Geocoder(ctx, Locale.FRANCE).getFromLocation(l.latitude, l.longitude, 1)?.firstOrNull()
        listOfNotNull(a?.thoroughfare, a?.locality).joinToString(", ").ifBlank { coords(l) }
    } catch (_: Exception) {
        coords(l)
    }

    private fun coords(l: Location) = "%.4f, %.4f".format(Locale.FRANCE, l.latitude, l.longitude)
}
