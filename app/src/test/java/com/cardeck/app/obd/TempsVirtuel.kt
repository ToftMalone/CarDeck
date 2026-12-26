package com.cardeck.app.obd

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.PriorityQueue
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/** Horloge des tests : les délais passent aussitôt, dans l'ordre. Une recherche de 30 s se vérifie sans attendre 30 s. */
@OptIn(InternalCoroutinesApi::class, ExperimentalCoroutinesApi::class)
internal class TempsVirtuel : CoroutineDispatcher(), Delay {
    /** Temps écoulé (ms). */
    var now = 0L
        private set

    private class Timer(val at: Long, val n: Long, val run: Runnable) : DisposableHandle {
        var off = false
        override fun dispose() { off = true }
    }

    private val ready = ArrayDeque<Runnable>()
    private val timers = PriorityQueue<Timer>(compareBy<Timer>({ it.at }, { it.n }))
    private var count = 0L

    private fun later(ms: Long, run: Runnable) = Timer(now + ms.coerceAtLeast(0), count++, run).also { timers += it }

    override fun dispatch(context: CoroutineContext, block: Runnable) { ready += block }
    override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) {
        later(timeMillis) { if (continuation.isActive) continuation.resume(Unit) }
    }
    override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle = later(timeMillis, block)

    fun <T> run(block: suspend CoroutineScope.() -> T): T {
        val scope = CoroutineScope(this + SupervisorJob())
        val r = scope.async(block = block)
        while (!r.isCompleted) {
            val task = ready.removeFirstOrNull() ?: generateSequence { timers.poll() }.firstOrNull { !it.off }?.also { now = maxOf(now, it.at) }?.run
            (task ?: error("Test bloqué : plus rien à attendre")).run()
        }
        scope.cancel()
        return r.getCompleted()
    }
}

/**
 * Boîtier ELM327 factice, à l'heure virtuelle : la réponse arrive après l'envoi, tout caractère reçu pendant une commande
 * l'interrompt (« STOPPED ») et est perdu, et la recherche automatique (ATSP0) dure [searchMs].
 */
internal class BoitierSimule(
    private val scope: CoroutineScope,
    /** Seul protocole sur lequel la voiture répond. */
    private val protocol: String = "6",
    private val searchMs: Long = 11_000,
    /** Réponses de la voiture ; « demande + H » : la même, en-têtes affichés (ATH1). */
    private val answers: Map<String, String> = emptyMap(),
    /** Réponse à ATDPN d'un boîtier qui ne sait pas dire son protocole. */
    private val number: String? = null,
) : ObdTransport {
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    val sent = mutableListOf<String>()

    /** Contact mis : la voiture répond. */
    var ignition = true

    /** Boîtier débranché : plus aucune réponse. */
    var dead = false

    private var selected = "0"
    private var found: String? = null
    private var headers = false
    private var job: Job? = null

    override suspend fun open() {}
    override fun close() {}

    private fun say(s: String) { incoming.trySend("$s\r\r>".toByteArray()) }

    override suspend fun send(data: ByteArray) {
        if (dead) return
        if (job?.isActive == true) { job?.cancel(); say("STOPPED"); return }
        val c = String(data).trim()
        if (c.isEmpty()) return
        sent += c
        job = scope.launch { say(answer(c)) }
    }

    private suspend fun answer(c: String): String {
        if (c.startsWith("AT")) {
            delay(if (c == "ATZ") 600 else 20)
            if (c == "ATZ") { selected = "0"; found = null }
            if (c.startsWith("ATH")) headers = c == "ATH1"
            if (c.startsWith("ATSP")) { selected = c.drop(4); found = null }
            return when (c) {
                "ATZ" -> "\r\rELM327 v2.2"
                "ATDPN" -> number ?: if (selected == "0") "A" + (found ?: "0") else selected
                else -> "OK"
            }
        }
        val bus = if (selected != "0") selected else found
        if (bus == null) {
            // Contact coupé : tous les protocoles y passent, plus longtemps encore.
            delay(if (ignition) searchMs else 45_000)
            if (!ignition) return "SEARCHING...\rUNABLE TO CONNECT"
            found = protocol
            return "SEARCHING...\r" + reply(c)
        }
        if (bus != protocol || !ignition) { delay(900); return "CAN ERROR" }
        delay(60)
        return reply(c)
    }

    private fun reply(c: String) = (if (headers) answers[c + "H"] else null) ?: answers[c] ?: answers[c.removeSuffix("1")]?.takeIf { c.length == 5 } ?: when (c) {
        "0100", "01001" -> "41 00 BE 3F A8 13"
        "010C", "010C1" -> "41 0C 0C 80"
        else -> "NO DATA"
    }
}
