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
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.cardeck.app.MainActivity
import com.cardeck.app.Perms
import com.cardeck.app.R
import com.cardeck.app.cardeck
import com.cardeck.app.data.fr
import com.cardeck.app.data.readable
import com.cardeck.app.obd.EcuState
import com.cardeck.app.obd.ObdState
import com.cardeck.app.obd.ObdUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Service de premier plan : maintient la connexion avec le boîtier du véhicule actif
 * et enregistre automatiquement un trajet tant que le moteur tourne.
 */
class TripService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null
    private var recorder: TripRecorder? = null
    private var withLocation = false

    /** Dernière demande de démarrage reçue d'Android : le service ne s'arrête que si aucune autre n'est arrivée depuis. */
    @Volatile private var lastStart = 0
    @Volatile private var inForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, com.cardeck.app.data.tr("Suivi du véhicule"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        if (!goForeground(RECHERCHE)) stopSelf()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // Relancé pendant sa mise en veille : Android attend de nouveau la notification.
        if (!inForeground) goForeground(RECHERCHE)
        if (loop == null) loop = scope.launch { run() }
        // Jamais relancé par le système : seul l'utilisateur lance CarDeck.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Boucle arrêtée d'abord : elle n'annonce plus rien une fois le service déclaré arrêté.
        scope.cancel()
        keepAwake(false)
        live.value = null
        recorder?.finish()
        recorder = null
        recording = false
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
        }.also { inForeground = it; lastText = text }
    }

    private fun notification(text: String): Notification {
        // Même demande que l'icône de CarDeck : l'application ouverte revient telle quelle, sans deuxième copie par-dessus.
        val open = Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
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
            if (sleeping) { if (sleep()) return else continue }
            // CarDeck ouverte, « Se connecter » ou réveil Bluetooth : le délai de veille repart de zéro.
            if (pokes.value != seen) { seen = pokes.value; idle.reset() }
            activeSeen = repo.activeId.value
            // Verrou pris aussi pendant l'attente (5 minutes au plus sans trajet) : téléphone endormi, le démarrage de la
            // voiture passerait inaperçu. Et pendant une exploration ou un diagnostic, qui n'ont pas de verrou à eux.
            keepAwake(true)
            // Explorateur, terminal ou diagnostic en cours : il a le boîtier pour lui (le trajet en cours n'est pas clos).
            val user = obd.users.value.firstOrNull()
            if (user != null) {
                idle.reset()
                // Voiture plus lue par le suivi : le GPS du trajet en cours ne reste pas en pause, et un arrêt commencé avant
                // ne compte plus (elle a pu repartir entre-temps).
                recorder?.speedUnknown()
                watch.pause()
                status(when (user) {
                    ObdUser.Explorer -> "Exploration en cours…"
                    ObdUser.Terminal -> "Terminal OBD en cours d'utilisation…"
                    ObdUser.Diagnostic -> "Diagnostic en cours…"
                })
                withTimeoutOrNull(2000) { obd.users.first { it.isEmpty() } }
                continue
            }
            // Lancé (ou réveillé) sans rouler : veille après 5 minutes sans trajet, comptées à partir du moment où CarDeck
            // est quittée (ou l'écran verrouillé), pas depuis son ouverture.
            lastLook = false
            if (recorder != null || appVisible()) idle.reset()
            else when (idle.step(System.currentTimeMillis())) {
                IdleTimer.Step.Veille -> { sleeping = true; continue }
                IdleTimer.Step.DerniereLecture -> lastLook = true
                IdleTimer.Step.Attendre -> Unit
            }
            val v = repo.active
            val adapter = v?.adapter
            // Autre véhicule choisi : le trajet en cours reste à celui qui l'a commencé.
            if (recorder != null && v?.id != tripVehicle) endTrip()
            if (v == null) {
                endTrip()
                sleeping = true
                continue
            }
            if (adapter == null || obd.pairing) {
                endTrip()
                answering = false // liaison refaite par l'appairage : valeurs effacées, tout est à relire
                // Véhicule sans boîtier : la liaison de l'autre voiture ne reste pas ouverte sous son nom.
                if (adapter == null && obd.state.value != ObdState.Idle) obd.disconnect { !obd.pairing }
                status(if (adapter == null) "Aucun boîtier associé à ${v.nickname}" else "Appairage en cours…")
                pause(5000)
                continue
            }
            if (!obd.linkedTo(v)) {
                if (recorder != null) linkLost()
                if (sleeping) continue
                status(if (recorder != null) "Liaison perdue, reconnexion…" else "Recherche de ${adapter.name}…")
                answering = false
                val link = obd.serve(v) ?: continue
                if (link.isFailure) {
                    pause(if (recorder != null) 5_000 else 30_000)
                    continue
                }
                plan = ContactPlan(obd.protocolKnown, SystemClock.elapsedRealtime())
            }
            val fresh = !answering
            if (fresh && !contact(v)) continue
            val snap = obd.poll { e -> e.rpm() to e.speed() }
            if (snap == null) {
                // Boîtier pris entre-temps par un diagnostic (tour suivant), ou plus de réponse du boîtier : on ne trace pas
                // sans données moteur.
                if (obd.users.value.isNotEmpty()) continue
                if (recorder != null) linkLost()
                pause(1000)
                continue
            }
            val (rpm, speed) = snap
            // Ni régime ni vitesse : lecture ratée, contact coupé, ou voiture qui ne les donne pas. Seule une nouvelle prise de
            // contact (0100) le dit ; tant qu'elle réussit, le contact n'est pas annoncé coupé.
            val alive = rpm != null || speed != null || fresh
            if (alive) obd.ecu.value = EcuState.Online
            obd.publish(listOfNotNull(rpm?.let { "std0C" to it }, speed?.let { "std0D" to it.toDouble() }))
            onEngine(v.id, rpm, speed)
            if (sleeping) continue
            if (!alive) {
                // Pendant un trajet, on réessaie vite.
                if (recorder != null) { delay(300); continue }
                answering = false
                plan = ContactPlan(known = true, SystemClock.elapsedRealtime())
                continue
            }
            readEverything(v, cycle++)
            val r = recorder
            status(if (r != null) "Trajet en cours · ${fr(r.distanceKm, 1)} km" else "${v.nickname} · contact mis, moteur arrêté")
            delay(30)
        }
    }

    /** Début et fin des trajets, d'après ce que répond la voiture. */
    private val watch = TripWatch()
    private val idle = IdleTimer(IDLE_MS)
    private val rareRhythm = RareRhythm()

    /** Véhicule du trajet en cours. */
    private var tripVehicle: Long? = null

    /** La voiture répond depuis la connexion au boîtier (sinon : prise de contact, voir [contact]). */
    private var answering = false
    private var plan = ContactPlan(known = false, 0L)

    /** Dernier tour avant la veille : aucune attente, la voiture est lue une fois de plus. */
    private var lastLook = false

    /** Demandes de réveil et véhicule actif vus au début du tour : [pause] s'arrête dès qu'ils changent. */
    private var seen = 0
    private var activeSeen = -1L

    /** Attente entre deux essais, écourtée par « Se connecter », l'ouverture de CarDeck ou le choix d'un autre véhicule. */
    private suspend fun pause(ms: Long) {
        if (lastLook) return
        withTimeoutOrNull(ms) { combine(pokes, cardeck.repo.activeId) { p, id -> p != seen || id != activeSeen }.first { it } }
    }

    /**
     * Prise de contact avec la voiture, une fois le boîtier connecté. Muette (contact coupé), elle est redemandée toutes les
     * 5 s environ sur son protocole le plus probable, et de temps en temps sur tous (voir [ContactPlan]) : la liaison avec le
     * boîtier, elle, n'est pas refaite. Renvoie true si la voiture répond ; sinon l'attente avant l'essai suivant est faite.
     */
    private suspend fun contact(v: com.cardeck.app.data.VehicleProfile): Boolean {
        val obd = cardeck.obd
        // Pendant un trajet, le protocole vient de servir : une recherche ferait seulement perdre du temps. Sauf si le boîtier
        // n'a pas su dire lequel : après une liaison refaite, il faut le trouver à nouveau.
        val search = (recorder == null || !obd.protocolKnown) && !lastLook && plan.search(SystemClock.elapsedRealtime())
        if (obd.ecu.value == EcuState.Searching) status("${v.nickname} · recherche du calculateur…")
        var cut = false
        val ok = obd.poll { e -> e.contact(search) { (obd.wanted || obd.pairing || cardeck.repo.active?.id != v.id).also { if (it) cut = true } } }
        if (ok == true) { answering = true; rareRhythm.reset(); return true }
        if (ok == null) {
            if (obd.users.value.isNotEmpty()) return false
            if (recorder != null) linkLost()
            pause(1000)
            return false
        }
        // Essai abandonné (boîtier demandé par l'utilisateur, autre véhicule choisi) : il ne dit rien de la voiture.
        if (cut) { delay(50); return false }
        if (search) plan.searched(SystemClock.elapsedRealtime())
        if (recorder != null) {
            onEngine(v.id, null, null)
            if (!sleeping) delay(300)
        } else {
            // État affiché, sans garder les dernières valeurs, qui seraient fausses. Contact coupé : seulement si elle répondait.
            val off = obd.ecu.value == EcuState.Online || obd.ecu.value == EcuState.Off
            obd.ecu.value = if (off) EcuState.Off else EcuState.Silent
            obd.live.value = emptyMap()
            status(if (off) "${v.nickname} · boîtier connecté, contact coupé" else "${v.nickname} · pas de réponse : mettez le contact")
            pause(5_000)
        }
        return false
    }

    /**
     * Processeur gardé éveillé tant que le suivi tourne : pendant un trajet (reconnexion comprise), une exploration, et
     * l'attente du démarrage, limitée à 5 minutes. Sans cela, écran verrouillé, Android endort le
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
        act(watch.onLinkLost(SystemClock.elapsedRealtime()))
    }

    /**
     * Démarrage du trajet dès que le moteur tourne ou que la voiture roule (hybride). Fin du trajet, voir [TripWatch] :
     * contact coupé ou liaison perdue (puis veille), moteur coupé depuis 5 minutes (sans veille : la voiture répond encore,
     * c'est peut-être un long arrêt au feu ou en charge, et c'est le délai de 5 minutes sans trajet qui décide).
     */
    private fun onEngine(vehicleId: Long, rpm: Double?, speed: Int?) {
        val verdict = watch.onEngine(rpm, speed, SystemClock.elapsedRealtime(), recorder != null)
        if (verdict == TripWatch.Verdict.Debut) startTrip(vehicleId)
        if (rpm != null || speed != null) recorder?.onObdSpeed(speed)
        act(verdict)
    }

    private fun act(verdict: TripWatch.Verdict) = when (verdict) {
        TripWatch.Verdict.Fin -> tripOver()
        TripWatch.Verdict.FinArret -> endTrip()
        TripWatch.Verdict.Debut, TripWatch.Verdict.Rien -> Unit
    }

    /**
     * Lecture permanente (contact mis, écran ouvert ou non), publiée pour les écrans et enregistrée pendant un trajet.
     * Les données moteur de [HOT_IDS] sont relues à chaque tour, et entre chaque paquet de 4 requêtes.
     * Les données du modèle qui changent vite (consommation) sont lues une fois par tour.
     * Les autres sont réparties sur 3 tours (chacune est lue un tour sur 3) ; les données lentes (compteurs,
     * huile…) sur 6 tours : elles ne bougent presque pas. Kilométrage, carburant et température extérieure : voir [RareRhythm].
     */
    private suspend fun readEverything(v: com.cardeck.app.data.VehicleProfile, cycle: Int) {
        val obd = cardeck.obd
        if (obd.supported.value == null) obd.poll { it.supportedPids() }?.let {
            obd.supported.value = it
            cardeck.repo.setSupportedPids(v.id, it)
        }
        val sup = obd.supported.value.orEmpty()
        val all = v.template.readable(sup)
        val hot = all.filter { it.id in HOT_IDS && it.can == null && it.header == null }
        val (often, others) = all.filter { it !in hot }.partition { it.often }
        val (lazy, normal) = others.partition { it.slow }
        // Lues toutes les 1 à 5 minutes, à part des tours (voir [RareRhythm]).
        val (rare, slow) = lazy.partition { it.every > 0 }
        fun share(defs: List<com.cardeck.app.data.PidDef>, turns: Int) =
            defs.groupBy { it.request to it.header }.values.chunked(4).filterIndexed { i, _ -> i % turns == cycle % turns }
        val chunks = share(often, 1) + share(normal, 3) + share(slow, 6)

        // Lit un paquet, le publie et l'enregistre ; false si la liaison est perdue (le tour s'arrête).
        suspend fun read(defs: List<com.cardeck.app.data.PidDef>, onGot: (String) -> Unit = {}): Boolean {
            // Boîtier demandé par un diagnostic, l'explorateur ou le terminal, ou autre véhicule choisi : le tour s'arrête là.
            if (sleeping || obd.pairing || obd.users.value.isNotEmpty() || cardeck.repo.active?.id != v.id) return false
            if (defs.isEmpty()) return true
            val now = System.currentTimeMillis()
            val values = obd.poll { e -> e.readAll(defs) } ?: return false
            values.forEach { onGot(it.first) }
            obd.publish(values)
            recorder?.addSamples(now, values)
            // Régime relu dans la voie rapide : le trajet s'arrête dès que le moteur est coupé, sans attendre la fin du tour.
            val rpm = values.firstOrNull { it.first == "std0C" }?.second
            if (rpm != null) onEngine(v.id, rpm, values.firstOrNull { it.first == "std0D" }?.second?.toInt())
            return true
        }

        suspend fun readRare(defs: List<com.cardeck.app.data.PidDef>): Boolean {
            val due = defs.filter { rareRhythm.due(it.id, SystemClock.elapsedRealtime()) }
            if (due.isEmpty()) return true
            val got = HashSet<String>()
            if (!read(due) { got += it }) return false
            due.forEach { rareRhythm.done(it.id, it.every, it.id in got, SystemClock.elapsedRealtime()) }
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
                    val (seldom, asked) = cond.partition { it.every > 0 }
                    if (!read(asked) || !readRare(seldom)) return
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
        readRare(rare)
    }

    private fun startTrip(vehicleId: Long) {
        if (!withLocation && Perms.locationOk(this)) goForeground("Trajet en cours")
        watch.reset()
        rareRhythm.reset() // chaque trajet a ces données dès son départ
        tripVehicle = vehicleId
        recorder = TripRecorder(this, cardeck.repo, vehicleId).also { it.begin() }
        recording = true
        Wake.tripStarted(this)
    }

    /** Recorder en cours de clôture (attendu avant la veille). */
    private var finishing: TripRecorder? = null
    @Volatile private var sleeping = false

    /**
     * Fin du trajet : il est enregistré, puis CarDeck passe en veille. Pas si elle est affichée : la liaison ne se coupe pas
     * sous les yeux de l'utilisateur (diagnostic en cours de lecture…), et le délai sans trajet s'en charge ensuite.
     */
    private fun tripOver() {
        endTrip()
        sleeping = !appVisible()
    }

    /**
     * Veille : trajet enregistré, boîtier déconnecté, service arrêté, sans notification. Réveil : ouverture de CarDeck,
     * ou connexion au Bluetooth choisi pour le véhicule (voir [Wake]). Renvoie false si CarDeck a été relancée entre-temps
     * (l'enregistrement du trajet peut durer 30 s) : le suivi reprend alors comme s'il venait de démarrer.
     */
    private suspend fun sleep(): Boolean {
        val asked = lastStart
        // Par petits bouts : une relance reprend le suivi aussitôt, le trajet finit de s'enregistrer de son côté.
        val end = SystemClock.elapsedRealtime() + 30_000
        while (pokes.value == seen && SystemClock.elapsedRealtime() < end && finishing?.awaitDone(250) == false) Unit
        finishing = null
        if (pokes.value == seen && cardeck.obd.users.value.isEmpty()) {
            cardeck.obd.disconnect { !cardeck.obd.pairing }
            keepAwake(false)
            inForeground = false
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            // Refusé par Android si une demande de démarrage est arrivée depuis : s'arrêter la ferait perdre.
            if (stopSelfResult(asked)) return true
            goForeground(RECHERCHE)
        }
        sleeping = false
        idle.reset()
        return false
    }

    private fun endTrip() {
        val r = recorder ?: return
        finishing = r
        // Fin réelle : moteur coupé, calculateur muet ou liaison perdue, souvent bien avant d'en être sûr.
        r.finish(watch.endedAt?.let { SystemClock.elapsedRealtime() - it } ?: 0L) { saved, km ->
            lastNote.value = if (saved) "Dernier trajet enregistré · ${fr(km, 1)} km" else "Dernier trajet trop court (moins de 200 m) : non enregistré"
        }
        recorder = null
        recording = false
        tripVehicle = null
        watch.reset()
    }

    companion object {
        private const val CHANNEL = "vehicle"
        private const val NOTIF_ID = 42

        private const val RECHERCHE = "Recherche du boîtier OBD2…"

        /** Lancé sans rouler : délai avant la veille (une fois CarDeck quittée). */
        private const val IDLE_MS = 5 * 60_000L

        /** Durée de sécurité du verrou d'éveil (renouvelé chaque minute). */
        private const val WAKE_MS = 5 * 60_000L

        /** Lues à chaque tour : régime, vitesse, charge, avance, MAP, débit d'air, papillon, pression atmosphérique. */
        private val HOT_IDS = setOf("std0C", "std0D", "std04", "std0E", "std0B", "std10", "std11", "std33")

        /** État du suivi pour l'interface (null = service arrêté). */
        val live = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        /** Un trajet est en cours d'enregistrement. */
        @Volatile var recording = false
            private set

        /** Un trajet est en cours, ou sa fin n'est pas encore écrite. */
        val busy: Boolean get() = recording || TripRecorder.saving

        /** Issue du dernier trajet (enregistré ou trop court). */
        val lastNote = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

        /** Demandes adressées au suivi : une boucle en attente y répond aussitôt. */
        private val pokes = kotlinx.coroutines.flow.MutableStateFlow(0)

        /** Fait repartir la boucle d'un suivi déjà lancé (rien s'il est arrêté). */
        fun poke() = pokes.update { it + 1 }

        /** Démarre le suivi si un véhicule existe (ouverture de CarDeck, « Se connecter », réveil par Bluetooth), ou le réveille. */
        fun start(ctx: Context) {
            poke()
            if (ctx.cardeck.repo.vehicles.value.isEmpty()) return
            if (Build.VERSION.SDK_INT >= 34 && !Perms.bluetoothOk(ctx) && !Perms.has(ctx, android.Manifest.permission.CHANGE_NETWORK_STATE)) return
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TripService::class.java)) }
        }
    }
}

/** Compte le temps passé sans trajet, CarDeck quittée : [expired] après [limitMs] ; [reset] le remet à zéro. */
internal class IdleTimer(private val limitMs: Long) {
    enum class Step {
        Attendre,

        /** Délai dépassé : la voiture est lue une dernière fois (le téléphone a pu dormir pendant qu'elle démarrait). */
        DerniereLecture,
        Veille,
    }

    private var since: Long? = null
    private var looked = false

    fun reset() { since = null; looked = false }

    /** À appeler une fois par tour. */
    fun step(now: Long): Step = when {
        !expired(now) -> Step.Attendre
        looked -> Step.Veille
        else -> Step.DerniereLecture.also { looked = true }
    }

    fun expired(now: Long): Boolean {
        val start = since ?: now.also { since = it }
        return now - start > limitMs
    }
}
