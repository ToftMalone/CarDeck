package com.cardeck.app.obd

import com.cardeck.app.data.DtcStatus
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.fr
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

enum class ClearResult { Cleared, Refused, NoAnswer }

/** Issue de l'effacement d'un calculateur ; [nrc] = code de refus éventuel (0x22 : conditions non remplies…). */
data class ClearOutcome(val result: ClearResult, val nrc: Int? = null)

/** Dialogue avec un interpréteur ELM327 (commandes AT + requêtes OBD2). */
class Elm327(private val t: ObdTransport) {
    private val buf = StringBuilder()

    var version: String = "ELM327"
        private set

    /** Numéro de protocole OBD retourné par ATDPN (ex. « 6 » = ISO 15765-4 CAN 11 bits 500 kb/s). */
    var protocolNum: String = ""
        private set
    var protocolName: String = ""
        private set

    /** Lecture seule (activée à chaque connexion, pour toutes les voitures) : seuls les services de la liste blanche partent vers la voiture. */
    var readOnly = false

    /**
     * Réponse rapide : un « 1 » ajouté aux requêtes OBD dont la réponse tient dans une trame évite d'attendre
     * la fin du délai (~200 ms) prévu pour d'autres calculateurs. Activé seulement si le boîtier l'accepte et si un seul
     * calculateur répond : avec deux (moteur et boîte d'une BMW), la réponse du plus lent, arrivée après coup, serait prise
     * pour celle de la demande suivante.
     */
    var fast = false
        private set

    /** Calculateurs qui ont répondu à la dernière prise de contact (0 : aucun contact encore). */
    var responders = 0
        private set

    /** Protocole essayé en premier : celui du modèle ou le dernier trouvé pour cette voiture, sinon le CAN 11 bits à 500 kb/s. */
    private var firstProtocol = DEFAULT_PROTOCOL

    /** Protocole réglé dans le boîtier (dernier ATSP accepté, « 0 » = recherche automatique), null s'il est inconnu. */
    private var selected: String? = null

    /** Protocole sur lequel la voiture a répondu pendant cette liaison (« 6 »…), null sinon. */
    val foundProtocol: String? get() = protocolNum.takeLast(1).ifEmpty { null }

    /** Commande partie sans que le boîtier ait rendu la main (échange abandonné) : la suivante doit d'abord l'interrompre. */
    private var pending = false

    /** Un réglage (en-tête, filtre, affichage, délai…) a été changé depuis la dernière remise à zéro du boîtier. */
    private var touched = false

    /** Échange abandonné ici : les réglages laissés dans le boîtier feraient paraître la voiture muette. */
    val unsettled: Boolean get() = rawFrames || touched

    /** Avant [cmd] : échange abandonné interrompu (sinon le boîtier avalerait le début de celle-ci), restes jetés. */
    private suspend fun ready(cmd: String) {
        if (cmd.startsWith("AT", ignoreCase = true) && cmd.uppercase() !in QUERIES) touched = true
        if (pending) stopListening(waitMs = PROMPT_MS)
        while (t.incoming.tryReceive().isSuccess) { /* purge */ }
        pending = true
    }

    /** PIDs que la voiture ne donne pas dans une demande groupée : nombre d'échecs d'affilée (voir [readAll]). */
    private val groupMisses = HashMap<Int, Int>()

    /** Commandes AT propres au modèle (rejouées après un dialogue avec un autre calculateur). */
    private var extraInit: List<String> = emptyList()

    /** Calculateurs déjà passés en session par défaut KWP (10 81) depuis l'initialisation. */
    private val sessions = mutableSetOf<String>()

    val isCan get() = protocolNum.lastOrNull()?.let { it in '6'..'9' || it in 'A'..'C' } ?: true

    /**
     * CAN à identifiants 11 bits (protocoles 6 et 8) : seuls ces protocoles utilisent les adresses 7DF / 7E0 / 7E8…
     * En CAN 29 bits et sur les anciens protocoles (K-Line, J1850), l'en-tête par défaut du boîtier ne doit pas être touché.
     * Protocole encore inconnu (aucune réponse à 0100) : CAN 11 bits, le cas standard depuis 2008.
     */
    val is11bit get() = protocolNum.lastOrNull().let { it == null || it == '6' || it == '8' }

    /** Noms des calculateurs connus du modèle, par en-tête de réponse (« 18DAF115 » → « Moteur »). */
    var ecuNames: Map<String, String> = emptyMap()

    /** Journal des échanges (commande puis réponse brute), activé pendant un diagnostic. */
    var trace: StringBuilder? = null

    /** Ajoute une ligne de résumé au journal. */
    fun note(s: String) { trace?.append("# ")?.append(s)?.append('\n') }

    /**
     * Envoie une commande et renvoie la réponse nettoyée (lignes non vides, sans écho ni « SEARCHING… »).
     * Au bout de [timeoutMs] (ou dès que [stop] le demande), l'échange est interrompu par un espace et la réponse, incomplète,
     * compte comme une erreur : c'est la voiture qui ne répond pas (recherche de protocole trop longue…). Seule l'absence
     * d'invite « > » après cette interruption veut dire que le boîtier lui-même est perdu (IOException).
     */
    suspend fun raw(cmd: String, timeoutMs: Long = 8000, keepInit: Boolean = false, stop: (() -> Boolean)? = null): String {
        if (!allowed(cmd)) { trace?.append("> ")?.append(cmd)?.append("\nBLOQUÉ (lecture seule)\n"); return BLOCKED }
        ready(cmd)
        buf.clear()
        t.send((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val done = withTimeoutOrNull(timeoutMs) {
            while (true) {
                if (stop?.invoke() == true) return@withTimeoutOrNull false
                val chunk = (if (stop == null) t.incoming.receiveCatching() else receiveOrTick() ?: continue)
                    .getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                buf.append(String(chunk, Charsets.US_ASCII))
                if (chunk.any { it == '>'.code.toByte() }) break
                // Un vrai boîtier répond en quelques kilo-octets : un flot sans fin (faux boîtier, Wi-Fi pirate) saturerait la mémoire.
                if (buf.length > MAX_ANSWER) throw IOException("Réponse du boîtier anormalement longue : liaison coupée")
            }
            true
        }
        if (done != true) {
            stopListening(buf, PROMPT_MS)
            if ('>' !in buf) {
                trace?.append("> ")?.append(cmd)?.append("\n(pas de réponse du boîtier)\n")
                throw IOException("Le boîtier ne répond pas ($cmd)")
            }
        }
        pending = false
        val text = buf.substring(0, buf.indexOf(">"))
        confirm(cmd, text)
        trace?.takeIf { it.length < 2_000_000 }?.append("> ")?.append(cmd)?.append('\n')
            ?.append(text.replace('\r', '\n').lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "(vide)" })?.append('\n')
        return text.replace('\r', '\n').lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(cmd, ignoreCase = true) && !it.startsWith("SEARCHING") && (keepInit || !it.startsWith("BUS INIT")) }
            .joinToString("\n")
    }

    /** Morceau suivant de la réponse, ou null après un court instant sans rien (le temps de revoir s'il faut s'arrêter). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun receiveOrTick() = select { t.incoming.onReceiveCatching { it }; onTimeout(250) { null } }

    /**
     * Retour au formatage CAN automatique, compté seulement quand le boîtier l'a confirmé : « OK » à ATCAF1 ou ATD, réponse
     * normale à ATZ ou ATWS. Une commande perdue (boîtier resté en écoute, liaison coupée) laisse la lecture seule bloquer
     * toute demande, au lieu de croire le boîtier revenu à la normale alors qu'il enverrait les demandes en trames brutes.
     */
    private fun confirm(cmd: String, reply: String) {
        val c = cmd.uppercase().replace(" ", "")
        if (c.startsWith("ATSP") || c.startsWith("ATTP")) selected = c.drop(4).takeIf { !isError(reply) }
        if (c == "ATZ" || c == "ATWS" || c == "ATD") selected = null
        val ok = when (c) {
            "ATCAF1", "ATD" -> !isError(reply) && reply.contains("OK", ignoreCase = true)
            "ATZ", "ATWS" -> !isError(reply)
            else -> return
        }
        if (ok) rawFrames = false
    }

    fun isError(r: String): Boolean {
        val u = r.uppercase()
        return r.isBlank() || listOf(BLOCKED, "NO DATA", "UNABLE", "ERROR", "STOPPED", "?", "BUFFER FULL", "BUS BUSY", "NOT CONNECTED").any { u.contains(it) }
    }

    /** [protocol] : protocole connu de la voiture (ex. « 6 » = CAN 11 bits 500 kb/s), essayé en premier par [probe] et [contact]. */
    suspend fun init(protocol: String? = null, extra: List<String> = emptyList()) {
        // État du boîtier inconnu (il a pu rester en écoute ou en trames brutes) : aucune demande tant qu'ATZ n'a pas répondu.
        rawFrames = true
        var z = raw("ATZ", 6000)
        if (rawFrames) {
            // Boîtier resté en écoute du bus : ATZ l'a seulement arrêté (« STOPPED »). Une seconde fois, il redémarre.
            stopListening()
            z = raw("ATZ", 6000)
        }
        version = z.lines().lastOrNull { it.contains("ELM", true) || it.contains("v", true) }?.trim() ?: "ELM327"
        firstProtocol = protocol ?: DEFAULT_PROTOCOL
        // Requêtes OBD en adressage fonctionnel (7DF) : certains moteurs refusent le service 01 adressé directement.
        raw("ATE0"); raw("ATL0"); raw("ATS1"); raw("ATH0"); raw("ATAT1"); raw("ATST32"); raw("ATSP$firstProtocol")
        extraInit = extra
        extra.forEach { raw(it) }
        sessions.clear()
        groupMisses.clear()
        touched = false
    }

    /**
     * Remet le boîtier dans un état connu (ATZ puis réglages du modèle) et interroge le véhicule. [search] false : seulement
     * sur le protocole le plus probable, sans recherche automatique (boîtier rendu au suivi, qui reprend contact lui-même).
     */
    suspend fun reset(search: Boolean = true): Boolean {
        init(firstProtocol, extraInit)
        return (if (search) probe() else contact(search = false)).also { touched = false }
    }

    /**
     * Interroge le véhicule (0100). Renvoie true si au moins un calculateur répond (contact mis). La recherche automatique
     * n'est faite que si la voiture n'a pas déjà répondu pendant cette liaison : son protocole est alors connu.
     */
    suspend fun probe(): Boolean = contact(search = foundProtocol == null)

    /**
     * Prise de contact avec la voiture : le protocole le plus probable d'abord, avec un délai court ; puis, si rien ne répond
     * et si [search], la recherche automatique du boîtier. Elle essaie aussi les protocoles lents (ligne K réveillée à
     * 5 bauds…) et peut durer bien plus qu'une demande ordinaire : [stop] permet de l'abandonner. Une voiture muette
     * (contact coupé) ne coupe jamais la liaison avec le boîtier.
     */
    suspend fun contact(search: Boolean, stop: () -> Boolean = { false }): Boolean {
        if (selected != firstProtocol) raw("ATSP$firstProtocol")
        val wait = if (firstProtocol == AUTO) SEARCH_MS else if (firstProtocol in SLOW_PROTOCOLS) SLOW_MS else QUICK_MS
        var r = raw("0100", wait, stop = stop)
        if (!answered(r) && search && firstProtocol != AUTO && r != BLOCKED && !stop()) {
            raw("ATSP$AUTO")
            r = raw("0100", SEARCH_MS, stop = stop)
        }
        if (!answered(r)) return false
        // Boîtier qui ne sait pas dire son protocole : celui qu'on vient d'imposer, s'il y en a un.
        protocolNum = raw("ATDPN").trim().uppercase().takeIf { PROTOCOL.matches(it) } ?: selected?.takeIf { it != AUTO }.orEmpty()
        protocolName = raw("ATDP").trim().takeIf { !isError(it) }.orEmpty()
        // Recherche réussie, mais boîtier incapable de dire sur quoi : il reste en automatique, seul réglage dont on est sûr.
        firstProtocol = foundProtocol ?: if (selected == AUTO) AUTO else firstProtocol
        // Protocole trouvé par la recherche automatique : imposé ensuite, pour qu'une demande sans réponse (contact coupé) ne
        // relance pas toute la recherche. Pas sur la ligne K, qu'il faudrait réveiller une deuxième fois aussitôt.
        if (firstProtocol !in SLOW_PROTOCOLS && selected != firstProtocol) raw("ATSP$firstProtocol")
        val answers = pid01Answers(r, 0)
        responders = if (answers.any { it.size > 4 }) maxOf(2, answers.size) else answers.size
        // Réponse rapide, testée une fois : en CAN, la réponse à 0100 tient dans une trame.
        fast = false
        if (isCan && responders == 1) fast = answered(raw("01001", 3000))
        return true
    }

    /** Au moins un calculateur a répondu à 0100. */
    private fun answered(r: String) = !isError(r) && tokens(r).windowed(2).any { it[0] == "41" && it[1] == "00" }

    /** « 1 » final (réponse rapide) si la réponse du PID tient dans une trame CAN. */
    private fun quick(pid: Int): String = if (fast && (PID_LEN[pid] ?: 99) <= 5) "1" else ""

    private fun tokens(r: String): List<String> = r.split(Regex("\\s+")).filter { it.length == 2 && it.all { c -> c.isDigit() || c.uppercaseChar() in 'A'..'F' } }.map { it.uppercase() }

    /** Octets de données d'un PID du service 01 (premier calculateur répondant), ou null. */
    suspend fun pid01(pid: Int): IntArray? {
        val p = "%02X".format(pid)
        val r = raw("01$p" + quick(pid))
        if (isError(r)) return null
        for (line in r.lines()) {
            val tk = tokens(line)
            val i = tk.windowed(2).indexOfFirst { it[0] == "41" && it[1] == p }
            if (i >= 0) return tk.drop(i + 2).map { it.toInt(16) }.toIntArray()
        }
        return null
    }

    /** Octets de données d'un PID du service 01 pour chaque calculateur qui répond (demande diffusée). */
    suspend fun pid01All(pid: Int): List<IntArray> {
        val r = raw("01%02X".format(pid))
        return if (isError(r)) emptyList() else pid01Answers(r, pid)
    }

    /** Réponses « 41 [pid] … » d'une réponse brute, une par ligne (un calculateur par ligne, en-têtes masqués). */
    internal fun pid01Answers(r: String, pid: Int): List<IntArray> {
        val p = "%02X".format(pid)
        return r.lines().mapNotNull { line ->
            val tk = tokens(line)
            val i = tk.windowed(2).indexOfFirst { it[0] == "41" && it[1] == p }
            if (i >= 0) tk.drop(i + 2).map { it.toInt(16) }.toIntArray() else null
        }
    }

    /** Requête libre (PIDs spécifiques du modèle). Renvoie les octets suivant l'écho service+PID. */
    suspend fun query(request: String, header: String? = null): IntArray? {
        if (header != null) raw("ATSH$header")
        try {
            // Blocs constructeur KWP2000 : session par défaut (10 81) ouverte une fois par calculateur.
            if (header != null && (request.startsWith("21") || request.startsWith("1A")) && sessions.add(header)) raw("1081")
            val single01 = header == null && request.length == 4 && request.startsWith("01")
            val r = raw(request + if (single01) quick(request.substring(2).toInt(16)) else "")
            if (isError(r)) return null
            val req = request.chunked(2).map { it.uppercase() }
            val echo = listOf("%02X".format(req[0].toInt(16) + 0x40)) + req.drop(1)
            val tk = tokens(r)
            val i = tk.windowed(echo.size).indexOfFirst { it == echo }
            return if (i >= 0) tk.drop(i + echo.size).map { it.toInt(16) }.toIntArray() else null
        } finally {
            if (header != null) raw("ATSH7DF")
        }
    }

    /** PIDs du service 01 que le véhicule déclare supporter (union des calculateurs), ou null si injoignable. */
    suspend fun supportedPids(): Set<Int>? {
        val out = mutableSetOf<Int>()
        var base = 0
        while (base <= 0xC0) {
            val p = "%02X".format(base)
            val r = raw("01$p", 10000)
            if (isError(r)) return if (base == 0) null else out
            var got = false
            for (line in r.lines()) {
                val tk = tokens(line)
                val i = tk.windowed(2).indexOfFirst { it[0] == "41" && it[1] == p }
                if (i < 0 || tk.size < i + 6) continue
                got = true
                for (b in 0..3) {
                    val v = tk[i + 2 + b].toInt(16)
                    for (bit in 0..7) if (v and (0x80 shr bit) != 0) out += base + b * 8 + bit + 1
                }
            }
            if (!got) return if (base == 0) null else out
            if ((base + 0x20) !in out) break
            base += 0x20
        }
        return out
    }

    /**
     * Lit chaque requête une seule fois puis décode toutes les valeurs qui en dépendent.
     * Sans réponse rapide, les PIDs standard sont groupés dans une même requête (un seul délai d'attente), voir [pidGroups].
     * Un PID que la voiture ne donne pas ainsi deux fois d'affilée est ensuite demandé seul, sans refaire l'échec à chaque tour.
     */
    suspend fun readAll(all: List<com.cardeck.app.data.PidDef>): List<Pair<String, Double>> {
        val (bus, defs) = all.partition { it.can != null }
        val byReq = defs.groupBy { it.request to it.header }
        fun decode(group: List<com.cardeck.app.data.PidDef>, bytes: IntArray) =
            group.mapNotNull { p -> if (bytes.size < p.size) null else runCatching { p.decode(bytes) }.getOrNull()?.takeIf { !it.isNaN() }?.let { p.id to it } }
        val groupable = if (fast || !isCan) emptyList() else byReq.keys.filter { (req, hdr) ->
            hdr == null && req.length == 4 && req.startsWith("01") &&
                req.substring(2).toIntOrNull(16)?.let { it in PID_LEN && it % 0x20 != 0 && (groupMisses[it] ?: 0) < MAX_GROUP_MISSES } == true
        }
        val out = mutableListOf<Pair<String, Double>>()
        val keyOf = groupable.associateBy { it.first.substring(2).toInt(16) }
        for (pids in pidGroups(keyOf.keys.toList(), short = responders > 1)) {
            val got = multi01(pids)
            for (pid in pids) {
                val key = keyOf.getValue(pid)
                val grouped = got[pid]
                val bytes = grouped ?: query(key.first, null)
                // Compté seulement si la voiture répondait bien : une coupure passagère ne condamne pas les demandes groupées.
                if (grouped != null) groupMisses.remove(pid)
                else if (pids.size > 1 && (got.isNotEmpty() || bytes != null)) groupMisses.merge(pid, 1, Int::plus)
                out += decode(byReq.getValue(key), bytes ?: continue)
            }
        }
        for ((key, group) in byReq) {
            if (key in groupable) continue
            val bytes = query(key.first, key.second) ?: continue
            out += decode(group, bytes)
        }
        if (bus.isNotEmpty() && isCan) out += readBus(bus)
        return out
    }

    /**
     * Données diffusées en permanence sur le bus CAN : écoute (ATMA) avec filtre matériel, par petits groupes
     * d'identifiants voisins (sans filtre, le lien Bluetooth sature en 1 à 2 s).
     */
    private suspend fun readBus(defs: List<com.cardeck.app.data.PidDef>): List<Pair<String, Double>> {
        val byId = defs.groupBy { it.can!! }
        fun value(p: com.cardeck.app.data.PidDef, d: IntArray): Double? =
            if (d.size < p.size) null else runCatching { p.decode(d) }.getOrNull()?.takeIf { !it.isNaN() }
        val frames = monitor(busGroups(byId.keys).map { g -> g to g.maxOf { id -> byId.getValue(id).maxOf { it.window } } }) { ids, seen ->
            // Tout est reçu : inutile d'écouter jusqu'au bout (sauf pour un maximum, cherché sur toute la durée).
            ids.all { id -> byId.getValue(id).all { p -> !p.peak && seen[id].orEmpty().any { value(p, it) != null } } }
        }
        return defs.mapNotNull { p ->
            val seen = frames[p.can!!].orEmpty().mapNotNull { value(p, it) }
            (if (p.peak) seen.maxOrNull() else seen.lastOrNull())?.let { p.id to it }
        }
    }

    /**
     * Écoute du bus : pour chaque groupe (identifiants, durée en ms), filtre ATCF/ATCM puis ATMA, arrêt par un caractère.
     * L'adaptateur ne répond à aucune requête pendant l'écoute ; il est remis en mode requête à la fin.
     * [enough] : l'écoute d'un groupe s'arrête plus tôt si les trames déjà reçues suffisent.
     */
    suspend fun monitor(
        groups: List<Pair<List<Int>, Long>>, enough: ((List<Int>, Map<Int, List<IntArray>>) -> Boolean)? = null,
    ): Map<Int, List<IntArray>> {
        val out = HashMap<Int, MutableList<IntArray>>()
        if (groups.isEmpty()) return out
        raw("ATH1"); raw("ATCAF0"); raw("ATCRA")
        try {
            for ((ids, ms) in groups) {
                val m = busMask(ids)
                raw("ATCF%03X".format(ids[0] and m))
                raw("ATCM%03X".format(m))
                // Dernière ligne écartée tant que l'écoute dure : sa trame n'est peut-être pas arrivée en entier.
                val text = listen(ms, enough?.let { f -> { sb -> f(ids, busFrames(sb.substring(0, sb.lastIndexOf("\r") + 1), ids)) } })
                for ((id, list) in busFrames(text, ids)) out.getOrPut(id) { mutableListOf() } += list
            }
        } finally {
            // Même si l'écoute est annulée (explorateur arrêté, service coupé) : le boîtier doit revenir en mode requête.
            withContext(NonCancellable) { raw("ATCAF1"); raw("ATCRA"); raw("ATH0") }
        }
        return out
    }

    /** Trames des identifiants [ids] dans le texte d'une écoute. */
    private fun busFrames(text: String, ids: List<Int>): Map<Int, List<IntArray>> {
        val out = HashMap<Int, MutableList<IntArray>>()
        for (line in text.replace('\r', '\n').lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 2 || parts[0].length != 3) continue
            val id = parts[0].toIntOrNull(16) ?: continue
            if (id !in ids) continue
            val data = parts.drop(1).mapNotNull { if (it.length == 2) it.toIntOrNull(16) else null }
            if (data.isNotEmpty()) out.getOrPut(id) { mutableListOf() } += data.toIntArray()
        }
        return out
    }

    /** ATMA pendant [ms] au plus ([enough] : arrêt anticipé), puis un espace pour l'arrêter (jamais un retour chariot seul : il répète la commande). */
    private suspend fun listen(ms: Long, enough: ((StringBuilder) -> Boolean)? = null): String {
        if (!allowed("ATMA")) return ""
        ready("ATMA")
        val sb = StringBuilder()
        t.send("ATMA\r".toByteArray(Charsets.US_ASCII))
        try {
            withTimeoutOrNull(ms) {
                while (true) {
                    val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                    sb.append(String(chunk, Charsets.US_ASCII))
                    if (sb.length > MAX_LISTEN) break // écoute assez longue : la suite est ignorée
                    if (enough?.invoke(sb) == true) break
                }
            }
        } finally {
            // Arrêt de l'écoute même si l'appelant est annulé : sinon le boîtier resterait en écoute, en trames brutes.
            withContext(NonCancellable) { stopListening(sb) }
            pending = false
        }
        return sb.toString().replace(">", "")
    }

    /** Arrête une écoute du bus (un espace, jamais un retour chariot seul) et attend l'invite « > » ; [sb] reçoit la fin. */
    private suspend fun stopListening(sb: StringBuilder? = null, waitMs: Long = 3000) {
        t.send(" ".toByteArray(Charsets.US_ASCII))
        withTimeoutOrNull(waitMs) {
            while (true) {
                val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                if (sb != null && sb.length <= MAX_LISTEN) sb.append(String(chunk, Charsets.US_ASCII))
                if (chunk.any { it == '>'.code.toByte() }) break
            }
        }
    }

    /** Plusieurs PIDs du service 01 en une requête (ex. 010C0B040E0F33) ; réponse « 41 PID données PID données… ». */
    private suspend fun multi01(pids: List<Int>): Map<Int, IntArray> {
        if (pids.size == 1) return emptyMap()
        val r = raw("01" + pids.joinToString("") { "%02X".format(it) })
        if (isError(r)) return emptyMap()
        val out = HashMap<Int, IntArray>()
        for (m in udsMessages(r)) {
            if (m.isEmpty() || m[0] != 0x41) continue
            var i = 1
            while (i < m.size) {
                val pid = m[i]
                val len = PID_LEN[pid] ?: break
                if (pid !in pids || i + 1 + len > m.size) break
                // Deux calculateurs donnent la même valeur : la première réponse compte, comme pour une demande seule.
                out.putIfAbsent(pid, m.copyOfRange(i + 1, i + 1 + len))
                i += 1 + len
            }
        }
        return out
    }

    suspend fun rpm(): Double? = pid01(0x0C)?.takeIf { it.size >= 2 }?.let { (it[0] * 256 + it[1]) / 4.0 }

    suspend fun speed(): Int? = pid01(0x0D)?.firstOrNull()

    /** Tension mesurée par le boîtier sur la prise OBD (≈ tension batterie). */
    suspend fun voltage(): Double? = Regex("([0-9]+[.,][0-9]+)").find(raw("ATRV"))?.groupValues?.get(1)?.replace(',', '.')?.toDoubleOrNull()

    /** Numéro d'identification du véhicule (service 09, PID 02). */
    suspend fun vin(): String? {
        if (isCan && responders > 1) vinByEcu()?.let { return it }
        val r = raw("0902", 10000)
        if (isError(r)) return vinKwp()
        val tk = tokens(r)
        val out = StringBuilder()
        var i = 0
        while (i < tk.size) {
            if (i + 1 < tk.size && tk[i] == "49" && tk[i + 1] == "02") { i += 3; continue }
            val v = tk[i].toInt(16)
            if (v in 0x30..0x5A) out.append(v.toChar())
            i++
        }
        val vin = out.toString().filter { it.isLetterOrDigit() }
        return if (vin.length >= 17) vin.takeLast(17) else vinKwp()
    }

    /** VIN quand plusieurs calculateurs répondent : leurs trames arrivent mélangées, seuls les en-têtes permettent de les trier. */
    private suspend fun vinByEcu(): String? {
        raw("ATH1")
        val r = try { raw("0902", 10000) } finally { raw("ATH0") }
        if (isError(r)) return null
        return canMessages(r).sortedBy { it.first }.firstNotNullOfOrNull { (_, m) ->
            if (m.size < 20 || m[0] != 0x49 || m[1] != 0x02) null
            else m.drop(3).filter { it in 0x30..0x5A }.map { it.toChar() }.filter { it.isLetterOrDigit() }.joinToString("").takeIf { it.length >= 17 }?.takeLast(17)
        }
    }

    /** VIN par l'identification KWP2000 du moteur (1A 90), quand le service 09 ne le donne pas (Suzuki…). */
    private suspend fun vinKwp(): String? {
        if (!is11bit) return null
        val b = query("1A90", "7E0") ?: return null
        val vin = b.filter { it in 0x30..0x5A }.map { it.toChar() }.joinToString("").filter { it.isLetterOrDigit() }
        return if (vin.length >= 17) vin.take(17) else null
    }

    /**
     * Lecture des codes défaut OBD2. [mode] = « 03 » (mémorisés), « 07 » (en attente) ou « 0A » (permanents).
     * [tx] null : requête diffusée à tous les calculateurs (7DF) ; sinon adressée à ce calculateur, réponse attendue sur [rx].
     * Attente fixe et longue : le temps adaptatif couperait l'écoute après le premier calculateur et manquerait les plus lents.
     */
    suspend fun readDtcs(mode: String, tx: Int? = null, rx: Int? = null): Pair<List<FoundCode>, Set<String>> {
        val status = when (mode) { "07" -> DtcStatus.Pending; "0A" -> DtcStatus.Permanent; else -> DtcStatus.Stored }
        val resp = mode.toInt(16) + 0x40
        // Adressage direct : seulement en CAN 11 bits (adresses 7E0 / 7E8…).
        if ((tx != null || rx != null) && !is11bit) return emptyList<FoundCode>() to emptySet()
        if (is11bit) {
            raw(if (tx == null) "ATSH7DF" else "ATSH%03X".format(tx))
            raw(if (rx == null) "ATCRA" else "ATCRA%03X".format(rx))
        }
        if (isCan) raw("ATCAF1")
        raw("ATAT0"); raw("ATST96"); raw("ATH1")
        val r = try { raw(mode, 12000) } finally {
            raw("ATH0"); raw("ATST32"); raw("ATAT1")
            if (tx != null || rx != null) { raw("ATCRA"); raw("ATSH7DF") }
        }
        var messages = if (isCan) canMessages(r) else legacyMessages(r)
        if (messages.none { it.second.firstOrNull() == resp }) {
            // Boîtier qui n'affiche pas les en-têtes malgré ATH1 : réponses brutes, attribuées au calculateur interrogé (moteur par défaut).
            val who = rx?.let { "%03X".format(it) } ?: if (isCan) "7E8" else "10"
            messages = udsMessages(r).filter { it.firstOrNull() == resp }.map { who to it.toList() }
        }
        val codes = mutableListOf<FoundCode>()
        for ((hdr, payload) in messages) {
            if (payload.isEmpty() || payload[0] != resp) continue
            dtcPairs(payload, isCan).forEach { (x, y) -> codes += FoundCode(decodeDtc(x, y), status, ecuName(hdr)) }
        }
        note("$mode${tx?.let { " → %03X".format(it) } ?: " (diffusé)"} : ${codes.joinToString { "${it.code} (${it.ecu})" }.ifEmpty { "aucun code" }}")
        // Un même code peut venir de plusieurs calculateurs (ex. U0100 vu par la boîte et l'ABS) : chacun est gardé.
        return codes.distinctBy { it.code to it.ecu } to messages.filter { it.second.firstOrNull() == resp }.map { it.first }.toSet()
    }

    /**
     * Paires d'octets des codes d'une réponse 43 / 47 / 4A. En CAN, l'octet suivant le service donne le nombre de codes ;
     * certains calculateurs l'omettent (format des anciens protocoles) : les codes suivent alors directement le service.
     */
    private fun dtcPairs(payload: List<Int>, can: Boolean): List<Pair<Int, Int>> {
        val body = if (!can) payload.drop(1) else {
            val n = payload.getOrNull(1) ?: return emptyList()
            val rest = payload.drop(2)
            if (n * 2 <= rest.size) rest.take(n * 2) else payload.drop(1)
        }
        return body.chunked(2).filter { it.size == 2 && (it[0] != 0 || it[1] != 0) }.map { it[0] to it[1] }
    }

    /**
     * Balayage de toutes les adresses de diagnostic CAN 11 bits (700 à 7F7) : un calculateur est présent s'il répond,
     * même par un refus, à « 3E 00 » (présence testeur) ou à « 10 01 » (session par défaut). Lecture seule.
     * Jamais les adresses réservées 7F1 / 7F9 (ISO 26021), ni 7DF (diffusion), ni une adresse de réponse déjà trouvée.
     * Renvoie les couples (émission, réception) ; [progress] reçoit l'adresse en cours.
     */
    suspend fun findEcus(progress: (Int) -> Unit = {}): List<Pair<Int, Int>> {
        if (!is11bit) return emptyList()
        val found = mutableListOf<Pair<Int, Int>>()
        val skip = (setOf(0x7DF, 0x7F1, 0x7F9) + (0x7E8..0x7EF)).toMutableSet()
        raw("ATH1"); raw("ATCAF1"); raw("ATAT0"); raw("ATST19"); raw("ATCF700"); raw("ATCM700")
        try {
            for (tx in 0x700..0x7F7) {
                if (tx in skip) continue
                progress(tx)
                if (raw("ATSH%03X".format(tx)) == BLOCKED) continue
                val rx = answerFrom(raw("3E00", 3000)) ?: answerFrom(raw("1001", 3000)) ?: continue
                if (rx == tx) continue
                found += tx to rx
                skip += rx
            }
        } finally {
            raw("ATCRA"); raw("ATH0"); raw("ATST32"); raw("ATAT1"); raw("ATSH7DF")
            extraInit.forEach { raw(it) }
        }
        return found
    }

    /** Identifiant du calculateur ayant répondu (trame simple 7E… ou 7F…, en-têtes affichés), ou null. */
    private fun answerFrom(r: String): Int? {
        if (isError(r)) return null
        for (line in r.lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 3 || parts[0].length != 3) continue
            val id = parts[0].toIntOrNull(16) ?: continue
            val b = parts.drop(1).mapNotNull { it.toIntOrNull(16) }
            if (b.size >= 2 && b[0] in 1..7 && (b[1] == 0x7E || b[1] == 0x50 || b[1] == 0x7F)) return id
        }
        return null
    }

    /**
     * Dialogue avec un calculateur précis ([tx] → [rx], CAN 29 bits si [wide]), puis retour à l'état OBD de la voiture.
     * Calculateur dans l'autre format d'adresses que l'OBD (ex. 11 bits sur une voiture OBD en 29 bits) : protocole CAN
     * de même débit le temps du dialogue. Null hors CAN.
     */
    private suspend fun <T> addressed(tx: Int, rx: Int, wide: Boolean, block: suspend () -> T): T? {
        if (!isCan) return null
        val switched = wide != !is11bit
        if (switched) raw("ATSP" + canProtocol(wide))
        try {
            raw("ATH0"); raw("ATCAF1")
            if (wide) {
                raw("ATCP%02X".format((tx ushr 24) and 0x1F)); raw("ATSH%06X".format(tx and 0xFFFFFF)); raw("ATCRA%08X".format(rx))
            } else {
                raw("ATSH%03X".format(tx)); raw("ATCRA%03X".format(rx))
            }
            raw("ATST96")
            // Contrôle de flux envoyé au calculateur interrogé : par défaut le boîtier l'envoie à « réception − 8 », ce qui ne
            // convient pas aux calculateurs dont la réponse n'est pas à émission + 8 (réponses en plusieurs trames perdues).
            raw(if (wide) "ATFCSH%08X".format(tx) else "ATFCSH%03X".format(tx))
            raw(extraInit.firstOrNull { it.startsWith("ATFCSD") } ?: "ATFCSD300000"); raw("ATFCSM1")
            return block()
        } finally {
            raw("ATCRA"); raw("ATST32"); raw("ATFCSM0")
            if (switched) protocolNum.lastOrNull()?.let { raw("ATSP$it") }
            restoreObdHeader()
            extraInit.forEach { raw(it) }
        }
    }

    /** Réponse définitive (après d'éventuels « 7F xx 78 » d'attente) d'un calculateur interrogé directement. */
    private fun finalAnswer(r: String): IntArray? = if (isError(r)) null
        else udsMessages(r).lastOrNull { !(it.size >= 3 && it[0] == 0x7F && it[2] == 0x78) }?.takeIf { it.isNotEmpty() }

    /**
     * Codes défaut d'un calculateur précis, en lecture seule. Essaie l'UDS (19 02, masque FF puis 0D) puis le KWP2000
     * (18 00 FF 00 mémorisés, 18 02 FF 00 tous) ; si rien ne répond positivement, ouvre la session de diagnostic par défaut
     * (10 81 KWP, 10 01 UDS) et recommence. Null si le calculateur ne répond à aucune de ces demandes.
     * Seuls les codes présents ou mémorisés sont gardés (octet d'état non nul sur les bits de défaut).
     */
    suspend fun ecuDtcs(tx: Int, rx: Int, ecu: String, wide: Boolean = false): List<FoundCode>? = addressed(tx, rx, wide) {
        fun final(r: String, service: Int): IntArray? = finalAnswer(r)?.takeIf { it[0] == service + 0x40 }
        suspend fun attempt(): List<FoundCode>? {
            for (req in listOf("1902FF", "19020D")) {
                final(raw(req, 10000), 0x19)?.let { m ->
                    return m.drop(3).chunked(4).filter { it.size == 4 && (it[3] and 0x8F) != 0 }.map { (a, b, _, st) ->
                        FoundCode(decodeDtc(a, b), if (st and 0x08 == 0 && st and 0x04 != 0) DtcStatus.Pending else DtcStatus.Stored, ecu)
                    }
                }
            }
            for (req in listOf("1800FF00", "1802FF00")) {
                final(raw(req, 10000), 0x18)?.let { m ->
                    // KWP2000 : 58 nombre [code (2 octets) + état]… ; bits 6-5 de l'état = mémorisation (01 = en attente).
                    return m.drop(2).chunked(3).filter { it.size == 3 && (it[0] != 0 || it[1] != 0) && (it[2] and 0xE1) != 0 }.map { (a, b, st) ->
                        FoundCode(decodeDtc(a, b), if (st and 0x60 == 0x20) DtcStatus.Pending else DtcStatus.Stored, ecu)
                    }
                }
            }
            return null
        }
        val codes = attempt() ?: run {
            raw("1081"); raw("1001")
            attempt()
        }
        note("Calculateur ${if (wide) "%08X".format(tx) else "%03X".format(tx)} : " + (codes?.joinToString { it.code }?.ifEmpty { "aucun code" } ?: "pas de réponse aux demandes de codes"))
        codes
    }

    /**
     * Efface les codes défaut d'un calculateur précis : UDS « 14 FF FF FF » (tous les groupes), sinon KWP2000 « 14 FF 00 ».
     * Seul service d'écriture autorisé, et seulement pendant cet appel (voir [clearing]).
     */
    suspend fun clearEcu(tx: Int, rx: Int, wide: Boolean = false): ClearOutcome = clearing {
        addressed(tx, rx, wide) {
            var refused: Int? = null
            for (req in listOf("14FFFFFF", "14FF00")) {
                val m = finalAnswer(raw(req, 12000)) ?: continue
                if (m[0] == 0x54) {
                    note("Effacement %s : fait".format(if (wide) "%08X".format(tx) else "%03X".format(tx)))
                    return@addressed ClearOutcome(ClearResult.Cleared)
                }
                // Format refusé (service ou longueur inconnus) : on essaie l'autre ; tout autre refus est définitif.
                val nrc = if (m[0] == 0x7F && m.size >= 3) m[2] else null
                refused = nrc
                if (nrc != 0x11 && nrc != 0x12 && nrc != 0x13) break
            }
            note("Effacement %s : %s".format(if (wide) "%08X".format(tx) else "%03X".format(tx), refused?.let { "refusé (%02X)".format(it) } ?: "pas de réponse"))
            if (refused != null) ClearOutcome(ClearResult.Refused, refused) else ClearOutcome(ClearResult.NoAnswer)
        } ?: ClearOutcome(ClearResult.NoAnswer)
    }

    /** Pendant un effacement demandé, la liste blanche de la lecture seule accepte aussi les services 04 et 14. */
    private var clearingNow = false

    private suspend fun <T> clearing(block: suspend () -> T): T {
        clearingNow = true
        try { return block() } finally { clearingNow = false }
    }

    /** Protocole CAN au même débit que celui de la voiture : 6 / 7 (500 kb/s) ou 8 / 9 (250 kb/s), en 11 ou 29 bits. */
    private fun canProtocol(wide: Boolean): String {
        val slow = protocolNum.lastOrNull().let { it == '8' || it == '9' }
        return if (slow) (if (wide) "9" else "8") else (if (wide) "7" else "6")
    }

    /** En-tête de diffusion OBD de la voiture : 7DF en 11 bits, 18 DB 33 F1 en 29 bits. */
    private suspend fun restoreObdHeader() {
        if (is11bit) raw("ATSH7DF") else { raw("ATCP18"); raw("ATSHDB33F1") }
    }

    /** Réponse au terminal : texte intégral du boîtier, et true si l'attente a été interrompue au bout du délai. */
    class TerminalReply(val text: String, val interrupted: Boolean)

    /**
     * Envoie [cmd] et renvoie tout ce que le boîtier écrit jusqu'à son invite « > », sans rien filtrer. Au bout de
     * [timeoutMs] (ou de [maxChars] caractères, ou dès que [until] accepte le texte reçu), l'échange est interrompu par un
     * espace ; si l'invite ne revient toujours pas, la liaison est considérée comme perdue : jamais deux commandes à la fois.
     */
    suspend fun terminal(cmd: String, timeoutMs: Long, maxChars: Int = 20_000, until: (CharSequence) -> Boolean = { false }): TerminalReply {
        if (!allowed(cmd)) return TerminalReply(BLOCKED, false)
        ready(cmd)
        val sb = StringBuilder()
        t.send((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val done = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                sb.append(String(chunk, Charsets.US_ASCII))
                if ('>' in sb) return@withTimeoutOrNull true
                if (sb.length > maxChars || until(sb)) break
            }
            false
        } ?: false
        if (!done) {
            stopListening(sb, PROMPT_MS)
            if ('>' !in sb) throw IOException("Le boîtier ne répond pas ($cmd)")
        }
        pending = false
        val text = sb.substring(0, sb.indexOf(">")).replace('\u0000', ' ').replace('\r', '\n').lines().map { it.trimEnd() }.filter { it.isNotEmpty() }.joinToString("\n")
        confirm(cmd, text)
        return TerminalReply(text, !done)
    }

    /** Formatage CAN coupé (ATCAF0) : la lecture seule bloque alors toute demande. */
    val unformatted: Boolean get() = rawFrames

    /** Réponse brute découpée en messages (nom du calculateur, vide si les en-têtes sont masqués → octets, service compris). */
    internal fun messages(r: String): List<Pair<String, List<Int>>> {
        // Ligne par ligne : un « STOPPED » après des trames valides ne doit pas les faire ignorer.
        val good = r.lines().filterNot { it.contains("ERROR", ignoreCase = true) }.joinToString("\n")
        val withHeaders = if (isCan) canMessages(good) else legacyMessages(good)
        return withHeaders.map { ecuName(it.first) to it.second }.ifEmpty { udsMessages(good).map { "" to it.toList() } }
    }

    /** Réassemblage ISO-TP des réponses CAN (en-têtes affichés via ATH1), regroupées par calculateur. */
    private fun canMessages(r: String): List<Pair<String, List<Int>>> {
        val single = LinkedHashMap<String, List<Int>>()
        val multi = LinkedHashMap<String, MutableList<Int>>()
        val expected = HashMap<String, Int>()
        for (line in r.lines()) {
            val parts = line.trim().split(Regex("\\s+"))
            if (parts.size < 2) continue
            val (hdr, rest) = when {
                parts[0].length == 3 -> parts[0] to parts.drop(1)
                parts.size > 5 && parts.take(4).all { it.length == 2 } && (protocolNum.endsWith("7") || protocolNum.endsWith("9")) -> parts.take(4).joinToString("") to parts.drop(4)
                else -> continue
            }
            val b = rest.mapNotNull { it.toIntOrNull(16) }
            if (b.isEmpty()) continue
            when (b[0] shr 4) {
                0 -> single[hdr] = b.drop(1).take(b[0] and 0x0F)
                1 -> if (b.size >= 2) { expected[hdr] = ((b[0] and 0x0F) shl 8) + b[1]; multi[hdr] = b.drop(2).toMutableList() }
                2 -> multi[hdr]?.addAll(b.drop(1))
            }
        }
        return single.map { it.key to it.value } + multi.map { (h, v) -> h to v.take(expected[h] ?: v.size) }
    }

    /** Protocoles non CAN : en-tête de 3 octets, puis service + 3 codes par trame. */
    private fun legacyMessages(r: String): List<Pair<String, List<Int>>> = r.lines().mapNotNull { line ->
        val b = tokens(line).map { it.toInt(16) }
        if (b.size < 5) null else "%02X".format(b[2]) to b.drop(3).dropLast(1)
    }

    /** Nom d'un calculateur d'après l'en-tête de sa réponse (CAN 11 / 29 bits, ou adresse source K-Line / J1850). */
    private fun ecuName(hdr: String): String {
        val h = hdr.uppercase()
        ecuNames[h]?.let { return it }
        return when {
            h.length == 3 -> h.toIntOrNull(16)?.let { ecuLabel(null, it) } ?: "Calculateur $h"
            h == "18DAF110" -> "Moteur"
            h == "18DAF118" -> "Boîte de vitesses"
            h == "10" -> "Moteur"
            h == "18" -> "Boîte de vitesses"
            else -> "Calculateur $h"
        }
    }

    private fun decodeDtc(a: Int, b: Int): String {
        val letter = "PCBU"[a shr 6]
        return "$letter${(a shr 4) and 3}${"%X".format(a and 0x0F)}${"%02X".format(b)}"
    }

    /** Données figées (service 02, trame 0) : code ayant déclenché la capture + valeurs principales. */
    suspend fun freezeFrame(): Pair<String, List<String>>? {
        val dtc = mode02(0x02)?.takeIf { it.size >= 2 && (it[0] != 0 || it[1] != 0) } ?: return null
        val code = decodeDtc(dtc[0], dtc[1])
        val rpm = mode02(0x0C)?.takeIf { it.size >= 2 }?.let { fr(((it[0] * 256 + it[1]) / 4.0)) + " tr/min" } ?: "—"
        val speed = mode02(0x0D)?.firstOrNull()?.let { "$it km/h" } ?: "—"
        val temp = mode02(0x05)?.firstOrNull()?.let { "${it - 40} °C" } ?: "—"
        val load = mode02(0x04)?.firstOrNull()?.let { fr(it * 100 / 255.0) + " %" } ?: "—"
        return code to listOf(rpm, speed, temp, load)
    }

    private suspend fun mode02(pid: Int): IntArray? {
        val p = "%02X".format(pid)
        val r = raw("02${p}00")
        if (isError(r)) return null
        val tk = tokens(r)
        val i = tk.windowed(2).indexOfFirst { it[0] == "42" && it[1] == p }
        return if (i >= 0) tk.drop(i + 3).map { it.toInt(16) }.toIntArray() else null
    }

    /** Effacement des codes défaut OBD et du voyant moteur (service 04, diffusé). */
    suspend fun clearDtcs(): Boolean = clearing {
        // Protocole encore inconnu : l'en-tête 7DF (CAN 11 bits) posé sur une ligne K ou un CAN 29 bits ferait échouer
        // l'effacement et toutes les lectures suivantes. Aucune réponse à 0100 : contact coupé, rien n'est envoyé.
        if (protocolNum.isBlank() && !probe()) return@clearing false
        if (isCan) restoreObdHeader()
        tokens(raw("04", 12000)).contains("44").also { note("Effacement OBD (04) : " + if (it) "fait" else "refusé ou pas de réponse") }
    }

    // ---------------------------------------------------------------- Réponses longues

    /**
     * Découpe une réponse (en-têtes masqués) en messages : trames simples ou messages multi-trames
     * affichés par l'ELM327 sous la forme « 00E » puis « 0: … », « 1: … ».
     */
    internal fun udsMessages(r: String): List<IntArray> {
        val out = mutableListOf<IntArray>()
        var multi: MutableList<Int>? = null
        var len = 0
        fun flush() { multi?.let { out += it.take(len).toIntArray() }; multi = null }
        for (line in r.lines().map { it.trim() }) {
            when {
                Regex("^[0-9A-Fa-f]{3}$").matches(line) -> { flush(); len = line.toInt(16); multi = mutableListOf() }
                Regex("^[0-9A-Fa-f]:.*").matches(line) && multi != null -> multi!!.addAll(tokens(line.substringAfter(':')).map { it.toInt(16) })
                else -> { flush(); tokens(line).map { it.toInt(16) }.takeIf { it.isNotEmpty() }?.let { out += it.toIntArray() } }
            }
        }
        flush()
        return out
    }

    /** Formatage CAN automatique coupé (ATCAF0) : les demandes sont envoyées comme trames brutes. */
    private var rawFrames = false

    /** Adresse étendue CAN réglée (AT CEA hh, adressage BMW), placée par le boîtier devant chaque trame ; null si coupée. */
    private var extAddress: Int? = null

    /** Liste blanche : commandes du boîtier sans effet durable ; en lecture seule, services de lecture uniquement. */
    private fun allowed(cmd: String): Boolean {
        val c = cmd.uppercase().replace(" ", "")
        if (c.startsWith("AT")) {
            val a = c.substring(2)
            if (listOf("PP", "WM", "SW", "BRD").any { a.startsWith(it) }) return false
            // Adresses réservées (ISO 26021) : jamais interrogées.
            if (Regex("^(SH|FCSH)0*7F1$").matches(a) || Regex("^CRA0*7F9$").matches(a)) return false
            // Données de contrôle de flux envoyées seules par le boîtier : en lecture seule, uniquement un vrai contrôle de flux
            // (30 …), sinon le boîtier enverrait de lui-même n'importe quelle trame (ex. 02 10 03) à chaque réponse longue.
            // En adressage étendu (AT CEA, BMW), le contrôle de flux commence par l'adresse du calculateur : « 12 30 … ».
            if (readOnly && a.startsWith("FCSD")) {
                val d = a.removePrefix("FCSD")
                if (!d.startsWith("30") && !(extAddress != null && d.startsWith("%02X30".format(extAddress)))) return false
            }
            // Passage en trames brutes compté avant l'envoi ; le retour au formatage seulement une fois confirmé ([confirm]).
            when {
                a == "CAF0" -> rawFrames = true
                a == "Z" || a == "D" || a == "WS" -> extAddress = null
                a == "CEA" -> extAddress = null
                a.startsWith("CEA") -> extAddress = a.removePrefix("CEA").toIntOrNull(16)
            }
            return true
        }
        if (!readOnly) return true
        // Formatage CAN coupé (ATCAF0) : le premier octet envoyé est l'octet de protocole ISO-TP, pas le service ;
        // la liste blanche ne pourrait plus juger la demande. En lecture seule, aucune demande dans ce mode.
        if (rawFrames) return false
        return when (val svc = c.take(2)) {
            "10" -> c.startsWith("1001") || c.startsWith("1081")
            // Effacement des codes défaut : seulement pendant un effacement demandé par l'utilisateur.
            "04", "14" -> clearingNow
            else -> svc in READ_SERVICES
        }
    }

    companion object {
        /**
         * Nom d'un calculateur CAN 11 bits, identique qu'il réponde à une demande diffusée ou adressée : moteur (7E0 / 7E8),
         * boîte (7E1 / 7E9), sinon « Calculateur » suivi de son adresse d'émission ([tx], ou réception − 8 pour 7E9 à 7EF).
         */
        fun ecuLabel(tx: Int?, rx: Int): String = when {
            rx == 0x7E8 || tx == 0x7E0 -> "Moteur"
            rx == 0x7E9 || tx == 0x7E1 -> "Boîte de vitesses"
            tx != null -> "Calculateur %03X".format(tx)
            rx in 0x7EA..0x7EF -> "Calculateur %03X".format(rx - 8)
            else -> "Calculateur %03X".format(rx)
        }

        /** Masque ATCM qui laisse passer tous les identifiants de [ids] (et quelques voisins). */
        fun busMask(ids: List<Int>): Int = 0x7FF and ids.fold(0) { acc, i -> acc or (i xor ids[0]) }.inv()

        /** Regroupe des identifiants voisins : au plus 2 bits libres dans le masque, soit 4 trames possibles par écoute. */
        fun busGroups(ids: Collection<Int>): List<List<Int>> {
            val groups = mutableListOf<MutableList<Int>>()
            for (id in ids.sorted()) {
                val g = groups.firstOrNull { Integer.bitCount(0x7FF and busMask(it + id).inv()) <= 2 }
                if (g != null) g += id else groups += mutableListOf(id)
            }
            return groups
        }

        /** CAN 11 bits à 500 kb/s : presque toutes les voitures depuis 2008. */
        const val DEFAULT_PROTOCOL = "6"

        /** Commandes AT qui ne règlent rien : elles lisent (tension, protocole, version) ou écoutent. */
        private val QUERIES = setOf("ATRV", "ATDP", "ATDPN", "ATI", "ATMA")

        /** Recherche automatique du protocole par le boîtier. */
        private const val AUTO = "0"

        /** Ligne K (ISO 9141-2, KWP2000) : le bus doit d'abord être réveillé, ce qui prend plusieurs secondes. */
        private val SLOW_PROTOCOLS = setOf("3", "4", "5")

        /** Numéro de protocole donné par ATDPN, « A » devant s'il vient de la recherche automatique. */
        private val PROTOCOL = Regex("A?[1-9A-C]")

        /** Attente de la réponse à 0100 : protocole précis (CAN, J1850), ligne K, puis recherche automatique parmi tous. */
        internal const val QUICK_MS = 3_000L
        internal const val SLOW_MS = 10_000L
        internal const val SEARCH_MS = 30_000L

        /** Attente de l'invite « > » après l'interruption d'un échange. */
        private const val PROMPT_MS = 5_000L

        private const val MAX_GROUP_MISSES = 2

        /**
         * PIDs du service 01 réunis dans une même demande, 6 au plus. [short] (plusieurs calculateurs répondent) : chaque
         * réponse doit tenir dans une seule trame, soit 6 octets de PIDs et de données. Au-delà, les trames des calculateurs
         * arrivent mélangées et, en-têtes masqués, rien ne dit à qui appartient chaque suite : les valeurs seraient fausses.
         */
        internal fun pidGroups(pids: List<Int>, short: Boolean): List<List<Int>> {
            if (!short) return pids.chunked(6)
            fun size(p: Int) = 1 + (PID_LEN[p] ?: 6)
            val groups = mutableListOf<MutableList<Int>>()
            for (p in pids.sortedByDescending { size(it) }) {
                val g = groups.firstOrNull { it.sumOf { q -> size(q) } + size(p) <= 6 }
                if (g != null) g += p else groups += mutableListOf(p)
            }
            return groups
        }

        /** Réponse à une commande refusée par la liste blanche (jamais envoyée). */
        const val BLOCKED = "BLOCKED"

        /** Taille maximale d'une réponse à une commande (les plus longues, blocs constructeur ou balayages, font quelques Ko). */
        internal const val MAX_ANSWER = 512 * 1024

        /** Taille maximale gardée d'une écoute du bus (ATMA). */
        internal const val MAX_LISTEN = 4 * 1024 * 1024

        private val READ_SERVICES = setOf("01", "02", "03", "05", "06", "07", "09", "0A", "12", "13", "17", "18", "1A", "21", "19", "22", "23", "24", "3E")

        /** Nombre d'octets de données des PIDs du service 01 (SAE J1979), pour découper les réponses groupées. */
        val PID_LEN: Map<Int, Int> = buildMap {
            val four = listOf(0x00, 0x01, 0x20, 0x40, 0x4F, 0x50) + (0x24..0x2B) + (0x34..0x3B)
            val two = listOf(0x02, 0x03, 0x0C, 0x10, 0x1F, 0x21, 0x22, 0x23, 0x31, 0x32, 0x42, 0x43, 0x44, 0x4D, 0x4E, 0x53, 0x54, 0x59, 0x5D, 0x5E) +
                (0x14..0x1B) + (0x3C..0x3F) + (0x55..0x58)
            for (p in 0x00..0x5F) put(p, 1)
            four.forEach { put(it, 4) }
            two.forEach { put(it, 2) }
        }
    }

}
