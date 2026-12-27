package com.cardeck.app.service

/**
 * Début et fin d'un trajet d'après ce que répond la voiture. Aucune horloge ni appel à Android ici : [now] vient de l'appelant.
 */
internal class TripWatch(
    /** Calculateur muet : contact coupé. */
    private val silentMs: Long = 3_000L,
    /** Moteur coupé et voiture arrêtée, calculateur qui répond : arrêt automatique au feu, hybride, ou contact laissé mis. */
    private val stoppedMs: Long = 5 * 60_000L,
    /** Liaison avec le boîtier perdue. */
    private val lostMs: Long = 60_000L,
) {
    enum class Verdict {
        Rien,
        Debut,

        /** Contact coupé, ou boîtier perdu pour de bon : le trajet est clos, CarDeck n'a plus rien à attendre. */
        Fin,

        /** Moteur coupé depuis longtemps, mais la voiture répond encore : le trajet est clos, sans mise en veille. */
        FinArret,
    }

    /** Depuis quand le calculateur ne répond plus (0 : il répond). */
    var engineOffSince = 0L
        private set

    /** Depuis quand le moteur est coupé, voiture arrêtée (0 : il tourne ou elle roule). */
    var stoppedSince = 0L
        private set

    /** Depuis quand la liaison avec le boîtier est perdue (0 : elle est là). */
    var lostSince = 0L
        private set

    /** Fin réelle du trajet : début du premier des trois comptes depuis que la voiture roulait encore (null : elle roule). */
    var endedAt: Long? = null
        private set

    /**
     * Régime et vitesse lus à l'instant [now], null si la voiture ne les donne pas. Une voiture hybride ou électrique roule
     * moteur arrêté : une vitesse suffit pour commencer le trajet et le garder ouvert.
     */
    fun onEngine(rpm: Double?, speed: Int?, now: Long, recording: Boolean): Verdict {
        lostSince = 0L
        if ((rpm ?: 0.0) > RUNNING_RPM || (speed ?: 0) > 0) {
            engineOffSince = 0L
            stoppedSince = 0L
            endedAt = null
            return if (recording) Verdict.Rien else Verdict.Debut
        }
        if (!recording) return Verdict.Rien
        if (endedAt == null) endedAt = now
        if (rpm == null && speed == null) {
            if (engineOffSince == 0L) engineOffSince = now
            return if (now - engineOffSince > silentMs) Verdict.Fin else Verdict.Rien
        }
        engineOffSince = 0L
        if (stoppedSince == 0L) stoppedSince = now
        return if (now - stoppedSince > stoppedMs) Verdict.FinArret else Verdict.Rien
    }

    /** Liaison avec le boîtier perdue pendant un trajet. */
    fun onLinkLost(now: Long): Verdict {
        if (lostSince == 0L) lostSince = now
        if (endedAt == null) endedAt = now
        return if (now - lostSince > lostMs) Verdict.Fin else Verdict.Rien
    }

    /**
     * Boîtier pris par un diagnostic, l'explorateur ou le terminal : la voiture a pu repartir entre-temps, les comptes
     * recommencent ensuite. [endedAt] reste : garé avant un diagnostic, le trajet s'est bien fini là. S'il a continué, la
     * première lecture l'efface, ou le GPS le montre ([closingDelay]).
     */
    fun pause() {
        engineOffSince = 0L
        stoppedSince = 0L
        lostSince = 0L
    }

    /** Trajet clos ou commencé : tout repart de zéro. */
    fun reset() {
        pause()
        endedAt = null
    }

    companion object {
        /** Au-dessus, le moteur tourne. */
        const val RUNNING_RPM = 300.0
    }
}

/**
 * Rythme des recherches de protocole tant que la voiture ne répond pas. Le protocole le plus probable est essayé à chaque
 * tour (l'utilisateur met le contact et attend) ; la recherche automatique, qui occupe le boîtier jusqu'à 30 s, seulement de
 * temps en temps : tout de suite, puis chaque minute. Protocole déjà [known] : la voiture répondra dessus dès le contact
 * mis, et une recherche en cours à ce moment-là ne ferait que retarder la réponse ; elle est donc rare (boîtier changé de voiture).
 */
internal class ContactPlan(private val known: Boolean, start: Long) {
    private var next = if (known) start + KNOWN_MS else start

    fun search(now: Long): Boolean = now >= next

    /** Recherche menée à son terme, sans réponse. */
    fun searched(now: Long) { next = now + if (known) KNOWN_MS else UNKNOWN_MS }

    companion object {
        const val UNKNOWN_MS = 60_000L
        const val KNOWN_MS = 3 * 60_000L
    }
}

/**
 * Données lentes lues en écoutant le bus : le kilométrage chaque minute, le carburant et la température extérieure toutes les
 * 5 minutes. Pendant cette écoute, jusqu'à 2 s, le boîtier ne répond à aucune question et le régime, la vitesse ou la pression ne sont pas relevés.
 */
internal class BusRhythm {
    private val next = HashMap<String, Long>()
    private val missed = HashSet<String>()

    fun due(id: String, now: Long): Boolean = now >= (next[id] ?: now)

    /** [asked] viennent d'être écoutées, [got] ont été reçues. Une donnée manquée est retentée une fois plus tôt. */
    fun done(asked: List<String>, got: Set<String>, now: Long) {
        for (id in asked) {
            val again = id !in got && missed.add(id)
            if (!again) missed -= id
            next[id] = now + if (again) RETRY_MS else if (id in EACH_MINUTE) MINUTE_MS else PERIOD_MS
        }
    }

    /** Voiture retrouvée ou trajet commencé : tout est relu aussitôt. */
    fun reset() { next.clear(); missed.clear() }

    companion object {
        const val PERIOD_MS = 5 * 60_000L
        const val MINUTE_MS = 60_000L
        private val EACH_MINUTE = setOf("swift_odo")
        const val RETRY_MS = 10_000L
    }
}
