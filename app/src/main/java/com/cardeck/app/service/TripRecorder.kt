package com.cardeck.app.service

import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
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

/**
 * Relevés GPS. Les quatre méthodes sont écrites, même vides : avant Android 11, l'interface ne leur donne pas de corps, et
 * Android les appelle à la perte du signal ou quand la localisation est coupée. Avec une simple lambda, CarDeck plantait.
 * Localisation coupée puis remise : la demande de positions reste inscrite, les relevés reprennent d'eux-mêmes.
 */
internal class GpsListener(private val onFix: (Location) -> Unit) : LocationListener {
    override fun onLocationChanged(location: Location) = onFix(location)

    override fun onProviderEnabled(provider: String) = Unit

    override fun onProviderDisabled(provider: String) = Unit

    @Deprecated("Plus appelée depuis Android 10")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
}

/**
 * Temps (ms) à retirer de la fin d'un trajet clos [late] ms après l'arrêt du moteur ou la perte de la liaison. Le GPS a encore
 * vu la voiture rouler il y a [sinceDrive] ms : elle a continué sans que CarDeck puisse la lire, et cette route est gardée.
 */
internal fun closingDelay(late: Long, sinceDrive: Long): Long = minOf(late, sinceDrive).coerceAtLeast(0L)

/** Vitesse GPS (m/s, environ 15 km/h) qu'un conducteur à pied n'atteint pas. */
private const val DRIVING_MPS = 4f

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

    /** Distance (GPS et vitesse de la voiture), sur l'horloge [SystemClock.elapsedRealtime] : l'heure peut changer en route. */
    private val distance = TripDistance(SystemClock.elapsedRealtime())
    @Volatile private var maxKmh = 0.0

    /** Dernière position comptée dans la distance. */
    private var last: Location? = null

    /** Dernière position retenue : répétée au départ quand le GPS reprend après un arrêt. */
    private var lastFix: Location? = null
    private val pending = mutableListOf<TripPoint>()

    /** Dernier relevé GPS à une vitesse de voiture ([SystemClock.elapsedRealtime], 0 : aucun). */
    private var lastDrive = 0L

    val distanceKm: Double get() = distance.km(SystemClock.elapsedRealtime())

    private val listener = GpsListener { onLocation(it) }

    /** Positions demandées pendant ce trajet (autorisation accordée), même si la localisation est coupée pour l'instant. */
    private var gpsOn = false
    private var gpsTried = 0L
    private val gpsPause = GpsPause()

    /** Localisation coupée au départ : la demande est faite quand même, le tracé commence dès qu'elle est activée. */
    fun begin() {
        gpsTried = SystemClock.elapsedRealtime()
        if (Perms.locationOk(ctx)) gpsOn = startGps()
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

    /** Vitesse lue sur le véhicule (PID 0D) : distance là où il n'y a pas de position, vitesse max et GPS en pause à l'arrêt. */
    @Synchronized
    fun onObdSpeed(kmh: Int?) {
        if (finished) return
        val now = SystemClock.elapsedRealtime()
        if (kmh != null) {
            distance.onSpeed(now, kmh.toDouble())
            maxKmh = maxOf(maxKmh, kmh.toDouble())
        }
        if (gpsOn) follow(gpsPause.onSpeed(kmh, now, lastFix != null))
        // Autorisation donnée en cours de route : le tracé commence à ce moment-là.
        else if (now - gpsTried > GPS_RETRY_MS) begin()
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
                distance.onResume(SystemClock.elapsedRealtime())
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
        if (finished || (loc.hasAccuracy() && loc.accuracy > 35f)) return
        lastFix = loc
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6 else 0.0
        val d = last?.distanceTo(loc)
        // À l'arrêt (feu, bouchon), la position dérive de quelques mètres à chaque relevé : ces écarts ne comptent pas.
        // Le point de référence ne bouge qu'avec un vrai déplacement, compté en entier une fois la dérive dépassée.
        val moved = d != null && GpsDistance.counts(d, if (loc.hasSpeed()) loc.speed else null, if (loc.hasAccuracy()) loc.accuracy else null)
        // Instant du relevé, pas de son arrivée : plusieurs relevés livrés d'un coup ne sont pas un trou.
        val now = SystemClock.elapsedRealtime()
        val t = if (loc.elapsedRealtimeNanos > 0) minOf(loc.elapsedRealtimeNanos / 1_000_000, now) else now
        if (loc.hasSpeed() && loc.speed >= DRIVING_MPS) lastDrive = t
        if (distance.onFix(t, d?.toDouble(), moved)) last = loc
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

    /**
     * Termine le trajet ; les trajets de moins de 200 m sont supprimés. [late] : temps écoulé depuis sa fin réelle (moteur
     * arrêté, liaison perdue), le temps d'en être sûr. Ce qui a été enregistré depuis (attente à l'arrêt, pas du conducteur
     * qui s'éloigne) ne fait pas partie du trajet, sauf si la voiture roulait encore (voir [closingDelay]).
     */
    @Synchronized
    fun finish(late: Long = 0L, onDone: (saved: Boolean, km: Double) -> Unit = { _, _ -> }) {
        finished = true
        runCatching { lm?.removeUpdates(listener) }
        flush()
        // Avant la clôture (même file d'attente) : le prix du trajet relit la consommation enregistrée.
        write(samples.drain())
        val now = System.currentTimeMillis()
        val real = SystemClock.elapsedRealtime()
        val cut = closingDelay(late, real - lastDrive)
        val stop = now - cut
        val dist = distance.km(real - cut)
        // Même instant sur l'horloge du tracé.
        val stopGps = (lastFix?.let { gpsNow(it) } ?: now) - cut
        val ptsMax = maxKmh
        closing.incrementAndGet()
        io.execute {
            try {
                close(cut, stop, stopGps, dist, ptsMax, onDone)
            } finally {
                closing.decrementAndGet()
            }
        }
        io.shutdown()
    }

    /** Écriture de la fin du trajet : lieux de départ et d'arrivée, puis prix du carburant (réseau, plusieurs secondes). */
    private fun close(cut: Long, stop: Long, stopGps: Long, dist: Double, ptsMax: Double, onDone: (saved: Boolean, km: Double) -> Unit) {
        if (dist < 0.2) {
            repo.deleteTrip(tripId)
            onDone(false, dist)
            return
        }
        if (cut > 1000) repo.trimTrip(tripId, stop, stopGps)
        val hours = (stop - start) / 3_600_000.0
        val pts = repo.points(tripId)
        val from = pts.firstOrNull()?.let { place(it) } ?: "Position inconnue"
        val to = pts.lastOrNull()?.let { place(it) } ?: "Position inconnue"
        val max = maxOf(ptsMax, pts.maxOfOrNull { it.speedKmh } ?: 0.0)
        repo.finishTrip(tripId, stop, dist, if (hours > 0) dist / hours else 0.0, max, from, to)
        onDone(true, dist)
        // Coût : prix du carburant du jour, près de l'arrivée (sinon obtenu à la première ouverture du trajet).
        runCatching { repo.trip(tripId)?.let { FuelPrices.priceTrip(repo, it, repo.fuelFor(vehicleId)) } }
    }

    /** Attend la fin de l'enregistrement (données, clôture, prix du carburant), au plus [ms] millisecondes. */
    fun awaitDone(ms: Long) = io.awaitTermination(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    private fun place(l: TripPoint): String = try {
        @Suppress("DEPRECATION")
        val a = Geocoder(ctx, Locale.FRANCE).getFromLocation(l.lat, l.lon, 1)?.firstOrNull()
        listOfNotNull(a?.thoroughfare, a?.locality).joinToString(", ").ifBlank { coords(l) }
    } catch (_: Exception) {
        coords(l)
    }

    private fun coords(l: TripPoint) = "%.4f, %.4f".format(Locale.FRANCE, l.lat, l.lon)

    companion object {
        /** Sans autorisation de localisation, délai avant de regarder à nouveau si elle a été accordée. */
        private const val GPS_RETRY_MS = 30_000L

        private val closing = java.util.concurrent.atomic.AtomicInteger()

        /** La fin d'un trajet est en cours d'écriture : sa ligne dans la base est encore attendue sous son numéro. */
        val saving: Boolean get() = closing.get() > 0
    }
}
