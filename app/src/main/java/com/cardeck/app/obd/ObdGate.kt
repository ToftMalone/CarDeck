package com.cardeck.app.obd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/** Qui garde le boîtier pour lui seul : les lectures continues sont alors en pause. */
enum class ObdUser(
    /** Affiché à la place des valeurs, qui ne sont plus à jour. */
    val pause: String,
    /** Raison d'un refus : la demande n'attend pas son tour. */
    val refusal: String,
) {
    Explorer("Lecture en pause : exploration en cours", "Exploration en cours : arrêtez-la d'abord"),
    Terminal("Lecture en pause : terminal OBD en cours d'utilisation", "Terminal OBD en cours d'utilisation : quittez-le d'abord"),
    Diagnostic("Lecture en pause : diagnostic en cours", "Diagnostic en cours : attendez qu'il se termine"),
}

/** Tour obtenu, avec son résultat (null si la liaison manque). */
internal class Turn<out T>(val value: T)

/**
 * Tour de parole auprès du boîtier : une seule demande à la fois. Trois façons d'attendre : sans limite ([inTurn], demande
 * principale de l'utilisateur), en s'effaçant devant qui garde le boîtier ([yielding], lectures du service), ou presque pas
 * ([now], effacement : tout de suite ou pas du tout).
 */
internal class ObdGate {
    private val mutex = Mutex()
    private val waiting = AtomicInteger()

    private val _users = MutableStateFlow<Set<ObdUser>>(emptySet())
    val users: StateFlow<Set<ObdUser>> = _users

    fun mark(user: ObdUser, on: Boolean) = _users.update { if (on) it + user else it - user }

    /** Une demande attend : une longue recherche du service doit lui laisser la place. */
    val wanted: Boolean get() = waiting.get() > 0

    suspend fun <T> inTurn(block: suspend () -> T): T {
        val me = Any()
        waiting.incrementAndGet()
        try { mutex.lock(me) } finally { waiting.decrementAndGet() }
        return holding(me, block)
    }

    /** Null dès que [giveUp] est vrai avant d'avoir obtenu le boîtier : l'appelant n'est jamais bloqué derrière une exploration. */
    suspend fun <T> yielding(giveUp: () -> Boolean, block: suspend () -> T): Turn<T>? {
        val me = Any()
        while (true) {
            if (giveUp()) return null
            if (lock(me, 200)) return Turn(holding(me, block))
        }
    }

    /**
     * Null si quelqu'un garde le boîtier, ou s'il n'est pas libre après [patienceMs] (le temps qu'une lecture en cours se
     * termine). La demande n'est alors pas remise à plus tard : [block] ne s'exécutera jamais. [user] : marqué pendant l'échange.
     */
    suspend fun <T> now(user: ObdUser?, patienceMs: Long = PATIENCE_MS, block: suspend () -> T): Turn<T>? {
        if (_users.value.isNotEmpty()) return null
        val me = Any()
        waiting.incrementAndGet()
        val mine = try { lock(me, patienceMs) } finally { waiting.decrementAndGet() }
        if (!mine) return null
        return Turn(holding(me) {
            if (user != null) mark(user, true)
            try { block() } finally { if (user != null) mark(user, false) }
        })
    }

    private suspend fun lock(me: Any, ms: Long): Boolean {
        // Le délai peut tomber à l'instant même où le verrou est obtenu : c'est le verrou qui dit s'il est à nous.
        try {
            withTimeoutOrNull(ms) { mutex.lock(me) }
        } catch (c: CancellationException) {
            if (mutex.holdsLock(me)) mutex.unlock(me)
            throw c
        }
        return mutex.holdsLock(me)
    }

    private suspend fun <T> holding(me: Any, block: suspend () -> T): T = try { block() } finally { mutex.unlock(me) }

    companion object {
        /** Une lecture du service dure bien moins ; au-delà, le boîtier est occupé par autre chose. */
        const val PATIENCE_MS = 3_000L
    }
}
