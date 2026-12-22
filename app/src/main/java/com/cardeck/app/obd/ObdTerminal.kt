package com.cardeck.app.obd

import com.cardeck.app.data.StdPids
import com.cardeck.app.explorer.Explore

/** Ce que l'utilisateur a tapé dans le terminal : une commande prête à partir, ou la raison pour laquelle elle ne part pas. */
sealed interface TerminalInput {
    data class Command(val text: String) : TerminalInput
    data class Refused(val reason: String) : TerminalInput
}

/** Une information lisible tirée d'une réponse : calculateur, intitulé (« CAL ID »…) et valeur. */
data class TerminalInfo(val ecu: String, val label: String, val value: String)

/** Terminal OBD : contrôle de la saisie et traduction des réponses (sans liaison, donc testable). */
object ObdTerminal {
    const val READ_ONLY = "Commande non envoyée : seuls les services de lecture 01, 02, 03, 06, 07, 09 et 0A sont autorisés. Pour effacer les codes défaut, utilisez la page Diagnostic."
    const val RAW_FRAMES = "Commande non envoyée : le formatage CAN est coupé. Tapez ATCAF1 pour le remettre."
    private const val NOT_SAFE = "Commande du boîtier bloquée : elle modifie un réglage durable, le met en veille ou coupe la liaison."
    const val INTERRUPTED = "Pas d'invite « > » après 10 s (ou réponse très longue) : commande interrompue."
    const val WAITED = "Le calculateur a demandé un délai (7F xx 78) : CarDeck a continué d'attendre sa réponse."
    const val STILL_PENDING = "Le calculateur prépare encore sa réponse (7F xx 78) : renvoyez la commande dans quelques secondes."

    /** Services OBD autorisés, tous en lecture (le 04, effacement des défauts, n'en fait pas partie). */
    private val SERVICES = setOf("01", "02", "03", "06", "07", "09", "0A")

    /**
     * Espaces retirés, majuscules. Seuls des octets hexadécimaux ou une commande AT passent : le boîtier ignore les caractères
     * de contrôle, et un retour chariot caché enverrait une seconde commande sans contrôle. La liste blanche d'[Elm327]
     * juge ensuite le service demandé ; ici sont écartées en plus les commandes AT sans intérêt ou risquées à la main.
     */
    fun parse(input: String): TerminalInput {
        val c = input.filterNot { it.isWhitespace() }.uppercase()
        if (c.isEmpty()) return TerminalInput.Refused("Tapez une commande, par exemple 0904.")
        if (c.startsWith("AT")) {
            val a = c.drop(2)
            return when {
                !Regex("[0-9A-Z@.]{1,30}").matches(a) -> TerminalInput.Refused("Commande AT incorrecte.")
                // PP, @3, SD, CV : mémoire du boîtier ; LP : veille ; BRD, SW, WM : liaison ou envois automatiques.
                // Protocoles A, B, C et PB : réglages libres, où le boîtier peut envoyer la demande en trame brute.
                listOf("PP", "@3", "SD", "CV", "LP", "BRD", "SW", "WM", "PB").any { a.startsWith(it) } ||
                    Regex("[ST]PA?[ABC]").matches(a) -> TerminalInput.Refused(NOT_SAFE)
                else -> TerminalInput.Command(c)
            }
        }
        // Un chiffre de plus à la fin = nombre de réponses attendues (ELM327).
        if (!Regex("[0-9A-F]{2,33}").matches(c)) return TerminalInput.Refused("Commande incorrecte : tapez des chiffres hexadécimaux (0904) ou une commande AT.")
        return if (c.take(2) in SERVICES) TerminalInput.Command(c) else TerminalInput.Refused(READ_ONLY)
    }

    private fun isPending(m: List<Int>) = m.size >= 3 && m[0] == 0x7F && m[2] == 0x78

    /** Un calculateur a demandé un délai pour [cmd] et n'a pas encore répondu. */
    fun pending(cmd: String, messages: List<Pair<String, List<Int>>>): Boolean =
        !cmd.startsWith("AT") && messages.any { (ecu, m) -> isPending(m) && messages.none { it.first == ecu && !isPending(it.second) } }

    /** Explication d'un message du boîtier sans donnée du véhicule, ou null. */
    fun adapterMessage(r: String): String? {
        val u = r.uppercase()
        return when {
            r.isBlank() -> "Réponse vide."
            "UNABLE TO CONNECT" in u -> "Le véhicule ne répond pas : mettez le contact."
            "NO DATA" in u -> "Aucune réponse : contact coupé, ou donnée non fournie par ce véhicule."
            "BUFFER FULL" in u -> "Réponse trop longue pour ce boîtier."
            "ERROR" in u -> "Erreur de communication avec le véhicule."
            "STOPPED" in u -> "Commande interrompue : renvoyez-la."
            u.lines().any { it.trim() == "?" } -> "Commande inconnue du boîtier."
            else -> null
        }
    }

    /** Traduit les réponses [messages] (calculateur → octets, service compris) à la commande [cmd]. */
    fun explain(cmd: String, messages: List<Pair<String, List<Int>>>, can: Boolean): List<TerminalInfo> {
        if (cmd.startsWith("AT") || cmd.length < 2) return emptyList()
        val sid = cmd.take(2).toInt(16)
        // « Réponse en préparation » (78) : sans intérêt si la vraie réponse du même calculateur a suivi.
        val kept = messages.filter { (ecu, m) -> !isPending(m) || messages.none { it.first == ecu && !isPending(it.second) } }
        return (if (can) kept else mergeLegacy(kept)).flatMap { (ecu, m) ->
            when {
                m.size >= 3 && m[0] == 0x7F && m[1] == sid ->
                    listOf(TerminalInfo(ecu, "Refus du calculateur", Explore.REFUSALS[m[2]]?.first ?: "code %02X".format(m[2])))
                m.firstOrNull() == sid + 0x40 -> positive(cmd, sid, m, can).map { (l, v) -> TerminalInfo(ecu, l, v) }
                else -> emptyList()
            }
        }
    }

    /** Hors CAN, une réponse du service 09 arrive en plusieurs lignes « 49 04 [n° de ligne] 4 octets » : elles sont recollées. */
    private fun mergeLegacy(messages: List<Pair<String, List<Int>>>): List<Pair<String, List<Int>>> {
        val (info, others) = messages.partition { it.second.size > 3 && it.second[0] == 0x49 }
        return others + info.groupBy { it.first to it.second[1] }.map { (k, l) -> k.first to listOf(0x49, k.second, 1) + l.flatMap { it.second.drop(3) } }
    }

    private fun positive(cmd: String, sid: Int, m: List<Int>, can: Boolean): List<Pair<String, String>> {
        when (sid) {
            0x03, 0x07, 0x0A -> {
                val codes = Explore.dtcs(m.toIntArray(), can)
                return listOf("Codes défaut" to codes.joinToString(", ").ifEmpty { "Aucun code" })
            }
            0x09 -> {
                val pid = m.getOrNull(1) ?: return emptyList()
                val d = m.drop(3)
                return when (pid) {
                    0x00 -> supported(0x00, d)
                    0x02 -> text(d)?.let { listOf("VIN" to it) }
                    // 16 caractères par logiciel, complétés par des zéros ; plusieurs si le calculateur en contient plusieurs.
                    0x04 -> d.chunked(16).mapNotNull { text(it) }.map { "CAL ID" to it }
                    0x06 -> d.chunked(4).filter { it.size == 4 }.map { b -> "CVN" to b.joinToString("") { "%02X".format(it) } }
                    0x0A -> text(d)?.let { listOf("Nom du calculateur" to it) }
                    else -> null
                }.orEmpty()
            }
            0x01 -> {
                val pid = m.getOrNull(1) ?: return emptyList()
                // Plusieurs PIDs dans une même demande : la réponse brute suffit.
                if (cmd.length > 5 || cmd.length < 4 || cmd.substring(2, 4).toInt(16) != pid) return emptyList()
                val d = m.drop(2)
                if (pid % 0x20 == 0) return supported(pid, d)
                val b = d.toIntArray()
                return StdPids.all.filter { StdPids.pidNumber(it) == pid && b.size >= it.size }.mapNotNull { p ->
                    runCatching { p.decode(b) }.getOrNull()?.takeIf { !it.isNaN() }?.let { p.label to "${p.text(it)} ${p.unit}".trim() }
                }
            }
        }
        return emptyList()
    }

    private fun supported(base: Int, d: List<Int>): List<Pair<String, String>> {
        val pids = d.take(4).flatMapIndexed { i, v -> (0..7).filter { v and (0x80 shr it) != 0 }.map { base + i * 8 + it + 1 } }
        return listOf("Données disponibles" to pids.joinToString(" ") { "%02X".format(it) }.ifEmpty { "Aucune" })
    }

    /** Texte ASCII sans le remplissage (00, FF, espaces) . */
    private fun text(d: List<Int>): String? {
        val b = d.dropWhile { it == 0 }.dropLastWhile { it == 0 || it == 0xFF }
        return b.map { if (it in 0x20..0x7E) it.toChar() else '.' }.joinToString("").trim().ifEmpty { null }
    }
}
