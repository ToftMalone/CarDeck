package com.cardeck.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.cardeck.app.MainActivity
import com.cardeck.app.Perms
import com.cardeck.app.R
import com.cardeck.app.cardeck
import com.cardeck.app.data.StdPids
import com.cardeck.app.data.fr
import com.cardeck.app.data.readable
import com.cardeck.app.obd.ObdState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Service de premier plan : maintient la connexion avec le boîtier du véhicule actif
 * et enregistre automatiquement un trajet tant que le moteur tourne.
 */
class TripService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var recorder: TripRecorder? = null
    private var withLocation = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, com.cardeck.app.data.tr("Suivi du véhicule"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (!goForeground("Recherche du boîtier OBD2…")) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (loop == null) loop = scope.launch { run() }
        // Jamais relancé par le système : seul l'utilisateur lance CarDeck.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        keepAwake(false)
        live.value = null
        recorder?.finish()
        recorder = null
        recording = false
        scope.cancel()
        super.onDestroy()
    }

    // Types de service ignorés par ServiceCompat avant Android 10 : les constantes (entiers recopiés à la compilation) ne posent pas de problème.
    @SuppressLint("InlinedApi")
    private fun goForeground(text: String): Boolean {
        withLocation = Perms.locationOk(this)
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or (if (withLocation) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
        return try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification(text), types)
            true
        } catch (_: Exception) {
            withLocation = false
            runCatching { ServiceCompat.startForeground(this, NOTIF_ID, notification(text), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }.isSuccess
        }
    }

    private fun notification(text: String): Notification {
        val pi = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_car)
            .setContentTitle("CarDeck")
            .setContentText(com.cardeck.app.data.tr(text))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(pi)
            .build()
    }

    private var lastText = ""
    private fun status(text: String) {
        live.value = text
        if (text == lastText) return
        lastText = text
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private suspend fun run() {
        val app = cardeck
        val repo = app.repo
        val obd = app.obd
        repo.recoverUnfinished()
        var cycle = 0
        while (scope.isActive) {
            if (sleeping) { sleep(); return }
            // Explorateur ou terminal en cours : il a le boîtier pour lui (le trajet en cours n'est pas clos).
            if (obd.exploring || obd.terminal) {
                idle.reset()
                // Vitesse plus lue par le suivi : le GPS du trajet en cours ne reste pas en pause.
                recorder?.speedUnknown()
                status(if (obd.exploring) "Exploration en cours…" else "Terminal OBD en cours d'utilisation…")
                delay(2000)
                continue
            }
            // Lancé (ou réveillé) sans rouler : veille après 5 minutes sans trajet, comptées à partir du moment où CarDeck
            // est quittée (ou l'écran verrouillé), pas depuis son ouverture.
            if (recorder != null || appVisible()) idle.reset()
            else if (idle.expired(System.currentTimeMillis())) { sleep(); return }
            keepAwake(recorder != null)
            val v = repo.active
            val adapter = v?.adapter
            if (v == null) {
                endTrip()
                stopSelf()
                return
            }
            if (adapter == null || obd.pairing) {
                endTrip()
                status(if (adapter == null) "Aucun boîtier associé à ${v.nickname}" else "Appairage en cours…")
                delay(5000)
                continue
            }
            if (obd.connectedAddress != adapter.address || obd.state.value !is ObdState.Connected) {
                if (recorder != null) linkLost()
                if (sleeping) continue
                status(if (recorder != null) "Liaison perdue, reconnexion…" else "Recherche de ${adapter.name}…")
                if (obd.connect(adapter).isFailure) {
                    delay(if (recorder != null) 5_000 else 30_000)
                    continue
                }
            }
            val snap = obd.use { e -> e.rpm() to e.speed() }
            if (snap == null) {
                // Plus de réponse du boîtier : on ne trace pas sans données moteur.
                if (recorder != null) linkLost()
                delay(1000)
                continue
            }
            lostSince = 0L
            val (rpm, speed) = snap
            obd.ecuOnline.value = rpm != null
            obd.publish(listOfNotNull(rpm?.let { "std0C" to it }, speed?.let { "std0D" to it.toDouble() }))
            onEngine(v.id, rpm, speed)
            if (sleeping) continue
            if (rpm == null) {
                // Pas de réponse du moteur : lecture ratée pendant un trajet (on réessaie vite), ou contact coupé.
                if (recorder != null) { delay(300); continue }
                status("${v.nickname} · boîtier connecté, contact coupé")
                delay(5_000)
                continue
            }
            readEverything(v, cycle++)
            val r = recorder
            status(if (r != null) "Trajet en cours · ${fr(r.distanceKm, 1)} km" else "${v.nickname} · contact mis, moteur arrêté")
            delay(30)
        }
    }

    private var engineOffSince = 0L
    private var stoppedSince = 0L
    private var lostSince = 0L
    private val idle = IdleTimer(IDLE_MS)

    /**
     * Processeur gardé éveillé pendant un trajet (reconnexion comprise). Sans cela, écran verrouillé, Android endort le
     * téléphone entre deux lectures : la liaison avec le boîtier se perd, et les délais de fin de trajet (comptés sur
     * l'heure réelle, qui avance pendant le sommeil) se déclenchent à tort, ce qui clôt le trajet et met CarDeck en veille.
     */
    private var wakeLock: android.os.PowerManager.WakeLock? = null
    private var wakeRenewed = 0L

    private fun keepAwake(on: Boolean) {
        if (!on) {
            wakeLock?.takeIf { it.isHeld }?.let { runCatching { it.release() } }
            return
        }
        val now = System.currentTimeMillis()
        val lock = wakeLock ?: getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "CarDeck:trajet")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        // Délai de sécurité renouvelé chaque minute : le verrou tombe de lui-même si le service se bloque.
        if (lock.isHeld && now - wakeRenewed < 60_000L) return
        runCatching { lock.acquire(WAKE_MS) }
        wakeRenewed = now
    }

    /** CarDeck est affichée (téléphone) : on ne l'arrête pas sous les yeux de l'utilisateur. */
    private fun appVisible(): Boolean {
        val me = android.app.ActivityManager.RunningAppProcessInfo().also { android.app.ActivityManager.getMyMemoryState(it) }
        return me.importance <= android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    /** Liaison avec le boîtier perdue pendant un trajet : reconnexion, fin du trajet si elle ne revient pas. */
    private fun linkLost() {
        // Plus de vitesse lue : le GPS reprend s'il était en pause (la voiture roule peut-être).
        recorder?.speedUnknown()
        val now = System.currentTimeMillis()
        if (lostSince == 0L) lostSince = now
        if (now - lostSince > LINK_LOST_MS) tripOver()
    }

    /**
     * Démarrage du trajet dès que le moteur tourne. Fin du trajet (puis veille) :
     * - calculateur muet pendant [NO_ANSWER_MS] : contact coupé ;
     * - régime à 0 et véhicule immobile pendant [STOPPED_MS] : moteur arrêté, contact mis (un calage suivi d'un redémarrage
     *   ne coupe pas le trajet) ;
     * - liaison avec le boîtier perdue pendant [LINK_LOST_MS] (voir [linkLost]).
     */
    private fun onEngine(vehicleId: Long, rpm: Double?, speed: Int?): Boolean {
        val now = System.currentTimeMillis()
        val engineOn = rpm != null && rpm > 300
        if (engineOn) {
            engineOffSince = 0L
            stoppedSince = 0L
            if (recorder == null) startTrip(vehicleId)
            recorder?.onObdSpeed(speed)
        } else if (recorder != null) {
            if (rpm == null) {
                if (engineOffSince == 0L) engineOffSince = now
                if (now - engineOffSince > NO_ANSWER_MS) tripOver()
            } else {
                engineOffSince = 0L
                recorder?.onObdSpeed(speed)
                if ((speed ?: 0) > 0) stoppedSince = 0L
                else {
                    if (stoppedSince == 0L) stoppedSince = now
                    if (now - stoppedSince > STOPPED_MS) tripOver()
                }
            }
        }
        return engineOn
    }

    /**
     * Lecture permanente (contact mis, écran ouvert ou non), publiée pour les écrans et enregistrée pendant un trajet.
     * Les données moteur de [HOT_IDS] sont relues à chaque tour, et entre chaque paquet de 4 requêtes.
     * Les données du modèle qui changent vite (rapport engagé, consommation) sont lues une fois par tour.
     * Les autres sont réparties sur 3 tours (chacune est lue un tour sur 3) ; les données lentes (compteurs,
     * kilométrage, huile, carburant…) sur 6 tours : elles ne bougent presque pas et certaines coûtent jusqu'à 1,2 s.
     */
    private suspend fun readEverything(v: com.cardeck.app.data.VehicleProfile, cycle: Int) {
        val obd = cardeck.obd
        if (obd.supported.value == null) obd.use { it.supportedPids() }?.let {
            obd.supported.value = it
            cardeck.repo.setSupportedPids(v.id, it)
        }
        val sup = obd.supported.value.orEmpty()
        val all = v.template.readable(sup)
        val hot = all.filter { it.id in HOT_IDS && it.can == null && it.header == null }
        val (often, others) = all.filter { it !in hot }.partition { it.often }
        val (slow, normal) = others.partition { it.slow }
        fun share(defs: List<com.cardeck.app.data.PidDef>, turns: Int) =
            defs.groupBy { it.request to it.header }.values.chunked(4).filterIndexed { i, _ -> i % turns == cycle % turns }
        val chunks = share(often, 1) + share(normal, 3) + share(slow, 6)

        // Lit un paquet, le publie et l'enregistre ; false si la liaison est perdue (le tour s'arrête).
        suspend fun read(defs: List<com.cardeck.app.data.PidDef>): Boolean {
            if (sleeping || obd.terminal) return false
            if (defs.isEmpty()) return true
            val now = System.currentTimeMillis()
            val values = obd.use { e -> e.readAll(defs) } ?: return false
            obd.publish(values)
            recorder?.addSamples(now, values)
            // Régime relu dans la voie rapide : le trajet s'arrête dès que le moteur est coupé, sans attendre la fin du tour.
            val rpm = values.firstOrNull { it.first == "std0C" }?.second
            if (rpm != null) onEngine(v.id, rpm, values.firstOrNull { it.first == "std0D" }?.second?.toInt())
            return true
        }

        // Page Performances : la vitesse seule, au plus vite, pendant 1,5 s (le régime une fois sur 5, pour suivre le moteur).
        if (obd.perfMode) {
            val speed = all.filter { it.id == "std0D" && it.can == null && it.header == null }
            val withRpm = all.filter { (it.id == "std0D" || it.id == "std0C") && it.can == null && it.header == null }
            if (speed.isNotEmpty()) {
                // Conditions de l'essai (températures extérieure et d'admission, pression atmosphérique) : relues toutes les ~6 s,
                // jamais pendant un chrono.
                if (cycle % 4 == 0 && !obd.perfBusy) {
                    val cond = all.filter { it.id in setOf("std46", "std0F", "std33") }
                    if (!read(cond)) return
                }
                val end = System.currentTimeMillis() + 1500
                var k = 0
                while (obd.perfMode && System.currentTimeMillis() < end) if (!read(if (k++ % 5 == 0) withRpm else speed)) return
                return
            }
        }
        if (!read(hot)) return
        for (chunk in chunks) {
            if (!read(chunk.flatten())) return
            if (!read(hot)) return
        }
    }

    private fun startTrip(vehicleId: Long) {
        if (!withLocation && Perms.locationOk(this)) goForeground("Trajet en cours")
        recorder = TripRecorder(this, cardeck.repo, vehicleId).also { it.begin() }
        recording = true
        Wake.tripStarted(this)
    }

    /** Recorder en cours de clôture (attendu avant la veille). */
    private var finishing: TripRecorder? = null
    @Volatile private var sleeping = false

    /** Fin du trajet : il est enregistré, puis CarDeck passe en veille. */
    private fun tripOver() {
        endTrip()
        sleeping = true
    }

    /**
     * Veille : trajet enregistré, boîtier déconnecté, service arrêté, sans notification. Réveil : ouverture de CarDeck,
     * ou connexion au Bluetooth choisi pour le véhicule (voir [Wake]).
     */
    private suspend fun sleep() {
        keepAwake(false)
        finishing?.awaitDone(30_000)
        cardeck.obd.disconnect()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun endTrip() {
        finishing = recorder
        recorder?.finish { saved, km ->
            lastNote.value = if (saved) "Dernier trajet enregistré · ${fr(km, 1)} km" else "Dernier trajet trop court (moins de 200 m) : non enregistré"
        }
        recorder = null
        recording = false
    }

    companion object {
        private const val CHANNEL = "vehicle"
        private const val NOTIF_ID = 42

        /** Délai sans réponse du moteur avant de clore le trajet. */
        private const val NO_ANSWER_MS = 3_000L

        /** Lancé sans rouler : délai avant la veille (une fois CarDeck quittée). */
        private const val IDLE_MS = 5 * 60_000L

        /** Durée de sécurité du verrou d'éveil (renouvelé chaque minute pendant un trajet). */
        private const val WAKE_MS = 5 * 60_000L

        /** Régime à 0 et véhicule immobile : délai avant la fin du trajet. */
        private const val STOPPED_MS = 60_000L

        /** Liaison avec le boîtier perdue pendant un trajet : délai de reconnexion avant la fin du trajet. */
        private const val LINK_LOST_MS = 60_000L

        /** Lues à chaque tour : régime, vitesse, charge, avance, MAP, débit d'air, papillon, pression atmosphérique. */
        private val HOT_IDS = setOf("std0C", "std0D", "std04", "std0E", "std0B", "std10", "std11", "std33")

        /** État du suivi pour l'interface (null = service arrêté). */
        val live = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        /** Un trajet est en cours d'enregistrement. */
        @Volatile var recording = false
            private set

        /** Issue du dernier trajet (enregistré ou trop court). */
        val lastNote = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        /** Démarre le suivi si un véhicule existe (ouverture de CarDeck, ou réveil par Bluetooth). */
        fun start(ctx: Context) {
            if (ctx.cardeck.repo.vehicles.value.isEmpty()) return
            if (Build.VERSION.SDK_INT >= 34 && !Perms.bluetoothOk(ctx) && !Perms.has(ctx, android.Manifest.permission.CHANGE_NETWORK_STATE)) return
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TripService::class.java)) }
        }
    }
}

/** Compte le temps passé sans trajet, CarDeck quittée : [expired] après [limitMs] ; [reset] le remet à zéro. */
internal class IdleTimer(private val limitMs: Long) {
    private var since: Long? = null

    fun reset() { since = null }

    fun expired(now: Long): Boolean {
        val start = since ?: now.also { since = it }
        return now - start > limitMs
    }
}
