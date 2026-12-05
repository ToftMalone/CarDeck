package com.cardeck.app.obd

import com.cardeck.app.data.DtcStatus
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.fr
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlinx.coroutines.delay

enum class ClearResult { Cleared, Refused, NoAnswer }

/** Issue de l'effacement d'un calculateur ; [nrc] = code de refus éventuel (0x22 : conditions non remplies…). */
data class ClearOutcome(val result: ClearResult, val nrc: Int? = null)

/** Refus ou absence de réponse d'un calculateur en UDS (la liaison avec le boîtier reste valide). */
class UdsError(message: String) : Exception(message)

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

    /** Lecture seule (modèle qui l'exige) : seuls les services de la liste blanche partent vers la voiture. */
    var readOnly = false

    /**
     * Réponse rapide : un « 1 » ajouté aux requêtes OBD dont la réponse tient dans une trame évite d'attendre
     * la fin du délai (~200 ms) prévu pour d'autres calculateurs. Activé seulement si le boîtier l'accepte.
     */
    var fast = false
        private set

    /** Protocole imposé par le modèle de véhicule (null = recherche automatique). */
    private var forcedProtocol: String? = null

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

    /** Envoie une commande et renvoie la réponse nettoyée (lignes non vides, sans écho ni « SEARCHING… »). */
    suspend fun raw(cmd: String, timeoutMs: Long = 8000, keepInit: Boolean = false): String {
        if (!allowed(cmd)) { trace?.append("> ")?.append(cmd)?.append("\nBLOQUÉ (lecture seule)\n"); return BLOCKED }
        while (t.incoming.tryReceive().isSuccess) { /* purge */ }
        buf.clear()
        t.send((cmd + "\r").toByteArray(Charsets.US_ASCII))
        val done = withTimeoutOrNull(timeoutMs) {
            while (true) {
                val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                buf.append(String(chunk, Charsets.US_ASCII))
                if (chunk.any { it == '>'.code.toByte() }) break
                // Un vrai boîtier répond en quelques kilo-octets : un flot sans fin (faux boîtier, Wi-Fi pirate) saturerait la mémoire.
                if (buf.length > MAX_ANSWER) throw IOException("Réponse du boîtier anormalement longue : liaison coupée")
            }
        }
        if (done == null) {
            trace?.append("> ")?.append(cmd)?.append("\n(pas de réponse du boîtier)\n")
            throw IOException("Le boîtier ne répond pas ($cmd)")
        }
        val text = buf.substring(0, buf.indexOf(">"))
        trace?.takeIf { it.length < 2_000_000 }?.append("> ")?.append(cmd)?.append('\n')
            ?.append(text.replace('\r', '\n').lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n").ifEmpty { "(vide)" })?.append('\n')
        return text.replace('\r', '\n').lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.equals(cmd, ignoreCase = true) && !it.startsWith("SEARCHING") && (keepInit || !it.startsWith("BUS INIT")) }
            .joinToString("\n")
    }

    fun isError(r: String): Boolean {
        val u = r.uppercase()
        return r.isBlank() || listOf(BLOCKED, "NO DATA", "UNABLE", "ERROR", "STOPPED", "?", "BUFFER FULL", "BUS BUSY", "NOT CONNECTED").any { u.contains(it) }
    }

    /** [protocol] : protocole connu du modèle (ex. « 6 » = CAN 11 bits 500 kb/s), sinon recherche automatique. */
    suspend fun init(protocol: String? = null, extra: List<String> = emptyList()) {
        val z = raw("ATZ", 6000)
        version = z.lines().lastOrNull { it.contains("ELM", true) || it.contains("v", true) }?.trim() ?: "ELM327"
        forcedProtocol = protocol
        // Requêtes OBD en adressage fonctionnel (7DF) : certains moteurs refusent le service 01 adressé directement.
        raw("ATE0"); raw("ATL0"); raw("ATS1"); raw("ATH0"); raw("ATAT1"); raw("ATST32"); raw("ATSP${protocol ?: "0"}")
        extraInit = extra
        extra.forEach { raw(it) }
        sessions.clear()
    }

    /** Remet le boîtier dans un état connu (ATZ puis réglages du modèle) et interroge le véhicule. */
    suspend fun reset(): Boolean {
        init(forcedProtocol, extraInit)
        return probe()
    }

    /** Interroge le véhicule (0100). Renvoie true si au moins un calculateur répond (contact mis). */
    suspend fun probe(): Boolean {
        var r = raw("0100", 15000)
        var ok = !isError(r) && tokens(r).windowed(2).any { it[0] == "41" && it[1] == "00" }
        if (!ok && forcedProtocol != null && !r.contains(BLOCKED)) {
            // Protocole du modèle refusé (boîtier ou véhicule différent) : retour à la recherche automatique.
            forcedProtocol = null
            raw("ATSP0")
            r = raw("0100", 15000)
            ok = !isError(r) && tokens(r).windowed(2).any { it[0] == "41" && it[1] == "00" }
        }
        if (ok) {
            protocolNum = raw("ATDPN").trim().uppercase()
            protocolName = raw("ATDP").trim()
            // Réponse rapide, testée une fois : en CAN, la réponse à 0100 tient dans une trame.
            fast = false
            if (isCan) {
                val f = raw("01001", 3000)
                fast = !isError(f) && tokens(f).windowed(2).any { it[0] == "41" && it[1] == "00" }
            }
        }
        return ok
    }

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
     * Sans réponse rapide, les PIDs standard sont groupés par 6 dans une même requête (un seul délai d'attente).
     */
    suspend fun readAll(all: List<com.cardeck.app.data.PidDef>): List<Pair<String, Double>> {
        val (bus, defs) = all.partition { it.can != null }
        val byReq = defs.groupBy { it.request to it.header }
        fun decode(group: List<com.cardeck.app.data.PidDef>, bytes: IntArray) =
            group.mapNotNull { p -> if (bytes.size < p.size) null else runCatching { p.decode(bytes) }.getOrNull()?.takeIf { !it.isNaN() }?.let { p.id to it } }
        val groupable = if (fast || !isCan) emptyList() else byReq.keys.filter { (req, hdr) ->
            hdr == null && req.length == 4 && req.startsWith("01") && req.substring(2).toIntOrNull(16)?.let { it in PID_LEN && it % 0x20 != 0 } == true
        }
        val out = mutableListOf<Pair<String, Double>>()
        for (chunk in groupable.chunked(6)) {
            val pids = chunk.map { it.first.substring(2).toInt(16) }
            val got = multi01(pids)
            for (key in chunk) {
                val bytes = got[key.first.substring(2).toInt(16)] ?: query(key.first, null) ?: continue
                out += decode(byReq.getValue(key), bytes)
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
        val frames = monitor(busGroups(byId.keys).map { g -> g to g.maxOf { id -> byId.getValue(id).maxOf { it.window } } })
        return defs.mapNotNull { p ->
            val seen = frames[p.can!!].orEmpty().filter { it.size >= p.size }
            if (seen.isEmpty()) return@mapNotNull null
            val v = if (p.peak) seen.mapNotNull { runCatching { p.decode(it) }.getOrNull() }.maxOrNull()
            else runCatching { p.decode(seen.last()) }.getOrNull()
            v?.takeIf { !it.isNaN() }?.let { p.id to it }
        }
    }

    /**
     * Écoute du bus : pour chaque groupe (identifiants, durée en ms), filtre ATCF/ATCM puis ATMA, arrêt par un caractère.
     * L'adaptateur ne répond à aucune requête pendant l'écoute ; il est remis en mode requête à la fin.
     */
    suspend fun monitor(groups: List<Pair<List<Int>, Long>>): Map<Int, List<IntArray>> {
        val out = HashMap<Int, MutableList<IntArray>>()
        if (groups.isEmpty()) return out
        raw("ATH1"); raw("ATCAF0"); raw("ATCRA")
        try {
            for ((ids, ms) in groups) {
                val m = busMask(ids)
                raw("ATCF%03X".format(ids[0] and m))
                raw("ATCM%03X".format(m))
                val text = listen(ms)
                for (line in text.replace('\r', '\n').lines()) {
                    val parts = line.trim().split(Regex("\\s+"))
                    if (parts.size < 2 || parts[0].length != 3) continue
                    val id = parts[0].toIntOrNull(16) ?: continue
                    if (id !in ids) continue
                    val data = parts.drop(1).mapNotNull { if (it.length == 2) it.toIntOrNull(16) else null }
                    if (data.isNotEmpty()) out.getOrPut(id) { mutableListOf() } += data.toIntArray()
                }
            }
        } finally {
            raw("ATCAF1"); raw("ATCRA"); raw("ATH0")
        }
        return out
    }

    /** ATMA pendant [ms], puis un espace pour l'arrêter (jamais un retour chariot seul : il répète la commande). */
    private suspend fun listen(ms: Long): String {
        if (!allowed("ATMA")) return ""
        while (t.incoming.tryReceive().isSuccess) { /* purge */ }
        val sb = StringBuilder()
        t.send("ATMA\r".toByteArray(Charsets.US_ASCII))
        withTimeoutOrNull(ms) {
            while (true) {
                val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                sb.append(String(chunk, Charsets.US_ASCII))
                if (sb.length > MAX_LISTEN) break // écoute assez longue : la suite est ignorée
            }
        }
        t.send(" ".toByteArray(Charsets.US_ASCII))
        withTimeoutOrNull(3000) {
            while (true) {
                val chunk = t.incoming.receiveCatching().getOrNull() ?: throw IOException("Connexion au boîtier perdue")
                if (sb.length <= MAX_LISTEN) sb.append(String(chunk, Charsets.US_ASCII))
                if (chunk.any { it == '>'.code.toByte() }) break
            }
        }
        return sb.toString().replace(">", "")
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
                out[pid] = m.copyOfRange(i + 1, i + 1 + len)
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
     * Codes défaut d'un calculateur précis, en lecture seule. Essaie l'UDS (19 02, masque FF puis 0D) puis le KWP2000
     * (18 00 FF 00 mémorisés, 18 02 FF 00 tous) ; si rien ne répond positivement, ouvre la session de diagnostic par défaut
     * (10 81 KWP, 10 01 UDS) et recommence. Null si le calculateur ne répond à aucune de ces demandes.
     * Seuls les codes présents ou mémorisés sont gardés (octet d'état non nul sur les bits de défaut).
     */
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

    /** Pendant un effacement demandé, la liste blanche des modèles en lecture seule accepte aussi les services 04 et 14. */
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
        if (isCan) restoreObdHeader()
        tokens(raw("04", 12000)).contains("44").also { note("Effacement OBD (04) : " + if (it) "fait" else "refusé ou pas de réponse") }
    }

    // ---------------------------------------------------------------- UDS (codage)

    private fun hex(b: IntArray) = b.joinToString("") { "%02X".format(it) }

    /** Ouvre un dialogue avec un calculateur précis (en-tête d'émission + filtre de réception). */
    suspend fun udsOpen(tx: String, rx: String?) {
        raw("ATSH$tx")
        if (rx != null) raw("ATCRA$rx")
        raw("ATSTFF")
    }

    /** Revient au dialogue OBD2 standard. */
    suspend fun udsClose() {
        raw("ATCRA")
        raw("ATSH7DF")
        raw("ATST32")
        raw("ATCAF1")
    }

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

    /** Analyse la réponse à un service UDS : renvoie la réponse positive ou lève [UdsError]. */
    private fun udsAnswer(service: Int, messages: List<IntArray>): IntArray {
        val final = messages.lastOrNull { !(it.size >= 3 && it[0] == 0x7F && it[2] == 0x78) }
            ?: throw UdsError("Le module n'a pas donné de réponse définitive")
        if (final[0] == 0x7F) throw UdsError("Refus du module : " + com.cardeck.app.data.nrcLabel(final.getOrElse(2) { 0 }))
        if (final[0] != service + 0x40) throw UdsError("Réponse inattendue du module")
        return final
    }

    /** Envoie une requête UDS tenant dans une trame (≤ 7 octets). */
    suspend fun uds(request: IntArray): IntArray {
        val r = raw(hex(request), 6000)
        if (isError(r)) throw UdsError("Le module ne répond pas")
        return udsAnswer(request[0], udsMessages(r))
    }

    /** Passe le calculateur en session étendue (nécessaire pour l'écriture). */
    suspend fun extendedSession() { uds(intArrayOf(0x10, 0x03)) }

    /** Retour en session par défaut (erreurs ignorées). */
    suspend fun defaultSession() { runCatching { uds(intArrayOf(0x10, 0x01)) } }

    /** SecurityAccess : demande la graine du [level] puis envoie la clé calculée par [keyFn]. */
    suspend fun securityAccess(level: Int, keyFn: ((Int, IntArray) -> IntArray)?) {
        val seed = uds(intArrayOf(0x27, level)).drop(2).toIntArray()
        if (seed.all { it == 0 }) return // déjà déverrouillé
        val fn = keyFn ?: throw UdsError("Ce module exige un accès sécurisé dont l'algorithme n'est pas encore intégré")
        uds(intArrayOf(0x27, level + 1) + fn(level, seed))
    }

    /** ReadDataByIdentifier (0x22) : données du DID. */
    suspend fun readDid(did: Int): IntArray {
        val a = uds(intArrayOf(0x22, did shr 8, did and 0xFF))
        if (a.size < 3 || a[1] != did shr 8 || a[2] != did and 0xFF) throw UdsError("Réponse inattendue du module")
        return a.drop(3).toIntArray()
    }

    /**
     * WriteDataByIdentifier (0x2E). Au-delà de 4 octets de données, l'envoi est découpé
     * manuellement en trames ISO-TP (première trame, contrôle de flux, trames consécutives).
     */
    suspend fun writeDid(did: Int, data: IntArray) {
        val payload = intArrayOf(0x2E, did shr 8, did and 0xFF) + data
        if (payload.size <= 7) { uds(payload); return }
        if (payload.size > 0xFFF) throw UdsError("Bloc de données trop long")
        raw("ATCAF0")
        try {
            val first = intArrayOf(0x10 or (payload.size shr 8), payload.size and 0xFF) + payload.copyOfRange(0, 6)
            val fc = rawFrames(raw(hex(first), 3000))
            var flow = flowControl(fc) ?: throw UdsError("Le module refuse l'écriture longue")
            // Entre deux trames consécutives, le calculateur n'attend pas plus d'1 s (N_Cr) : le boîtier ne doit donc pas
            // patienter ~1 s après chacune (ATSTFF). Attente courte (200 ms) sauf pour la dernière, qui reçoit la réponse.
            raw("ATST32")
            var seq = 1
            var i = 6
            var inBlock = 0
            var last = ""
            while (i < payload.size) {
                val end = minOf(i + 7, payload.size)
                val isLast = end == payload.size
                val frame = (intArrayOf(0x20 or (seq and 0x0F)) + payload.copyOfRange(i, end)).copyOf(8)
                if (isLast) raw("ATSTFF")
                last = raw(hex(frame), if (isLast) 6000 else 3000)
                seq++
                i = end
                inBlock++
                if (!isLast && flow.blockSize > 0 && inBlock == flow.blockSize) {
                    // Bloc terminé : le calculateur envoie un nouveau contrôle de flux avant d'accepter la suite.
                    flow = flowControl(rawFrames(last)) ?: throw UdsError("Le module n'a pas autorisé la suite de l'écriture")
                    inBlock = 0
                } else if (flow.stMinMs > 0) {
                    delay(flow.stMinMs)
                }
            }
            // Réponse finale (trames brutes : octet PCI puis données).
            val answers = rawFrames(last).mapNotNull { f -> if (f.isNotEmpty() && f[0] shr 4 == 0) f.drop(1).take(f[0] and 0x0F).toIntArray() else null }
            if (answers.isEmpty()) throw UdsError("Pas de confirmation d'écriture du module")
            udsAnswer(0x2E, answers)
        } finally {
            raw("ATCAF1")
        }
    }

    /** Contrôle de flux ISO-TP reçu : taille de bloc (0 = sans limite) et délai minimal entre trames. */
    private class FlowControl(val blockSize: Int, val stMinMs: Long)

    /**
     * Premier contrôle de flux (octet PCI 0x3X) parmi [frames], ou null s'il n'y en a pas.
     * Lève [UdsError] si le calculateur demande d'attendre (0x31) ou signale un dépassement (0x32).
     */
    private fun flowControl(frames: List<IntArray>): FlowControl? {
        val f = frames.firstOrNull { it.isNotEmpty() && it[0] shr 4 == 3 } ?: return null
        when (f[0] and 0x0F) {
            0 -> {}
            1 -> throw UdsError("Le module est occupé et a suspendu l'écriture longue, réessayez")
            2 -> throw UdsError("Le module refuse l'écriture longue (dépassement)")
            else -> throw UdsError("Réponse inattendue du module pendant l'écriture longue")
        }
        // STmin : 0x00–0x7F en millisecondes ; 0xF1–0xF9 en centaines de microsecondes (arrondi à 1 ms).
        val st = f.getOrElse(2) { 0 }.let { if (it in 1..0x7F) it.toLong() else if (it in 0xF1..0xF9) 1L else 0L }
        return FlowControl(f.getOrElse(1) { 0 }, st)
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
            when {
                a == "CAF0" -> rawFrames = true
                a == "CAF1" -> rawFrames = false
                a == "Z" || a == "D" || a == "WS" -> { rawFrames = false; extAddress = null }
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

    private fun rawFrames(r: String): List<IntArray> = if (isError(r)) emptyList() else r.lines().map { l -> tokens(l).map { it.toInt(16) }.toIntArray() }.filter { it.isNotEmpty() }
}
