package com.cardeck.app.obd

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import java.util.concurrent.atomic.AtomicInteger

/** Un échange du terminal : commande, réponse brute, informations lisibles et message éventuel. */
data class TerminalEntry(
    val cmd: String, val raw: String, val infos: List<TerminalInfo> = emptyList(), val note: String? = null,
    /** Heure d'envoi. */
    val at: Long = System.currentTimeMillis(),
)

/**
 * Session du terminal OBD. De la première commande jusqu'à la fermeture de la page (ou [IDLE_MS] sans commande), le terminal
 * garde le boîtier pour lui : ses réglages (ATSH…) tiennent d'une commande à l'autre et ne faussent aucune autre lecture.
 * À la fin, le boîtier est remis à zéro et CarDeck reprend ses lectures.
 */
class TerminalSession(private val obd: ObdManager, private val scope: CoroutineScope) {
    val entries = mutableStateListOf<TerminalEntry>()
    var busy by mutableStateOf(false)
        private set
    private var queue: Channel<String>? = null

    /** Envoie [input] ; ignoré si une commande est déjà en cours. Appelé depuis l'interface. */
    fun send(input: String) {
        if (busy) return
        val cmd = when (val p = ObdTerminal.parse(input)) {
            is TerminalInput.Refused -> { add(TerminalEntry(input.trim(), "", note = p.reason)); return }
            is TerminalInput.Command -> p.text
        }
        busy = true
        if (queue?.trySend(cmd)?.isSuccess == true) return
        val q = Channel<String>(Channel.UNLIMITED).also { it.trySend(cmd); queue = it }
        scope.launch(Dispatchers.IO) { run(q) }
    }

    /** Page fermée : la commande en cours se termine, puis le boîtier est rendu. */
    fun close() { queue?.close(); queue = null }

    /** Sessions en cours : une nouvelle peut attendre que la précédente ait rendu le boîtier. */
    private val running = AtomicInteger()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun run(q: Channel<String>) {
        running.incrementAndGet()
        obd.terminal = true
        var waiting: String? = null
        try {
            val ok = obd.use { e ->
                try {
                    // En-têtes affichés (quel calculateur répond), attente fixe d'une seconde : un CVN peut être long à venir.
                    e.raw("ATH1"); e.raw("ATAT0"); e.raw("ATSTFF")
                    while (true) {
                        // select : une commande arrivée à l'instant du délai n'est jamais perdue.
                        val r = select { q.onReceiveCatching { it }; onTimeout(IDLE_MS) { null } }
                        if (r == null) {
                            // Fermée d'abord : une commande déjà en file est encore traitée, la suivante ouvre une session.
                            q.close()
                            continue
                        }
                        val cmd = r.getOrNull() ?: break
                        waiting = cmd
                        val entry = exchange(e, cmd)
                        waiting = null
                        withContext(Dispatchers.Main) { add(entry); busy = false }
                    }
                } finally {
                    withContext(NonCancellable) { e.reset(search = false) }
                }
                true
            }
            val lost = waiting ?: q.tryReceive().getOrNull()
            if (ok == null && lost != null) {
                q.close()
                withContext(Dispatchers.Main) { add(TerminalEntry(lost, "", note = "Le boîtier n'est pas connecté ou ne répond plus.")); busy = false }
            }
        } finally {
            q.close()
            if (running.decrementAndGet() == 0) obd.terminal = false
        }
    }

    private fun add(e: TerminalEntry) {
        entries.add(e)
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
    }

    companion object {
        private const val IDLE_MS = 180_000L
        private const val MAX_ENTRIES = 500
        /** Attente de l'invite « > » du boîtier. */
        private const val TIMEOUT_MS = 10_000L

        /** Attente de la vraie réponse après « 7F xx 78 » (la norme laisse 5 s au calculateur, qui peut redemander un délai). */
        private const val PENDING_MS = 10_000L

        private val ANSWER = Regex("(?m)^([0-9A-F]{3}|(?:[0-9A-F]{2} ){3}[0-9A-F]{2}) (.*)[\\r\\n]")

        /** Envoie [cmd] (déjà contrôlée) et traduit la réponse. */
        internal suspend fun exchange(e: Elm327, cmd: String): TerminalEntry {
            val at = System.currentTimeMillis()
            val r = e.terminal(cmd, TIMEOUT_MS)
            if (r.text == Elm327.BLOCKED) return TerminalEntry(cmd, "", note = if (e.unformatted) ObdTerminal.RAW_FRAMES else ObdTerminal.READ_ONLY, at = at)
            var raw = r.text
            var note: String? = if (r.interrupted) ObdTerminal.INTERRUPTED else null
            if (!r.interrupted && ObdTerminal.pending(cmd, e.messages(raw))) {
                raw += "\n" + waitAnswer(e, cmd, raw)
                note = if (ObdTerminal.pending(cmd, e.messages(raw))) ObdTerminal.STILL_PENDING else ObdTerminal.WAITED
            }
            val infos = ObdTerminal.explain(cmd, e.messages(raw), e.isCan)
            return TerminalEntry(cmd, raw, infos, note ?: if (infos.isEmpty()) ObdTerminal.adapterMessage(raw) else null, at)
        }

        /**
         * « 7F xx 78 » : le calculateur prépare sa réponse, mais le boîtier (surtout un clone) a déjà rendu la main. CarDeck
         * écoute alors ce seul calculateur (ATCRA + ATMA). Une réponse courte est complète ; une réponse longue commence
         * seulement (le boîtier n'en demande pas la suite pendant une écoute) : elle est prête, la demande est donc renvoyée.
         */
        private suspend fun waitAnswer(e: Elm327, cmd: String, raw: String): String {
            val id = if (e.isCan) raw.lines().firstNotNullOfOrNull { l -> ANSWER.find("$l\n")?.takeIf { " 7F " in " ${it.groupValues[2]}" }?.groupValues?.get(1) } else null
            if (id != null) {
                e.raw("ATCRA" + id.replace(" ", ""))
                val heard = try {
                    e.terminal("ATMA", PENDING_MS) { sb -> ANSWER.findAll(sb).any { m -> !m.groupValues[2].contains(Regex("7F [0-9A-F]{2} 78")) } }.text
                } finally { withContext(NonCancellable) { e.raw("ATCRA") } }
                val lines = heard.lines().filter { ANSWER.containsMatchIn("$it\n") }
                val answer = e.messages(lines.joinToString("\n"))
                val long = lines.any { l -> ANSWER.find("$l\n")!!.groupValues[2].startsWith("1") }
                if (!long && answer.isNotEmpty() && !ObdTerminal.pending(cmd, answer)) return heard
                return heard + "\n" + e.terminal(cmd, TIMEOUT_MS).text
            }
            // Calculateur inconnu (en-têtes masqués) ou hors CAN : pas d'écoute ciblée possible, la demande est renvoyée.
            kotlinx.coroutines.delay(2_000)
            return e.terminal(cmd, TIMEOUT_MS).text
        }
    }
}
