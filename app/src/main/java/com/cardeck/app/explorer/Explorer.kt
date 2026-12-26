package com.cardeck.app.explorer

import com.cardeck.app.obd.Elm327
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Ce que l'explorateur montre à l'écran pendant son travail. */
interface ExplorerListener {
    fun step(index: Int, total: Int, name: String)
    fun detail(text: String?, progress: Float? = null)
    fun line(text: String)
}

/**
 * Explorateur universel, en lecture seule : portage des scripts de rétro-ingénierie de la Swift.
 *  - à l'arrêt : recherche de tous les calculateurs (CAN 11 et 29 bits, ligne K), identification, blocs KWP 21xx,
 *    identifiants UDS 22xxxx par tranches, lecture mémoire, cartographie du bus, relevés pour la corrélation ;
 *  - en roulant : OBD de référence + blocs constructeur + écoute du bus, enregistrés en CSV, puis cartes moteur.
 * Tout passe par [Elm327.raw] avec la liste blanche de lecture ([Elm327.readOnly] forcé par l'appelant).
 */
class Explorer(
    private val e: Elm327,
    private val data: ExplorerData,
    private val dir: File,
    private val ui: ExplorerListener,
    /** Marque du profil du véhicule : les recherches propres à une marque (BMW) ne se font que pour elle. */
    private val brand: String = "",
) {
    private val file get() = File(dir, "decouvertes.json")

    /** Profil BMW : adressage étendu BMW (6F1) et mesures du moteur BMW. Jamais essayés sur une autre marque. */
    private val bmw get() = brand.equals("BMW", ignoreCase = true)

    /** Profil Hyundai ou Kia : identifiants 22 B0 xx du combiné (kilométrage, carburant). */
    private val hyundaiKia get() = brand.equals("Kia", ignoreCase = true) || brand.equals("Hyundai", ignoreCase = true)

    init {
        // Gardée avec les découvertes : le rapport s'en sert (titres des codes défaut de la marque).
        if (brand.isNotBlank()) data.flags["marque"] = brand
    }
    private var headers: Boolean? = null
    private var aim: String? = null
    private var proto = ""
    private var fast = true
    private val slow = HashSet<String>()
    private var lastSave = 0L

    /** Étape écourtée (un calculateur ne répondait plus) : elle n'est pas finie, le prochain lancement la complétera. */
    private var cut = false

    /** Ratés du boîtier par demande (« calculateur:demande ») : au 2e, elle est notée non lue et sautée. */
    private val failures = HashMap<String, Int>()

    /** Le boîtier accepte le contrôle de flux réglé (AT FC SM 1). */
    private var customFlow = true

    /** Adresse étendue BMW réglée dans le boîtier (AT CEA), null si coupée, -1 si inconnue. */
    private var cea: Int? = null

    /** Protocole du véhicule (après la remise à zéro) et protocoles CAN de même débit. */
    private var vehicleProto = "6"
    private val base11 get() = if (vehicleProto == "8" || vehicleProto == "9") "8" else "6"
    private val base29 get() = if (base11 == "8") "9" else "7"

    fun save(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 5000) return
        lastSave = now
        runCatching { data.save(file) }
    }

    // ------------------------------------------------------------------ Liaison

    /** Boîtier remis à zéro, réglé pour l'exploration. Renvoie false si la voiture ne répond pas (contact coupé). */
    suspend fun prepare(): Boolean {
        val ok = e.reset()
        onK = false
        vehicleProto = e.protocolNum.lastOrNull()?.toString() ?: "6"
        proto = vehicleProto
        headers = false
        aim = null
        cea = null
        // Contrôle de flux : « envoie tout, 5 ms entre trames » (les longs blocs saturent sinon le Bluetooth).
        at("ATFCSD300005")
        // Les versions précédentes envoyaient ATFCSM1 à cet instant, sans adresse : selon la réponse du boîtier, leurs balayages sont bons ou non.
        if (ok && data.format < ExplorerData.FORMAT) upgrade(flowRefused = at("ATFCSM1").contains("?"))
        // L'adresse d'abord (une adresse valable suffit, [aimEcu] met la bonne) : sans elle, le boîtier refuse ATFCSM1.
        at("ATFCSH7E0")
        if (at("ATFCSM1").contains("?") && customFlow) {
            customFlow = false
            ui.line("ℹ️ Ce boîtier ne permet pas de régler le contrôle de flux : certaines longues réponses ne pourront pas être lues")
        }
        at("ATAL")
        return ok
    }

    /** Exploration commencée avec une version précédente : voir [ExplorerData.upgrade]. */
    private fun upgrade(flowRefused: Boolean) {
        val (again, lost) = data.upgrade(flowRefused)
        if (again) ui.line("ℹ️ Exploration d'une version précédente : les recherches qui ont pu manquer une réponse sont refaites une fois")
        if (lost.isNotEmpty()) ui.line("↩️ Longues réponses perdues par une version précédente, balayage à refaire : ${lost.joinToString { it.label }} (réponses déjà trouvées gardées)")
        save(true)
    }

    /** La voiture ne répond plus à rien, même après la remise à zéro du boîtier. */
    private class CarSilent : IOException("La voiture ne répond plus")

    /**
     * À appeler avant de conclure d'un silence : la voiture répond-elle encore (0100) ? Contact coupé : [CarSilent]. Si elle
     * répond seulement après une remise à zéro (boîtier redémarré, ses réglages perdus), les silences d'avant ne prouvent rien :
     * [IOException], et l'étape reprend à son dernier avancement enregistré, qui doit donc toujours précéder le silence.
     */
    private suspend fun checkCar() {
        repeat(2) { i ->
            if (i > 0) delay(pauseMs)
            if (obd("0100").isNotEmpty()) return
        }
        if (!prepare()) throw CarSilent()
        // Toujours illisible alors que la voiture répond : particularité du boîtier, pas une perte de réglages.
        if (obd("0100").isNotEmpty()) throw IOException("Le boîtier a perdu ses réglages")
    }

    private suspend fun lines(cmd: String, timeout: Long = 5000, keepInit: Boolean = false): List<String> =
        e.raw(cmd, timeout, keepInit).lines().map { it.trim() }.filter { it.isNotEmpty() }

    private suspend fun at(c: String): String = e.raw(c, 4000)

    private suspend fun hdr(on: Boolean) {
        if (headers != on) { at(if (on) "ATH1" else "ATH0"); headers = on }
    }

    private suspend fun setProto(p: String) {
        if (proto != p) { at("ATSP$p"); proto = p; aim = null }
    }

    /**
     * Adressage étendu BMW du boîtier : [target] en premier octet de chaque trame envoyée, contrôle de flux compris
     * (« adresse 30 00 05 »). null : coupé, contrôle de flux normal. Le boîtier ne garde alors que les réponses
     * commençant par F1 : à couper avant toute autre demande et avant l'écoute du bus.
     */
    private suspend fun ext(target: Int?) {
        if (cea == target) return
        if (target == null) { at("ATCEA"); at("ATFCSD300005") }
        else { at("ATCEA%02X".format(target)); at("ATFCSD%02X300005".format(target)) }
        cea = target
    }

    private suspend fun aimEcu(t: Ecu) {
        val key = "${t.bus}:${t.tx}:${t.rx}"
        if (aim == key) return
        if (t.bus != Bus.Bmw) ext(null)
        when (t.bus) {
            Bus.Can11 -> {
                setProto(base11)
                at("ATSH%03X".format(t.tx)); at("ATCRA%03X".format(t.rx))
                // Le contrôle de flux part vers l'adresse de requête (pas « réponse − 8 »).
                at("ATFCSH%03X".format(t.tx))
            }
            Bus.Can29 -> {
                setProto(base29)
                at("ATCP%02X".format((t.tx ushr 24) and 0x1F)); at("ATSH%06X".format(t.tx and 0xFFFFFF))
                at("ATCRA%08X".format(t.rx)); at("ATFCSH%08X".format(t.tx))
            }
            Bus.K -> at("ATSH81%02XF1".format(t.tx))
            Bus.Bmw -> {
                setProto(base11)
                at("ATSH%03X".format(Explore.BMW_TX)); at("ATCRA%03X".format(t.rx)); at("ATFCSH%03X".format(Explore.BMW_TX))
                ext(t.tx)
            }
        }
        aim = key
    }

    /** Interroge un calculateur précis ; réponse contrôlée (bon calculateur, bonne requête, message complet). */
    suspend fun ask(t: Ecu, hexReq: String): Answer {
        hdr(true)
        aimEcu(t)
        val req = Explore.bytes(hexReq)
        if (t.bus == Bus.K) {
            var state = AnswerState.Rien
            for (l in lines(hexReq, 4000)) {
                val (src, d) = Explore.kDecode(l) ?: run {
                    // Trame abîmée : il y a eu une réponse, à redemander.
                    if (Explore.ELM_ERRORS.any { l.contains(it) } || Explore.bytes(l).size >= 4) state = AnswerState.Erreur
                    null
                } ?: continue
                // Réponse attendue de l'adresse du calculateur, qui n'est pas toujours celle des requêtes (voir [kTarget]).
                if (src != t.rx || d.isEmpty()) continue
                if (d[0] == req[0] + 0x40) return Answer(AnswerState.Ok, d)
                if (d[0] == 0x7F && d.size >= 3 && d[1] == req[0]) {
                    if (d[2] != 0x78) return Answer(Explore.negative(d[2]), d)
                    state = AnswerState.Attente
                }
            }
            return Answer(state)
        }
        val quick = fast && hexReq !in slow
        val l = lines(hexReq + if (quick) "1" else "")
        if (quick && l == listOf("?")) {
            // Boîtier qui ne connaît pas le suffixe « 1 » (réponse rapide) : on continue en mode normal.
            fast = false
            ui.line("ℹ️ Ce boîtier ne gère pas la réponse rapide : mode normal (plus lent)")
            return ask(t, hexReq)
        }
        val starts = ArrayList<Pair<Int, IntArray>>()
        val (msgs, missed) = Explore.reassemble(l, t.bus == Bus.Can29, t.bus == Bus.Bmw, starts)
        // « ? » : demande abîmée en route vers le boîtier.
        if (l.any { x -> x == "?" || Explore.ELM_ERRORS.any { x.contains(it) } })
            return Answer(if (t.rx in missed || msgs[t.rx].orEmpty().isNotEmpty()) AnswerState.Incomplet else AnswerState.Erreur)
        val a = Explore.classify(msgs, t.rx, req)
        // Réponse à une demande précédente, entière ou seulement son début (il porte déjà l'identifiant).
        val begun = starts.filter { it.first == t.rx }.map { it.second }
        for (m in msgs[t.rx].orEmpty() + begun) Explore.late(m, req)?.let { if (data.noteLate(t.key, it)) missed(t, it, ExplorerData.LATE) }
        if (quick && (t.rx in missed || (a.state in setOf(AnswerState.Attente, AnswerState.Rien) && msgs[t.rx].orEmpty().isNotEmpty()))) {
            // En réponse rapide, certains boîtiers rendent la main après la 1re trame d'un long message : on relit en mode normal.
            slow += hexReq
            delay(300)
            return ask(t, hexReq)
        }
        if (t.rx in missed && a.state == AnswerState.Rien && begun.any { Explore.correspond(it, req) }) return Answer(AnswerState.Incomplet)
        return a
    }

    /** Délais avant de redemander une réponse pas lue (réduits dans les tests). */
    internal var retryMs = listOf(300L, 1000L, 2000L)

    /**
     * Réponse à [req], redemandée en mode normal et avec le délai le plus long du boîtier si elle n'a pas pu être lue : le
     * calculateur la prépare (7F xx 78) ou est occupé (7F xx 21), il en manque des trames, le boîtier a signalé une erreur, ou
     * elle est déjà arrivée trop tard une fois ([ExplorerData.LATE]). Toujours pas lue : la dernière issue est rendue, à noter
     * ([ExplorerData.note] la garde dans [ExplorerData.unread]). [patient] faux : un seul essai de plus.
     */
    private suspend fun askSure(t: Ecu, req: String, patient: Boolean = true): Answer {
        val first = ask(t, req)
        val late = first.state == AnswerState.Rien && data.unread["${t.key}:$req"] == ExplorerData.LATE
        if (first.state !in ExplorerData.UNREAD && !late) return first
        slow += req
        // Erreur du boîtier : rien ne dit que l'identifiant existe, un essai propre suffit.
        val exists = first.state != AnswerState.Erreur
        var last = first
        try {
            if (t.bus != Bus.K) { at("ATAT0"); at("ATSTFF") }
            for (ms in if (patient && exists) retryMs else retryMs.take(1)) {
                delay(ms)
                val a = ask(t, req)
                if (a.ok || a.state == AnswerState.Refus || (!exists && a.state == AnswerState.Rien)) return a
                if (a.state != AnswerState.Rien && a.state != AnswerState.Erreur) last = a
            }
        } finally {
            if (t.bus != Bus.K) normalWait()
        }
        return last
    }

    /** Boîtier plus patient que d'habitude (voir [clusterB0]). */
    private var longWait = false

    /** Délai du boîtier avant de conclure à un silence : 200 ms au plus, qu'il raccourcit lui-même, ou 400 ms fixes. */
    private suspend fun normalWait() = if (longWait) { at("ATAT0"); at("ATST64") } else { at("ATST32"); at("ATAT1") }

    /** Enregistre une réponse et l'écrit au journal ; pas lue, elle va dans la liste à réessayer. Vrai si c'est une vraie réponse. */
    private fun record(t: Ecu, req: String, a: Answer): Boolean {
        when (data.note(t.key, req, a)) {
            "ok" -> ui.line("🟢 ${t.label} $req → ${Explore.hex(a.payload).chunked(2).joinToString(" ").take(48)}")
            "refus!" -> ui.line("🟠 ${t.label} $req existe mais refuse : ${data.refusals["${t.key}:$req"]}")
            else -> ExplorerData.UNREAD[a.state]?.let { missed(t, req, it) }
        }
        return a.ok
    }

    private fun missed(t: Ecu, req: String, reason: String) = ui.line("🟡 ${t.label} $req : réponse non lue ($reason)")

    /** Découverte CAN 11 bits : envoie à [tx] et accepte toute réponse entre 0x600 et 0x7FF (sans supposer l'écart). */
    private suspend fun probe11(tx: Int, hexReq: String): Set<Int> {
        ext(null)
        hdr(true)
        setProto(base11)
        val key = "range11:$tx"
        if (aim != key) {
            at("ATSH%03X".format(tx)); at("ATCRA"); at("ATCM600"); at("ATCF600"); at("ATFCSH%03X".format(tx))
            aim = key
        }
        val req = Explore.bytes(hexReq)
        val (msgs, _) = Explore.reassemble(lines(hexReq, 3000))
        return msgs.filter { (id, ms) -> id != tx && ms.any { Explore.correspond(it, req) } }.keys
    }

    /** Découverte CAN 29 bits : requête 18 DA <cible> F1, réponses 18 DA F1 xx. */
    private suspend fun probe29(target: Int, hexReq: String): Set<Int> {
        ext(null)
        hdr(true)
        setProto(base29)
        val tx = 0x18DA00F1 or (target shl 8)
        val key = "range29:$tx"
        if (aim != key) {
            at("ATCP18"); at("ATSH%06X".format(tx and 0xFFFFFF)); at("ATCRA"); at("ATCM1FFFFF00"); at("ATCF18DAF100"); at("ATFCSH%08X".format(tx))
            aim = key
        }
        val req = Explore.bytes(hexReq)
        val (msgs, _) = Explore.reassemble(lines(hexReq, 3000), wide = true)
        return msgs.filter { (id, ms) -> id != tx && ms.any { Explore.correspond(it, req) } }.keys
    }

    /** Requête OBD diffusée (7DF / 18DB33F1, ou en-tête par défaut hors CAN) : réponses positives par calculateur. */
    suspend fun obd(hexReq: String): Map<Int, IntArray> {
        val req = Explore.bytes(hexReq)
        ext(null)
        if (!e.isCan) {
            hdr(false)
            setProto(vehicleProto)
            val r = e.raw(hexReq, 6000)
            if (e.isError(r)) return emptyMap()
            return e.udsMessages(r).firstOrNull { Explore.correspond(it, req) && it[0] != 0x7F }?.let { mapOf(0x10 to it) } ?: emptyMap()
        }
        hdr(true)
        val wide = !e.is11bit
        if (aim != "obd") {
            if (wide) { setProto(base29); at("ATCP18"); at("ATSHDB33F1"); at("ATCRA"); at("ATFCSH18DA10F1") }
            else { setProto(base11); at("ATSH7DF"); at("ATCRA"); at("ATFCSH7E0") }
            aim = "obd"
        }
        val l = lines(hexReq, 6000)
        val (msgs, _) = Explore.reassemble(l, wide)
        return msgs.keys.mapNotNull { id -> Explore.classify(msgs, id, req).takeIf { it.ok }?.let { id to it.payload } }.toMap()
    }

    /** Réponse du moteur (ou du premier calculateur) à une requête OBD. */
    private suspend fun obdOne(hexReq: String): IntArray? {
        val m = obd(hexReq)
        return m[0x7E8] ?: m[0x18DAF110] ?: m.values.firstOrNull()
    }

    /** Lit des PIDs du service 01 (groupés si possible). */
    suspend fun obdValues(pids: List<Int>, grouped: Boolean = true): Map<String, Double> {
        if (grouped && e.isCan && pids.size > 1) {
            val p = obdOne("01" + pids.joinToString("") { "%02X".format(it) })
            val v = p?.let { Explore.decodeMode01(it, pids) }.orEmpty()
            if (v.size >= pids.count { Explore.PIDS[it]?.f != null }) return v
        }
        val out = LinkedHashMap<String, Double>()
        for (pid in pids) obdOne("01%02X".format(pid))?.let { out += Explore.decodeMode01(it, listOf(pid)) }
        return out
    }

    private suspend fun openSession(t: Ecu) = ask(t, if (t.proto == "kwp") "1081" else "1001")

    private suspend fun detectProto(t: Ecu): String {
        if (ask(t, "1081").ok) return "kwp"
        if (ask(t, "1001").ok) return "uds"
        val a = ask(t, "22F190")
        return if (a.ok || a.state == AnswerState.Occupe || (a.nrc != null && a.nrc != 0x11)) "uds" else "kwp"
    }

    // ------------------------------------------------------------------ Balayage générique

    /**
     * Balaye [count] identifiants d'un calculateur (identifiant n = [idAt]), avec reprise ([key] = avancement)
     * et sans jamais bloquer : 20 silences de suite → réouverture de session, sinon calculateur suivant. L'avancement
     * enregistré s'arrête avant les derniers silences, tant que le calculateur n'a pas montré qu'il écoutait encore.
     */
    private suspend fun sweep(t: Ecu, service: Int, count: Int, width: Int, key: String, limit: Int? = null, idAt: (Int) -> Int = { it }): Int {
        val start = minOf(data.progress[key] ?: 0, count)
        val end = if (limit != null) minOf(count, start + limit) else count
        if (start >= end) { ui.line("   ✔ ${t.label} : déjà terminé"); return 0 }
        openSession(t)
        var found = 0
        var mute = 0
        var lost = 0
        /** Demandes d'affilée restées sans réponse parce que le calculateur se dit occupé ou demande un délai. */
        val stuck = ArrayList<String>()
        /** Dernière demande de ce balayage à avoir reçu une réponse nette (valeur ou refus). */
        var clear: String? = null
        // Erreurs du boîtier pendant un silence : notées une fois sûr que le calculateur était toujours là.
        val unsure = ArrayList<String>()
        fun heard() {
            mute = 0
            for (r in unsure) record(t, r, Answer(AnswerState.Erreur))
            unsure.clear()
        }
        val t0 = System.currentTimeMillis()
        for (n in start until end) {
            val req = "%02X%0${width * 2}X".format(service, idAt(n))
            val id = "${t.key}:$req"
            if ((failures[id] ?: 0) >= 2) {
                // Deux ratés du boîtier sur cette même demande : elle reste à réessayer, le balayage continue.
                stuck.clear()
                data.unread[id] = NO_PROMPT
                missed(t, req, NO_PROMPT)
            } else {
                val a = try { askSure(t, req, patient = lost < 30) } catch (x: IOException) {
                    failures[id] = (failures[id] ?: 0) + 1
                    data.progress[key] = n - mute
                    throw x
                }
                if (a.state in ExplorerData.UNREAD) lost++
                if (a.busy) stuck += id else stuck.clear()
                if (a.ok || a.state == AnswerState.Refus) clear = req
                if (a.state != AnswerState.Rien && a.state != AnswerState.Erreur) heard() else mute++
                if (a.state == AnswerState.Erreur) unsure += req else if (record(t, req, a)) found++
                // KWP2000 qui répond à une demande 22 (même « identifiant inconnu ») : il connaît le service, il sera balayé en entier.
                if (service == 0x22 && t.proto == "kwp" && (a.ok || (a.nrc != null && a.nrc != 0x11))) data.flags["s22:${t.key}"] = "oui"
            }
            if (stuck.size >= STUCK && listOfNotNull(clear, data.answers.keys.firstOrNull { it.startsWith("${t.key}:%02X".format(service)) }?.substringAfter(':'))
                    .any { ask(t, it).let { a -> a.ok || a.state == AnswerState.Refus } }) {
                // Il répond toujours ailleurs : seule cette zone est bloquée. Elle reste dans les non lues et le balayage continue.
                stuck.clear()
            }
            if (stuck.size >= STUCK) {
                // Occupé pour tout : le reste serait perdu de la même façon, à plus d'une seconde par demande. Repris de là.
                stuck.forEach { data.unread.remove(it) }
                data.progress[key] = n + 1 - stuck.size
                save(true)
                ui.line("⚠️ ${t.label} est occupé sans arrêt : on passe au suivant (relancez pour reprendre)")
                cut = true
                return found
            }
            if (mute >= 20 || (n == end - 1 && mute > 0)) {
                data.progress[key] = n + 1 - mute
                save(true)
                // Session retombée, ou calculateur qui se tait sur ce qu'il ne connaît pas et ignore l'ouverture de session :
                // on continue tant qu'il répond encore.
                if (!listening(t)) {
                    checkCar()
                    ui.line("⚠️ ${t.label} ne répond plus : on passe au suivant (relancez pour reprendre)")
                    cut = true
                    return found
                }
                heard()
            }
            val done = n - start + 1
            if (done % 25 == 0 || n == end - 1) {
                data.progress[key] = n + 1 - mute
                save()
                val rate = done * 1000.0 / maxOf(1, System.currentTimeMillis() - t0)
                val left = (end - n - 1) / maxOf(rate, 0.01) / 60
                ui.detail("${t.label} · $req · ${n + 1}/$count · ${"%.1f".format(rate)}/s · reste ${"%.0f".format(left)} min · trouvés $found", (n + 1f - start) / (end - start))
            }
        }
        data.progress[key] = end
        save(true)
        // Réponses arrivées trop tard pendant ce balayage : redemandées aussitôt, avec le délai long.
        val again = data.unread.filter { (k, v) -> v == ExplorerData.LATE && k.startsWith("${t.key}:%02X".format(service)) }.keys.map { it.substringAfter(':') }
        for (req in again) if (record(t, req, askSure(t, req, patient = lost < 30))) found++
        if (again.isNotEmpty()) save(true)
        ui.line("   ✔ ${t.label} : ${end - start} testés, $found réponse(s)")
        return found
    }

    /**
     * Le calculateur répond-il encore ? Relit une demande à laquelle il a déjà répondu, sinon une demande de présence ;
     * même un refus prouve qu'il écoute.
     */
    private suspend fun alive(t: Ecu): Boolean {
        val known = data.answers.keys.firstOrNull { it.substringBefore(':') == t.key }?.substringAfter(':')
        for (req in listOfNotNull(known, "3E00").distinct()) {
            val a = ask(t, req)
            if (a.state != AnswerState.Rien && a.state != AnswerState.Erreur) return true
        }
        return false
    }

    /** Le calculateur écoute-t-il toujours (session rouverte, ou une réponse) ? Vérifié une seconde fois après une pause. */
    private suspend fun listening(t: Ecu): Boolean {
        if (openSession(t).ok || alive(t)) return true
        delay(pauseMs)
        return openSession(t).ok || alive(t)
    }

    /** Pause avant de vérifier qu'un calculateur muet répond encore (réduite dans les tests). */
    internal var pauseMs = 1000L

    private val canEcus get() = data.ecus.values.filter { it.bus != Bus.K }

    /**
     * Calculateurs interrogés en blocs 21 xx : ceux en KWP2000, et ceux qui ont déjà répondu à un bloc 21 xx (classés UDS
     * mais qui en donnent aussi).
     */
    private fun blockEcus() = canEcus.filter { t -> t.proto == "kwp" || data.answers.keys.any { it.startsWith("${t.key}:21") } }

    // ------------------------------------------------------------------ Balayage à l'arrêt

    suspend fun stationary(version: String, vehicle: String): ExplorerEnd {
        val steps = buildList<Pair<String, suspend () -> Unit>> {
            add(STEP_FAULTS to { faults("avant") })
            if (data.unread.isNotEmpty()) add("Réponses non lues la dernière fois" to { retryUnread() })
            // Recherches propres à une marque : seulement si le profil du véhicule est de cette marque.
            if (bmw) {
                add("Calculateurs BMW (adressage étendu)" to { findBmw() })
                add("Mesures du moteur BMW" to { bmwEngineSweep() })
            }
            add("Calculateurs CAN 11 bits" to { findCan11() })
            add("Calculateurs CAN 29 bits" to { findCan29() })
            // Tôt : c'est souvent ce qu'on cherche (kilométrage, carburant), et l'étape est courte.
            if (hyundaiKia) add("Combiné Hyundai / Kia (22 B0 xx)" to { clusterB0() })
            add("Calculateurs sur la ligne K" to { findK() })
            add(STEP_OBD to { obdModes() })
            add("Identification des calculateurs" to { identification() })
            add(STEP_SNAPSHOT to { snapshot("début") })
            add("Blocs de données constructeur (KWP)" to { kwpBlocks() })
            add("Lecture mémoire (service 23)" to { memoryRead() })
            add("Cartographie du bus CAN" to { busMap() })
            // Le plus long en dernier (jusqu'à 65 536 identifiants par calculateur) : tout le reste est déjà relevé s'il est interrompu.
            add("Identifiants 22 xxxx (balayage complet)" to { udsSweep() })
            add("Relevé des blocs (fin)" to { snapshot("fin") })
            add("Codes défaut après le balayage" to { faults("apres") })
        }
        return runSteps(steps, version, vehicle)
    }

    /**
     * Déroule les étapes. Rapport écrit à la fin.
     * Reprise : l'étape en cours est notée (« reprise ») et enregistrée avant de la commencer, pour survivre même à
     * l'application fermée ; une étape écourtée le reste jusqu'au bout. Les étapes qui ne reprennent pas d'elles-mêmes ([ONCE])
     * sont notées faites et sautées au lancement suivant ; tout est remis à zéro quand toutes les étapes sont allées jusqu'au bout.
     */
    private suspend fun runSteps(steps: List<Pair<String, suspend () -> Unit>>, version: String, vehicle: String): ExplorerEnd {
        val done = data.flags["faites"]?.split("|")?.filter { it.isNotEmpty() }?.toMutableSet() ?: mutableSetOf()
        data.flags["reprise"]?.let { ui.line("↩️ Reprise du balayage interrompu (étape $it)") }
        var end = ExplorerEnd.Done
        var complete = false
        try {
            for ((i, s) in steps.withIndex()) {
                ui.step(i + 1, steps.size, s.first)
                ui.detail(null)
                if (end == ExplorerEnd.Done) {
                    data.flags["reprise"] = "${i + 1}/${steps.size}"
                    data.flags["reprise_etape"] = s.first
                }
                save(true)
                if (s.first in ONCE && s.first in done) { ui.line("✔ Déjà fait : ${s.first}"); continue }
                when (val r = runStep(s.second)) {
                    ExplorerEnd.Done -> if (s.first in ONCE) { done += s.first; data.flags["faites"] = done.joinToString("|") }
                    ExplorerEnd.Partial -> end = r
                    else -> { end = r; ui.line("❌ ${r.text}"); break }
                }
                save(true)
            }
            complete = end == ExplorerEnd.Done
        } finally {
            if (complete) { data.flags.remove("reprise"); data.flags.remove("reprise_etape"); data.flags.remove("faites") }
            withContext(NonCancellable) { finish(version, vehicle) }
        }
        return end
    }

    /**
     * Une étape. Après un raté du boîtier et sa remise en route, la même étape reprend là où elle en était, [TRIES] fois au plus sans
     * avancer. Renvoie [ExplorerEnd.Done], [ExplorerEnd.Partial] si elle est écourtée, ou ce qui arrête l'exploration.
     */
    private suspend fun runStep(step: suspend () -> Unit): ExplorerEnd {
        fun advance() = data.progress.values.sumOf { it.toLong() } + data.answers.size + data.ecus.size
        var tries = 0
        while (true) {
            val before = advance()
            cut = false
            try {
                step()
                return if (cut) ExplorerEnd.Partial else ExplorerEnd.Done
            } catch (x: CarSilent) {
                return ExplorerEnd.CarSilent
            } catch (x: IOException) {
                ui.line("⚠️ ${x.message} : remise à zéro du boîtier")
                restart()?.let { return it }
                tries = if (advance() > before) 1 else tries + 1
                if (tries >= TRIES) { ui.line("⚠️ Étape inachevée : le boîtier n'arrive pas à la terminer (relancez pour réessayer)"); return ExplorerEnd.Partial }
            }
        }
    }

    /** Remet le boîtier en route après un raté (deux essais) : null si la voiture répond, sinon ce qui arrête l'exploration. */
    private suspend fun restart(): ExplorerEnd? {
        var end = ExplorerEnd.LinkLost
        repeat(2) { i ->
            if (i > 0) delay(2 * pauseMs)
            end = try { if (prepare()) return null else ExplorerEnd.CarSilent } catch (x: IOException) { ExplorerEnd.LinkLost }
        }
        return end
    }

    /** Réponses non lues aux passages précédents : redemandées une à une ; toujours pas lues, elles restent dans la liste. */
    private suspend fun retryUnread() {
        // Calculateur laissé en route la dernière fois parce qu'il se disait occupé : sa liste reprend après cet endroit.
        val keys = data.unread.keys.groupBy { it.substringBefore(':') }.flatMap { (c, list) ->
            val from = data.flags.remove("non_lues:$c").orEmpty()
            list.filter { it > from } + list.filter { it <= from }
        }
        val waiting = setOf(ExplorerData.UNREAD[AnswerState.Occupe], ExplorerData.UNREAD[AnswerState.Attente])
        var ecu: String? = null
        var awake = true
        var lost = 0
        var stuck = 0
        for ((i, key) in keys.withIndex()) {
            val c = key.substringBefore(':')
            val req = key.substringAfter(':')
            ui.detail("Réponses non lues · $key · ${i + 1}/${keys.size}", (i + 1f) / keys.size)
            if (c == "OBD") { offK(); obdOne(req)?.let { data.note(c, req, Answer(AnswerState.Ok, it)) }; continue }
            val t = data.ecus[c]
            if (t == null) { data.unread.remove(key); continue } // écho écarté depuis
            if (ecu != c) {
                ecu = c
                stuck = 0
                awake = if (t.bus == Bus.K) wakeK(t) != null else { offK(); openSession(t); true }
            }
            if (!awake || (stuck >= STUCK && data.unread[key] in waiting)) continue
            val a = try { askSure(t, req, patient = lost < 30) } catch (x: IOException) {
                // Demande qui bloque encore le boîtier : elle reste dans la liste, on passe à la suivante.
                if (!prepare()) throw CarSilent()
                ecu = null
                missed(t, req, NO_PROMPT)
                continue
            }
            if (a.state in ExplorerData.UNREAD) lost++
            record(t, req, a)
            if (stuck >= STUCK) continue
            stuck = if (a.busy) stuck + 1 else 0
            if (stuck == STUCK) {
                // Les autres demandes en attente donneraient la même chose ; celles perdues autrement sont quand même essayées.
                data.flags["non_lues:$c"] = key
                ui.line("⚠️ ${t.label} est occupé sans arrêt : on passe au suivant (relancez pour reprendre)")
            }
        }
        offK()
        ui.line(if (data.unread.isEmpty()) "✔ Toutes les réponses manquantes sont lues" else "✔ ${keys.size - data.unread.size} réponse(s) récupérée(s), ${data.unread.size} toujours non lue(s)")
    }

    internal companion object {
        const val STEP_FAULTS = "Codes défaut avant le balayage"
        const val STEP_OBD = "Mesures OBD standard"
        const val STEP_SNAPSHOT = "Relevé des blocs (début)"

        /** Étapes sans reprise propre : faites une fois par balayage, même interrompu plusieurs fois. */
        private val ONCE = setOf(STEP_FAULTS, STEP_OBD, STEP_SNAPSHOT)

        /** Demandes d'affilée auxquelles un calculateur se dit occupé, avant de le laisser. */
        private const val STUCK = 40

        /** Reprises d'une même étape sans avancer, au plus. */
        private const val TRIES = 3

        private const val NO_PROMPT = "le boîtier ne répond pas à cette demande"

        /** Verdicts du service 23 à revérifier au lancement suivant : ils ne disent rien du calculateur. */
        private const val S23_MUTE = "aucune réponse"
        private const val S23_UNREAD = "réponse non lue"
    }

    /** Écrit les découvertes et le rapport. */
    suspend fun finish(version: String, vehicle: String) {
        decodeDrives()
        save(true)
        runCatching { File(dir, "RAPPORT.md").writeText(data.report(vehicle, version, DriveDecode.maps(dir, data.drives))) }
    }

    /**
     * Pistes de décodage des enregistrements en roulant pas encore analysés (celui qui vient de finir, ou un ancien) :
     * corrélation sur tout le trajet ([DriveDecode]), écrite dans route/<date>/PISTES.md et gardée pour le rapport.
     */
    private suspend fun decodeDrives() {
        for (folder in data.drives.toList()) {
            if (data.driveClues.containsKey(folder)) continue
            val out = File(dir, "route/$folder")
            if (!out.isDirectory) continue
            ui.detail("Recherche des pistes de décodage · route/$folder", null)
            val result = runCatching { withContext(Dispatchers.Default) { DriveDecode.analyze(DriveDecode.load(out)) } }
            result.exceptionOrNull()?.let { if (it is CancellationException) throw it }
            val clues = result.getOrNull()
            if (clues == null) {
                ui.line("⚠️ Analyse de route/$folder impossible : ${result.exceptionOrNull()?.message}")
                continue
            }
            data.driveClues[folder] = clues
            runCatching { File(out, "PISTES.md").writeText(DriveDecode.markdown(clues, folder)) }
            ui.line(if (clues.isEmpty()) "🔎 route/$folder : aucune piste sûre pour l'instant" else "🔎 route/$folder : ${clues.size} piste(s) de décodage (PISTES.md)")
        }
    }

    /**
     * Codes défaut, tout ce qui peut se lire : OBD (mémorisés, en attente, permanents), puis chaque calculateur trouvé, sur
     * tous les bus. Chacun reçoit les demandes de [Explore.dtcRequests] jusqu'à la première acceptée, en session de diagnostic
     * puis dans l'autre session si aucune ne passe ; la demande acceptée est retenue (config « dtc:calculateur ») et relue en
     * premier ensuite. En UDS, s'y ajoute une fois la liste de tous les codes que le calculateur sait enregistrer (19 0A).
     */
    private suspend fun faults(moment: String) {
        // Rempli au fur et à mesure : une lecture interrompue garde les codes déjà lus. Rien lu : les codes du passage précédent restent.
        val res = LinkedHashMap<String, String>()
        fun keep(source: String, codes: String) {
            if (res.isEmpty()) { if (moment == "avant") data.faults.remove("apres"); data.faults[moment] = res }
            res[source] = codes
        }
        for ((mode, label) in listOf("03" to "mémorisés", "07" to "en attente", "0A" to "permanents")) {
            val answers = obd(mode)
            if (answers.isEmpty()) checkCar()
            for ((id, p) in answers) {
                keep("OBD $label %X".format(id), Explore.hex(p.drop(1).toIntArray()))
                val codes = Explore.dtcs(p, e.isCan)
                ui.line("OBD $label 0x%X → %s".format(id, codes.joinToString().ifEmpty { "aucun code" }))
            }
        }
        val list = data.ecus.values.toList()
        for ((i, t) in list.withIndex()) {
            ui.detail("Codes défaut · ${t.label} · ${i + 1}/${list.size}", (i + 1f) / list.size)
            // Ligne K : sans réveil, la demande partirait sur le bus CAN avec un en-tête qui n'a rien à y faire.
            if (t.bus == Bus.K) { if (wakeK(t) == null) { ui.line("${t.label} : muet aux demandes de codes défaut"); continue } } else offK()
            val known = data.flags["dtc:${t.key}"]?.takeIf { it in Explore.DTC_REQUESTS }
            val tries = listOfNotNull(known) + Explore.dtcRequests(t.proto).filter { it != known }
            var hit: Pair<String, Answer>? = null
            var heard = false
            var partial = false
            for (session in listOf(if (t.proto == "kwp") "1081" else "1001", if (t.proto == "kwp") "1001" else "1081")) {
                ask(t, session)
                for (req in tries) {
                    val a = askSure(t, req)
                    if (a.ok) { hit = req to a; break }
                    if (a.state == AnswerState.Refus) heard = true
                    ExplorerData.UNREAD[a.state]?.let { missed(t, req, it); if (a.state != AnswerState.Erreur) { heard = true; partial = true } }
                }
                if (hit != null) break
            }
            if (hit == null) {
                if (!heard && t.bus != Bus.K) checkCar()
                // Une demande déjà acceptée un jour reste connue, et une réponse mal lue n'est pas un refus.
                if (known == null && !partial) data.flags["dtc:${t.key}"] = "-"
                ui.line(if (heard) "${t.label} : aucune demande de codes défaut acceptée" else "${t.label} : muet aux demandes de codes défaut")
                continue
            }
            val (req, a) = hit
            data.flags["dtc:${t.key}"] = req
            keep(t.key, Explore.hex(a.payload.drop(1).toIntArray()))
            val codes = Explore.dtcs(a.payload)
            ui.line("${t.label} → ${codes.joinToString().ifEmpty { "aucun code" }} ($req)")
            // Liste de tous les codes possibles : une seule fois, elle ne change pas.
            if (req.startsWith("19") && data.flags["dtc0A:${t.key}"] == null) {
                val all = askSure(t, "190A")
                if (all.ok || all.state == AnswerState.Refus) data.flags["dtc0A:${t.key}"] = if (all.ok) Explore.hex(all.payload) else "-"
                if (all.ok) ui.line("${t.label} : ${Explore.dtcs(all.payload).size} code(s) défaut possible(s)")
            }
        }
        offK()
    }

    private suspend fun findCan11() {
        if (!e.isCan) { ui.line("Voiture hors CAN : étape sans objet"); return }
        if (data.flags["can11"] != null) { ui.line("✔ Déjà fait : ${data.ecus.values.count { it.bus == Bus.Can11 }} calculateur(s)"); return }
        // Chaque calculateur est enregistré dès qu'il est trouvé ([commitCan11]) : une recherche interrompue garde
        // ses réponses (data.can11Seen) et reprend à l'adresse suivante.
        val seen = data.can11Seen
        val start = (data.progress["can11"] ?: 0x600).coerceIn(0x600, 0x800)
        if (start in 0x601..0x7FF) ui.line("↩️ Reprise à l'adresse 0x%03X : %d déjà trouvé(s)".format(start, data.ecus.values.count { it.bus == Bus.Can11 }))
        var stuck = false
        val skipped = data.flags["can11_passees"]?.split(", ")?.toMutableSet() ?: mutableSetOf()
        at("ATST19")
        // On n'émet jamais sur une adresse de réponse connue (ce serait parler avec la voix d'un calculateur),
        // ni sur 7DF (diffusion) ni sur 7F1 / 7F9 (ISO 26021, fin de vie des airbags).
        // Adressage BMW trouvé : ni ses adresses de réponse, ni 6F1 (le premier octet y serait lu comme l'adresse d'un calculateur).
        val bmwEcus = data.ecus.values.filter { it.bus == Bus.Bmw }
        val knownRx = (data.ecus.values.filter { it.bus == Bus.Can11 || it.bus == Bus.Bmw }.map { it.rx } + seen.values.flatten() + (0x7E8..0x7EF)).toMutableSet()
        if (bmwEcus.isNotEmpty()) knownRx += Explore.BMW_TX
        try {
            for (tx in start..0x7FF) {
                if (tx != 0x7DF && tx != 0x7F1 && tx != 0x7F9 && tx !in knownRx) {
                    var got: Set<Int>? = null
                    // Raté du boîtier, ou trafic continu dans la plage écoutée (il ne finit pas sa réponse) : deux essais, puis l'adresse
                    // est passée ; un seul si la précédente l'a déjà été.
                    for (attempt in if (stuck) 1..1 else 1..2) {
                        got = try { probe11(tx, "3E00").ifEmpty { probe11(tx, "1001") }.ifEmpty { probe11(tx, "1081") } } catch (x: IOException) {
                            if (!prepare()) throw x
                            at("ATST19")
                            null
                        }
                        if (got != null) break
                    }
                    stuck = got == null
                    if (stuck) {
                        ui.line("⚠️ 0x%03X : pas de fin de réponse, adresse passée".format(tx))
                        skipped += "%03X".format(tx)
                        data.flags["can11_passees"] = skipped.sorted().joinToString()
                    }
                    val rep = got.orEmpty()
                    if (rep.isNotEmpty()) {
                        seen[tx] = rep.sorted()
                        knownRx += rep
                        ui.line("🟢 0x%03X → %s".format(tx, rep.sorted().joinToString { "0x%03X".format(it) }))
                        // Enregistré même si l'exploration est arrêtée pendant la détection de son protocole.
                        withContext(NonCancellable) { commitCan11(next = tx + 1) }
                    }
                }
                // Avancement enregistré seulement une fois sûr que la voiture répondait toujours : contact coupé, tout paraît vide.
                if (tx % 16 == 15) {
                    checkCar()
                    data.progress["can11"] = tx + 1
                    ui.detail("Adresse 0x%03X · %d trouvée(s)".format(tx, seen.size), (tx - 0x600 + 1) / 512f)
                    save()
                }
            }
        } finally {
            at("ATST32")
            aim = null
        }
        val artefacts = Explore.can11Artefacts(seen)
        data.flags["can11"] = seen.size.toString()
        data.flags["artefacts"] = artefacts.sorted().joinToString { "%03X".format(it) }
        ui.line("✔ ${seen.size - artefacts.size} calculateur(s) en CAN 11 bits")
    }

    /**
     * Calculateurs CAN 11 bits d'après les réponses vues jusqu'ici, enregistrés aussitôt : les nouveaux sont ajoutés
     * (protocole détecté), ceux qui se révèlent être des échos d'un autre ([Explore.can11Artefacts]) sont retirés.
     * La recherche reprendra à l'adresse [next].
     */
    private suspend fun commitCan11(next: Int) {
        val seen = data.can11Seen
        val artefacts = Explore.can11Artefacts(seen)
        for (tx in artefacts) {
            if (data.ecus.remove("%03X".format(tx)) != null) ui.line("   0x%03X écarté : écho d'un autre calculateur".format(tx))
        }
        for ((tx, rxs) in seen) {
            val key = "%03X".format(tx)
            if (tx in artefacts || key in data.ecus) continue
            val t = Ecu(key, Bus.Can11, tx, rxs[0], "kwp")
            at("ATST32")
            t.proto = detectProto(t)
            at("ATST19")
            data.ecus[t.key] = t
            ui.line("   0x%03X → 0x%03X (écart +0x%02X) · %s".format(tx, rxs[0], (rxs[0] - tx) and 0x7FF, t.proto.uppercase()))
        }
        data.flags["artefacts"] = artefacts.sorted().joinToString { "%03X".format(it) }
        data.progress["can11"] = next
        save(true)
    }

    /** Découverte BMW : demande sur 6F1 à l'adresse [target] (premier octet), réponses acceptées de 600 à 6FF commençant par F1. */
    private suspend fun probeBmw(target: Int, hexReq: String): Set<Int> {
        hdr(true)
        setProto(base11)
        if (aim != "bmw-range") {
            at("ATSH%03X".format(Explore.BMW_TX)); at("ATCRA"); at("ATCM700"); at("ATCF600"); at("ATFCSH%03X".format(Explore.BMW_TX))
            aim = "bmw-range"
        }
        ext(target)
        val req = Explore.bytes(hexReq)
        val (msgs, _) = Explore.reassemble(lines(hexReq, 3000), ext = true)
        return msgs.filter { (_, ms) -> ms.any { Explore.correspond(it, req) } }.keys
    }

    /**
     * Calculateurs BMW (adressage étendu, voir [Bus.Bmw]). Le moteur (adresse 12) d'abord : s'il ne répond pas, la voiture
     * n'utilise pas cet adressage et l'étape s'arrête là (une seule demande envoyée sur 6F1).
     */
    private suspend fun findBmw() {
        if (!e.isCan) { ui.line("Voiture hors CAN : étape sans objet"); return }
        if (!e.is11bit) { ui.line("Bus CAN 11 bits non accessible sur cette voiture : étape sans objet"); return }
        if (data.flags["bmw"] != null) { ui.line("✔ Déjà fait : ${data.ecus.values.count { it.bus == Bus.Bmw }} calculateur(s)"); return }
        hdr(true)
        setProto(base11)
        if (e.raw("ATCEA%02X".format(Explore.BMW_ENGINE), 4000).contains("?")) {
            ui.line("ℹ️ Ce boîtier ne gère pas l'adressage étendu BMW (AT CEA) : étape sautée")
            return
        }
        cea = -1 // réglé ci-dessus sans son contrôle de flux : [ext] refera les deux
        at("ATST32")
        // Ni DF (adresse fonctionnelle : tous les calculateurs répondraient), ni EF à FF (adresses des testeurs).
        val order = listOf(Explore.BMW_ENGINE) + (0x00..0xEE).filter { it != Explore.BMW_ENGINE && it != 0xDF }
        // Chaque calculateur est enregistré dès qu'il est trouvé : une recherche interrompue reprend à l'adresse suivante.
        val start = (data.progress["bmw"] ?: 0).coerceIn(0, order.size)
        fun found() = data.ecus.values.count { it.bus == Bus.Bmw }
        if (start in 1 until order.size) ui.line("↩️ Reprise à l'adresse 0x%02X : %d déjà trouvé(s)".format(order[start], found()))
        try {
            for (i in start until order.size) {
                val target = order[i]
                val rep = probeBmw(target, "3E00").ifEmpty { probeBmw(target, "1A80") }
                if (rep.isNotEmpty()) {
                    val rx = rep.min()
                    ui.line("🟢 BMW %02X → 0x%03X".format(target, rx))
                    // Enregistré même si l'exploration est arrêtée pendant la détection de son protocole.
                    withContext(NonCancellable) {
                        val t = Ecu("BMW%02X".format(target), Bus.Bmw, target, rx, "kwp")
                        t.proto = detectProto(t)
                        data.ecus[t.key] = t
                        data.progress["bmw"] = i + 1
                        save(true)
                        ui.line("   BMW %02X → 0x%03X · %s".format(target, rx, t.proto.uppercase()))
                    }
                } else if (i == 0) {
                    checkCar()
                    ui.line("Pas de réponse du moteur à l'adresse BMW 12 : voiture sans adressage BMW")
                    break
                }
                if (i % 16 == 15 || i == order.lastIndex) {
                    checkCar()
                    data.progress["bmw"] = i + 1
                    ui.detail("Adresse BMW 0x%02X · %d trouvée(s)".format(target, found()), (i + 1f) / order.size)
                    save()
                }
            }
        } finally {
            at("ATST32")
            ext(null)
            at("ATCRA")
            aim = null
        }
        val n = found()
        data.flags["bmw"] = n.toString()
        ui.line(if (n == 0) "✔ Aucun calculateur BMW" else "✔ $n calculateur(s) BMW")
    }

    /**
     * Mesures du moteur BMW : identifiants 22 4000 à 5FFF, la plage où les fiches de diagnostic du N54 (MSD80/MSD81)
     * et du N55 (MEVD17.2) rangent leurs mesures. Repris là où il s'est arrêté.
     */
    private suspend fun bmwEngineSweep() {
        val t = data.ecus["BMW%02X".format(Explore.BMW_ENGINE)]
        if (t == null) { ui.line("Aucun moteur BMW trouvé : étape sans objet"); return }
        ui.line("── ${t.label} : ${data.progress["22bmw:${t.key}"] ?: 0}/8192 déjà testés")
        sweep(t, 0x22, 0x2000, 2, "22bmw:${t.key}") { 0x4000 + it }
    }

    private suspend fun findCan29() {
        if (!e.isCan) { ui.line("Voiture hors CAN : étape sans objet"); return }
        if (data.flags["can29"] != null) { ui.line("✔ Déjà vérifié"); return }
        // Chaque calculateur est enregistré dès qu'il est trouvé : une recherche interrompue reprend à la cible suivante.
        val start = (data.progress["can29"] ?: 0).coerceIn(0, 0x100)
        fun found() = data.ecus.values.count { it.bus == Bus.Can29 }
        if (start in 1..0xFF) ui.line("↩️ Reprise à l'adresse 0x%02X : %d déjà trouvé(s)".format(start, found()))
        at("ATST19")
        try {
            for (target in start..0xFF) {
                if (target != 0xF1) { // adresse du testeur
                    val rep = probe29(target, "3E00").ifEmpty { probe29(target, "1001") }
                    // Enregistré même si l'exploration est arrêtée pendant la détection du protocole.
                    if (rep.isNotEmpty()) withContext(NonCancellable) {
                        for (rx in rep) {
                            val tx = 0x18DA00F1 or (target shl 8)
                            val t = Ecu("%08X".format(tx), Bus.Can29, tx, rx, "uds")
                            t.proto = detectProto(t)
                            data.ecus[t.key] = t
                            ui.line("🟢 29 bits : cible 0x%02X → 0x%08X · %s".format(target, rx, t.proto.uppercase()))
                        }
                        data.progress["can29"] = target + 1
                        save(true)
                    }
                }
                if (target % 16 == 15) {
                    checkCar()
                    data.progress["can29"] = target + 1
                    ui.detail("Cible 0x%02X".format(target), (target + 1) / 256f)
                    save()
                }
            }
        } finally {
            at("ATST32")
            setProto(vehicleProto)
            aim = null
        }
        val n = found()
        data.flags["can29"] = n.toString()
        ui.line(if (n > 0) "✔ $n calculateur(s) en 29 bits" else "✔ Rien en 29 bits")
    }

    /** Réveil d'un calculateur de la ligne K (rapide ISO 14230, ou lent à 5 bauds). */
    private suspend fun kInit(adr: Int, slowInit: Boolean): Pair<Boolean, String> {
        onK = true
        setProto(if (slowInit) "4" else "5")
        hdr(true)
        if (slowInit) at("ATIIA%02X".format(adr))
        at("ATSH81%02XF1".format(adr))
        aim = "${Bus.K}:$adr:$adr"
        val text = e.raw(if (slowInit) "ATSI" else "ATFI", 9000, keepInit = true).uppercase()
        return (text.contains("OK") && !text.contains("ERROR")) to text
    }

    /** Boîtier passé sur la ligne K par [kInit] : à remettre au protocole de la voiture avant toute demande CAN ou OBD ([offK]). */
    private var onK = false

    private suspend fun offK() { if (onK && !prepare()) throw CarSilent() }

    /** Réveille un calculateur de la ligne K déjà trouvé : nom du réveil qui marche, ou null. */
    private suspend fun wakeK(t: Ecu): String? {
        val adr = t.key.removePrefix("K").toInt(16)
        return if (kInit(adr, false).first) "rapide" else if (kInit(adr, true).first) "lent" else null
    }

    private val K_FIRST = listOf(0x40, 0x41, 0x60, 0x61, 0x10, 0x11, 0x28, 0x29, 0x58, 0x59, 0xC0, 0xC1, 0x18, 0x20, 0x30, 0x50, 0x70, 0x80, 0x48, 0x68)

    /**
     * Réveil lent (5 bauds) : en plus de [K_FIRST], les adresses de réveil du groupe VW (moteur 01, boîte 02, ABS 03, combiné 17,
     * passerelle 19, antidémarrage 25, confort 46). Ajoutées à la fin : une recherche interrompue reprend au même rang.
     */
    private val K_SLOW = K_FIRST + listOf(0x01, 0x02, 0x03, 0x17, 0x19, 0x25, 0x46).filter { it !in K_FIRST }

    /** Adresse de messages connue pour une adresse de réveil (VW : ABS MK60 03 → 28, moteur EDC16 01 → 10). */
    private val K_KNOWN_TARGET = mapOf(0x03 to 0x28, 0x01 to 0x10)

    /**
     * Calculateur réveillé (réveil lent) mais muet à son adresse de réveil : l'adresse qu'il attend dans l'en-tête des messages
     * peut être une autre, et il répond alors depuis celle-ci. Essaie l'adresse connue, puis les adresses courantes, avec
     * « 3E » (présence) et « 1A8A » (identification) ; toute réponse, même un refus, prouve qu'il écoute à cette adresse.
     * Renvoie (adresse des requêtes, adresse de réponse), ou null.
     */
    private suspend fun kTarget(adr: Int): Pair<Int, Int>? {
        val targets = (listOfNotNull(K_KNOWN_TARGET[adr]) + K_FIRST).filter { it != adr }.distinct()
        for ((i, target) in targets.withIndex()) {
            ui.detail("Recherche de l'adresse des messages de 0x%02X · 0x%02X (%d/%d)".format(adr, target, i + 1, targets.size), (i + 1f) / targets.size)
            at("ATSH81%02XF1".format(target))
            aim = "${Bus.K}:$target:probe"
            for (req in listOf("3E", "1A8A")) {
                val sid = Explore.bytes(req)[0]
                for (l in lines(req, 1500)) {
                    val (src, d) = Explore.kDecode(l) ?: continue
                    if (d.isEmpty()) continue
                    if (d[0] == sid + 0x40 || (d[0] == 0x7F && d.size >= 2 && d[1] == sid)) return target to src
                }
            }
        }
        return null
    }

    internal suspend fun findK() {
        val slowList = K_SLOW
        // Recherche déjà finie.
        if (data.flags["k"] != null && (data.progress["k_lent"] ?: slowList.size) >= slowList.size) {
            ui.line("✔ Déjà fait : ${data.ecus.values.count { it.bus == Bus.K }} calculateur(s)")
            return
        }
        val order = K_FIRST + (0x01..0xFF).filter { it !in K_FIRST && it != 0xF1 }
        try {
            // Lectures écourtées aux passages précédents (recherche finie au-delà de ce calculateur) : elles reprennent d'abord.
            for (t in data.ecus.values.filter { it.bus == Bus.K && (data.progress["kx:${it.key}"] ?: 0) < K_READS.size }) {
                wakeK(t)?.let { pass -> kRead(t, t.key.removePrefix("K").toInt(16), pass) }
            }
            for ((pass, slowInit, list) in listOf(Triple("rapide", false, order), Triple("lent", true, slowList))) {
                val key = "k_$pass"
                val first = data.progress[key] ?: 0
                for (i in first until list.size) {
                    val adr = list[i]
                    ui.detail("Réveil $pass 0x%02X · %d/%d".format(adr, i + 1, list.size), (i + 1f) / list.size)
                    val known = data.ecus["K%02X".format(adr)]
                    var heard = false
                    if (known == null) {
                        val (ok, text) = kInit(adr, slowInit)
                        if (!ok && i == first && text.contains("?")) { ui.line("Le boîtier ne sait pas réveiller la ligne K : étape sautée"); data.progress[key] = list.size; break }
                        if (ok) {
                            // Un calculateur répond : les silences d'avant étaient vrais.
                            heard = true
                            data.progress[key] = i
                            kExplore(adr, pass)
                        }
                    }
                    if (!heard && (i % 32 == 31 || i == list.lastIndex)) {
                        // Silence : contact toujours mis ? (avancement enregistré seulement une fois vérifié)
                        if (!prepare()) throw CarSilent()
                        heard = true
                    }
                    if (heard) data.progress[key] = i + 1
                    save()
                }
            }
            val left = data.ecus.values.filter { it.bus == Bus.K && (data.progress["kx:${it.key}"] ?: 0) < K_READS.size }
            if (left.isEmpty()) data.flags["k"] = data.ecus.values.count { it.bus == Bus.K }.toString() else cut = true
        } finally {
            // Retour au protocole de la voiture, réglages du modèle compris.
            if (onK) prepare()
        }
    }

    /** Calculateur trouvé sur la ligne K : identification, blocs, défauts (lecture seule). */
    private suspend fun kExplore(adr: Int, pass: String) {
        var t = Ecu("K%02X".format(adr), Bus.K, adr, adr, "kwp")
        var a = ask(t, "3E")
        if (a.state == AnswerState.Rien || a.state == AnswerState.Erreur) a = ask(t, "1A8A")
        if (a.state == AnswerState.Rien || a.state == AnswerState.Erreur) {
            // Réveil rapide : l'adresse de réveil est celle des messages, le silence veut dire faux positif.
            // Réveil lent : le calculateur a répondu au réveil, il peut attendre une autre adresse dans les messages.
            val found = if (pass == "lent") kTarget(adr) else null
            if (found == null) return // réveil sans conversation : faux positif
            // Même calculateur déjà trouvé par le réveil rapide à son adresse de messages : pas d'exploration en double.
            data.ecus.values.firstOrNull { it.bus == Bus.K && it.tx == found.first && it.rx == found.second }?.let {
                ui.line("ℹ️ Ligne K 0x%02X : c'est le calculateur ${it.label}, déjà exploré".format(adr)); return
            }
            t = Ecu(t.key, Bus.K, found.first, found.second, "kwp")
            ui.line("ℹ️ Ligne K 0x%02X : réveil à 0x%02X, messages à 0x%02X, réponses de 0x%02X".format(adr, adr, found.first, found.second))
        }
        data.ecus[t.key] = t
        ui.line("🟢 Ligne K 0x%02X répond (réveil %s)".format(adr, pass))
        kRead(t, adr, pass)
    }

    /** Lectures faites à chaque calculateur de la ligne K : identification, blocs de données, codes défaut. */
    private val K_READS = (0x80..0x9F).map { "1A%02X".format(it) } + (0x00..0xFF).map { "21%02X".format(it) } + listOf("1800FF00", "1802FF00")

    /**
     * Lectures d'un calculateur de la ligne K réveillé à [adr], reprises là où une exploration arrêtée les avait laissées
     * (avancement « kx:<calculateur> »). Session retombée sans nouveau réveil possible : le calculateur est laissé là.
     */
    private suspend fun kRead(t: Ecu, adr: Int, pass: String) {
        val key = "kx:${t.key}"
        val start = (data.progress[key] ?: 0).coerceIn(0, K_READS.size)
        if (start > 0) ui.line("↩️ Ligne K 0x%02X : reprise des lectures à %d/%d".format(adr, start, K_READS.size))
        var mute = 0
        for (i in start until K_READS.size) {
            val req = K_READS[i]
            val r = askSure(t, req)
            if (data.note(t.key, req, r) == "ok" && req.startsWith("1A")) {
                val body = r.payload.drop(2).toIntArray()
                if (Explore.isText(body)) ui.line("   $req → ${Explore.readable(body)}")
            }
            ExplorerData.UNREAD[r.state]?.let { missed(t, req, it) }
            if (r.state == AnswerState.Rien) {
                if (++mute >= 8 || i == K_READS.lastIndex) {
                    // Session retombée et pas de nouveau réveil : la suite au prochain lancement, qui repart avant le silence
                    // (sauf s'il était déjà reparti de là : ces demandes sont alors passées).
                    if (!kInit(adr, pass == "lent").first) {
                        data.progress[key] = if (i + 1 - mute > start) i + 1 - mute else i + 1
                        if (data.progress[key] == K_READS.size) return
                        ui.line("⚠️ ${t.label} ne répond plus : on passe au suivant (relancez pour reprendre)")
                        cut = true
                        return
                    }
                    mute = 0
                }
            } else mute = 0
            data.progress[key] = i + 1 - mute
            save()
        }
    }

    /** Réponse OBD attendue : redemandée une fois, puis la voiture est vérifiée avant de conclure qu'il n'y en a pas. */
    private suspend fun obdSure(hexReq: String): IntArray? = obdOne(hexReq) ?: obdOne(hexReq).also { if (it == null) checkCar() }

    private suspend fun obdModes() {
        for ((mode, label) in listOf(0x01 to "mesures temps réel", 0x09 to "infos véhicule", 0x06 to "résultats d'autotests")) {
            val supported = mutableListOf<Int>()
            var base = 0
            while (base <= 0xE0) {
                val p = obdSure("%02X%02X".format(mode, base)) ?: break
                if (p.size < 6) break
                val bits = (p[2].toLong() shl 24) or (p[3].toLong() shl 16) or (p[4].toLong() shl 8) or p[5].toLong()
                for (k in 0 until 32) if (bits and (1L shl (31 - k)) != 0L) supported += base + k + 1
                if (bits and 1L == 0L) break
                base += 0x20
            }
            val list = supported.filter { it % 0x20 != 0 }
            ui.line("Mode %02X (%s) : %d pris en charge".format(mode, label, list.size))
            for ((i, pid) in list.withIndex()) {
                val req = "%02X%02X".format(mode, pid)
                ui.detail("Mode %02X · PID %02X".format(mode, pid), (i + 1f) / list.size)
                val p = obdSure(req)
                if (p == null) { if ("OBD:$req" !in data.answers) data.unread["OBD:$req"] = "annoncée par la voiture, mais pas de réponse"; continue }
                data.note("OBD", req, Answer(AnswerState.Ok, p))
                val pidDef = Explore.PIDS[pid]
                val v = if (mode == 0x01 && pidDef?.f != null) Explore.decodeMode01(p, listOf(pid))[pidDef.name] else null
                ui.line("   $req " + (v?.let { "${pidDef!!.name} = ${"%.2f".format(it)} ${pidDef.unit}" } ?: Explore.hex(p.drop(1).toIntArray()).take(40)))
            }
        }
    }

    private suspend fun identification() {
        for (t in canEcus) {
            ui.line("── ${t.label} (${t.proto.uppercase()})")
            if (t.proto == "kwp") sweep(t, 0x1A, 0x100, 1, "1A:${t.key}")
            else sweep(t, 0x22, 0x100, 2, "22id:${t.key}") { 0xF100 + it }
        }
        val names = data.names()
        for ((k, n) in names) ui.line("📝 $k → $n")
    }

    private suspend fun kwpBlocks() {
        val list = blockEcus()
        if (list.isEmpty()) ui.line("Aucun calculateur KWP2000")
        for (t in list) { ui.line("── ${t.label}"); sweep(t, 0x21, 0x100, 1, "21:${t.key}") }
    }

    /**
     * Tous les identifiants 22 xxxx, en entier, sur chaque calculateur qui connaît le service 22 : les UDS, et les KWP2000
     * qui l'acceptent aussi. Reprise là où il s'est arrêté.
     */
    private suspend fun udsSweep() {
        // « non » : le calculateur a dit ne pas connaître le service. « muet » : silence, donc réessayé à chaque lancement.
        for (t in canEcus.filter { it.proto == "kwp" && it.key !in ExplorerData.UDS_SKIPPED && data.flags["s22:${it.key}"] !in setOf("oui", "non") }) {
            openSession(t)
            val got = listOf("22F190", "220101", "22F187").map { req -> askSure(t, req).also { record(t, req, it) } }
            val knows = got.any { it.ok || it.state == AnswerState.Attente || it.state == AnswerState.Incomplet || (it.nrc != null && it.nrc != 0x11) }
            if (!knows && got.none { it.nrc == 0x11 }) checkCar()
            data.flags["s22:${t.key}"] = if (knows) "oui" else if (got.any { it.nrc == 0x11 }) "non" else "muet"
            if (knows) ui.line("${t.label} (KWP2000) connaît aussi le service 22 : balayage complet")
            else if (data.flags["s22:${t.key}"] == "muet") ui.line("${t.label} : muet aux demandes 22 xxxx d'essai, pas de balayage complet")
        }
        val list = data.sweep22()
        if (list.isEmpty()) ui.line("Aucun calculateur ne connaît le service 22")
        // Identification 22 F1 xx des KWP2000 (hors du balayage complet ; celle des UDS est déjà faite à l'étape identification).
        for (t in list.filter { it.proto == "kwp" }) sweep(t, 0x22, 0x100, 2, "22id:${t.key}") { 0xF100 + it }
        for (t in list) {
            ui.line("── ${t.label} : ${data.progress["22:${t.key}"] ?: 0}/${Explore.UDS_TOTAL} déjà testés")
            sweep(t, 0x22, Explore.UDS_TOTAL, 2, "22:${t.key}") { Explore.udsAt(it) }
        }
    }

    /**
     * Identifiants 22 B000 à B0FF de chaque calculateur CAN, combiné d'abord (7C6 sur les Hyundai / Kia) : là où le
     * combiné range le kilométrage et le carburant (22 B002 sur d'autres Hyundai / Kia, pas encore vu sur la Picanto). Le combiné ne répond pas aux
     * identifiants qu'il ne connaît pas : le test de présence du service 22 peut le croire muet, il est donc balayé quand même.
     * Muet sur l'inconnu, il ne laisse aucun indice d'une réponse un peu lente : le boîtier l'attend donc deux fois plus
     * longtemps (une minute de plus en tout). Repris là où il s'est arrêté.
     */
    private suspend fun clusterB0() {
        val list = canEcus.filter { it.key !in ExplorerData.UDS_SKIPPED }.sortedBy { if (it.key == ExplorerData.CLUSTER) 0 else 1 }
        if (list.isEmpty()) { ui.line("Aucun calculateur CAN"); return }
        for (t in list) {
            ui.line("── ${t.label} : ${data.progress["22b0:${t.key}"] ?: 0}/256 déjà testés")
            longWait = t.key == ExplorerData.CLUSTER
            try {
                if (longWait) normalWait()
                sweep(t, 0x22, 0x100, 2, "22b0:${t.key}") { 0xB000 + it }
            } finally {
                longWait = false // après un raté du boîtier, sa remise à zéro rétablit aussi son délai
            }
            if (t.key == ExplorerData.CLUSTER) normalWait()
        }
    }

    private suspend fun memoryRead() {
        val formats = listOf<Pair<String, (Int, Int) -> String>>(
            "kwp 3 octets" to { a, n -> "23%06X%02X".format(a, n) },
            "uds 2+2" to { a, n -> "2324%04X%04X".format(a, n) },
            "uds 4+1" to { a, n -> "2314%08X%02X".format(a, n) },
            "uds 2+1" to { a, n -> "2312%04X%02X".format(a, n) },
        )
        for (t in canEcus) {
            if (data.flags["s23:${t.key}"].let { it != null && it != S23_MUTE && it != S23_UNREAD }) continue
            openSession(t)
            var verdict = S23_MUTE
            for ((name, f) in formats) {
                val a = askSure(t, f(0, 16))
                if (a.state in setOf(AnswerState.Attente, AnswerState.Occupe, AnswerState.Incomplet)) { verdict = S23_UNREAD; break }
                if (a.ok) { verdict = "🟢 OUVERT en $name → ${Explore.hex(a.payload.drop(1).toIntArray())}"; break }
                val nrc = a.nrc ?: continue
                if (nrc == 0x33) { verdict = "🔒 verrouillé (accès sécurisé requis)"; break }
                if (nrc == 0x11) { verdict = "service 23 inconnu de ce calculateur"; break }
                verdict = Explore.REFUSALS[nrc]?.first ?: "0x%02X".format(nrc)
            }
            if (verdict == S23_MUTE) checkCar()
            data.flags["s23:${t.key}"] = verdict
            ui.line("${t.label} : $verdict")
        }
    }

    /** Durée d'écoute de chaque tranche de 16 identifiants pour la carte du bus (réduite dans les tests). */
    internal var busWindowMs = 1200L

    internal suspend fun busMap() {
        if (!e.isCan || !e.is11bit) { ui.line("Bus CAN 11 bits non accessible sur cette voiture : étape sans objet"); return }
        if (data.flags["bus"] != null) { ui.line("✔ Déjà fait : ${data.bus.size} identifiants actifs"); return }
        ext(null) // l'adressage étendu filtrerait l'écoute (seules les trames commençant par F1 passeraient)
        setProto(base11)
        val ms = busWindowMs
        // Chaque tranche écoutée est enregistrée aussitôt : une écoute interrompue reprend à la tranche suivante,
        // et ses trames s'ajoutent au fichier de l'écoute interrompue.
        val start = (data.progress["bus"] ?: 0).coerceIn(0, 0x800) / 0x10 * 0x10
        val canDir = File(dir, "can")
        val csv = (if (start > 0) canDir.listFiles { f -> f.name.endsWith("_carto.csv") }?.maxByOrNull { it.name } else null)
            ?: File(canDir, "${stampFile()}_carto.csv").also { f -> runCatching { canDir.mkdirs(); f.writeText("id,hex\n") } }
        if (start in 0x010..0x7F0) ui.line("↩️ Reprise à l'adresse 0x%03X : %d déjà trouvé(s)".format(start, data.bus.size))
        var quiet = 0
        for (base in start until 0x800 step 0x10) {
            ui.detail("Écoute 0x%03X-0x%03X".format(base, base + 15), (base + 16) / 2048f)
            val frames = e.monitor(listOf((base until base + 0x10).toList() to ms)).toSortedMap()
            headers = false; aim = null
            for ((id, list) in frames) {
                data.bus[id] = BusId(list.size, Math.round(list.size / (ms / 1000.0) * 100) / 100.0, Explore.hex(list.last()))
                val moving = list.first().indices.filter { i -> list.map { it.getOrNull(i) }.toSet().size > 1 }
                ui.line("0x%03X  %.1f Hz  %s  bougent : %s".format(id, list.size / (ms / 1000.0), Explore.hex(list.last()), moving.joinToString(" ").ifEmpty { "—" }))
            }
            if (frames.isNotEmpty()) runCatching {
                csv.appendText(frames.entries.joinToString("") { (id, list) -> list.joinToString("") { "%03X,%s\n".format(id, Explore.hex(it)) } })
            }
            // Tranches muettes : l'avancement attend de savoir si la voiture répond toujours (contact coupé, tout paraît vide).
            quiet = if (frames.isEmpty()) quiet + 1 else 0
            if (quiet % 8 == 0 || base == 0x7F0) {
                if (quiet > 0) checkCar()
                data.progress["bus"] = base + 0x10
            }
            save()
        }
        data.flags["bus"] = data.bus.size.toString()
        ui.line("✔ ${data.bus.size} identifiants actifs sur le bus")
    }

    /** Instantané : tous les blocs constructeur + les références OBD, pour la corrélation. */
    private suspend fun snapshot(moment: String) {
        val blocks = data.dataBlocks().filter { data.ecus[it.first]?.bus != Bus.K }
        if (blocks.isEmpty()) { ui.line("Rien à relever pour l'instant (aucun bloc connu)"); return }
        val refs = LinkedHashMap<String, Double>()
        for (g in Explore.REFERENCE_GROUPS) refs += obdValues(g)
        if (refs.isEmpty()) checkCar()
        var mute = 0
        val values = LinkedHashMap<String, String>()
        val opened = HashSet<String>()
        var complete = false
        try {
            for ((c, req) in blocks) {
                val t = data.ecus.getValue(c)
                if (opened.add(c)) openSession(t)
                val a = ask(t, req)
                if (a.ok) { values["$c:$req"] = Explore.hex(a.payload); data.note(c, req, a) }
                mute = if (a.state == AnswerState.Rien || a.state == AnswerState.Erreur) mute + 1 else 0
                if (mute >= 10) { checkCar(); mute = 0 }
            }
            if (mute > 0) checkCar()
            complete = true
        } finally {
            // Relevé interrompu : les blocs déjà lus restent un instantané valable pour la corrélation.
            if (complete || values.isNotEmpty()) data.addSnapshot(Snapshot(ExplorerData.stamp(), moment, refs, values))
        }
        ui.line("✔ ${values.size} blocs relevés · ${data.history.size} instantané(s) pour la corrélation")
    }

    // ------------------------------------------------------------------ Enregistrement en roulant

    /**
     * Tourne en boucle : OBD de référence (2 requêtes par tour), blocs constructeur (4 découvertes + 3 relectures),
     * une tranche du bus. Tout est horodaté sur la même horloge, dans route/<date>/. S'arrête quand on le demande,
     * ou quand la voiture ne répond plus pendant 20 s (contact coupé).
     */
    suspend fun drive(version: String, vehicle: String): ExplorerEnd {
        val folder = stampFile()
        val out = File(dir, "route/$folder").apply { mkdirs() }
        val t0 = System.currentTimeMillis()
        fun t() = "%.3f".format(Locale.US, (System.currentTimeMillis() - t0) / 1000.0)

        // OBD : lecture groupée si elle marche, sinon PID par PID ; on ne garde que ce qui répond.
        ui.step(1, 2, "Préparation de l'enregistrement")
        val groups = mutableListOf<List<Int>>()
        val seenPids = HashSet<Int>()
        for (g in Explore.DRIVE_GROUPS) {
            if (e.isCan) {
                val p = obdOne("01" + g.joinToString("") { "%02X".format(it) })
                if (p != null && Explore.decodeMode01(p, g).size >= g.count { Explore.PIDS[it]?.f != null }) { groups += g; seenPids += g; continue }
            }
            for (pid in g) if (pid !in seenPids && obdOne("01%02X".format(pid))?.let { Explore.decodeMode01(it, listOf(pid)) }?.isNotEmpty() == true) { groups += listOf(pid); seenPids += pid }
        }
        val names = Explore.DRIVE_GROUPS.flatten().mapNotNull { Explore.PIDS[it]?.name }.distinct().sorted()
        if (groups.isEmpty()) ui.line("⚠️ Aucune mesure OBD ne répond : on continue avec le bus et les blocs")

        val kwp = blockEcus()
        val rotation = data.dataBlocks().filter { data.ecus[it.first]?.bus != Bus.K }.toMutableList()
        val known = rotation.toMutableSet()
        val refused = (data.flags["refus_21"] ?: "").split(',').filter { it.isNotBlank() }.toMutableSet()
        // Recherche des blocs 21 xx : reprend où le trajet précédent (ou le balayage à l'arrêt) s'est arrêté.
        val from = kwp.associate { it.key to maxOf(data.progress["21:${it.key}"] ?: 0, data.progress["21route:${it.key}"] ?: 0) }
        val again = data.unread.keys.map { it.substringBefore(':') to it.substringAfter(':') }.filter { (c, req) -> req.startsWith("21") && kwp.any { it.key == c } }
        val discover = ArrayDeque(again + (0x00..0xFF).flatMap { i -> kwp.filter { i >= from.getValue(it.key) }.map { it.key to "21%02X".format(i) } }
            .filter { it !in known && it !in again && "${it.first}:${it.second}" !in refused })
        for (t in kwp) openSession(t)
        val mute = HashMap<String, Int>()

        // Bus : tranches actives connues, sinon découvertes au premier tour.
        val busOk = e.isCan && e.is11bit
        val active = data.bus.keys.map { it and 0x7F0 }.toSortedSet().toMutableList()
        val slices = if (!busOk) mutableListOf() else active.ifEmpty { (0x000 until 0x800 step 0x10).toMutableList() }
        var discoveringBus = busOk && active.isEmpty()

        val fObd = File(out, "obd.csv").bufferedWriter()
        val fDiag = File(out, "diag.csv").bufferedWriter()
        val fBus = File(out, "bus.csv").bufferedWriter()
        fObd.write((listOf("t", "hex") + names).joinToString(",") + "\n")
        fDiag.write("t,calc,req,hex\n")
        fBus.write("t,fenetre_s,id,hex\n")
        data.drives += folder
        ui.step(2, 2, "Enregistrement en roulant")
        ui.line("📝 route/$folder · OBD : ${groups.size} requêtes par tour · blocs connus : ${rotation.size}")
        for (t in kwp) from.getValue(t.key).let { n ->
            if (n >= 0x100) ui.line("✔ ${t.label} : tous les blocs 21 xx déjà testés")
            else if (n > 0) ui.line("↪️ ${t.label} : recherche des blocs reprise à 21 %02X".format(n))
        }

        var end = ExplorerEnd.DriveCarSilent
        val lastRefs = LinkedHashMap<String, Double>()
        val lastBlocks = LinkedHashMap<String, String>()
        var nObd = 0; var nDiag = 0; var nBus = 0; var nNew = 0
        var iObd = 0; var iRot = 0; var iBus = 0; var fails = 0
        var lastAnswer = clock()
        var restarted = false
        var lastSnap = System.currentTimeMillis()
        var lastFlush = System.currentTimeMillis()
        /** Réponse à une demande de bloc pendant le trajet : enregistrée, nouveau bloc ajouté à la relecture, inexistant écarté. */
        suspend fun handle(t: Ecu, c: String, req: String, a: Answer) {
            if (a.ok) {
                lastAnswer = clock(); restarted = false
                fDiag.write("${t()},$c,$req,${Explore.hex(a.payload)}\n")
                data.note(c, req, a)
                lastBlocks["$c:$req"] = Explore.hex(a.payload)
                nDiag++
                mute[c] = 0
                if (known.add(c to req)) { rotation += c to req; nNew++; ui.line("🆕 $c:$req découvert en roulant") }
            } else if (a.nrc?.let { it in setOf(0x11, 0x12, 0x31) } == true) {
                refused += "$c:$req" // n'existe pas : on n'y revient plus
                mute[c] = 0
            } else if (a.state == AnswerState.Rien || a.state == AnswerState.Erreur) {
                val m = (mute[c] ?: 0) + 1
                mute[c] = if (m >= 10) { openSession(t); 0 } else m // session retombée ?
            }
        }
        try {
            while (true) {
                try {
                    // 1) OBD : deux requêtes par tour, à tour de rôle
                    repeat(minOf(2, groups.size)) {
                        val g = groups[iObd++ % groups.size]
                        val p = if (g.size > 1) obdOne("01" + g.joinToString("") { "%02X".format(it) }) else obdOne("01%02X".format(g[0]))
                        val v = p?.let { Explore.decodeMode01(it, g) }.orEmpty()
                        if (v.isNotEmpty()) {
                            lastAnswer = clock(); restarted = false
                            lastRefs += v
                            fObd.write((listOf(t(), Explore.hex(p!!)) + names.map { n -> v[n]?.let { "%.3f".format(Locale.US, it) } ?: "" }).joinToString(",") + "\n")
                            nObd++
                        }
                    }
                    // 2) Diagnostic : 4 découvertes + 3 relectures par tour
                    // Les découvertes ne quittent la file qu'une fois la demande faite : un raté de liaison ne fait rien sauter.
                    val batch = mutableListOf<Pair<Pair<String, String>, Boolean>>()
                    discover.take(4).forEach { batch += it to true }
                    repeat(3) { if (rotation.isNotEmpty()) batch += rotation[iRot++ % rotation.size] to false }
                    for ((pair, fresh) in batch) {
                        val (c, req) = pair
                        if (fresh) {
                            // Demande faite (ou calculateur disparu) : on retient où en est la recherche, pour le prochain trajet.
                            val t = data.ecus[c]
                            val a = t?.let { ask(it, req) }
                            // Réponse pas lue : le bloc existe sans doute, il sera redemandé au prochain balayage ou trajet.
                            if (t != null && a != null) ExplorerData.UNREAD[a.state]?.let { data.note(c, req, a); missed(t, req, it) }
                            discover.removeFirst()
                            data.progress["21route:$c"] = maxOf(data.progress["21route:$c"] ?: 0, req.substring(2).toInt(16) + 1)
                            if (t != null && a != null) handle(t, c, req, a)
                            continue
                        }
                        val t = data.ecus[c] ?: continue
                        val a = ask(t, req)
                        handle(t, c, req, a)
                    }
                    // 3) Bus : une tranche de 16 identifiants par tour
                    if (slices.isNotEmpty()) {
                        val base = slices[iBus++ % slices.size]
                        val ms = if (discoveringBus) 400L else 800L
                        val start = t()
                        ext(null)
                        val frames = e.monitor(listOf((base until base + 0x10).toList() to ms))
                        headers = false; aim = null
                        for ((id, list) in frames) for (d in list) { fBus.write("$start,${ms / 1000.0},%03X,%s\n".format(id, Explore.hex(d))); nBus++ }
                        if (discoveringBus) {
                            if (frames.isEmpty()) { slices.remove(base); iBus-- }
                            if (iBus >= slices.size) discoveringBus = false // 1er tour fini : on garde les tranches actives
                        }
                    }
                    fails = 0
                } catch (c: CancellationException) {
                    throw c
                } catch (x: IOException) {
                    // Un raté Bluetooth ne doit pas tuer le trajet.
                    fails++
                    if (fails >= 12) { ui.line("❌ Liaison perdue pour de bon : enregistrement arrêté"); end = ExplorerEnd.DriveLinkLost; break }
                    if (fails % 2 == 0) runCatching { prepare(); kwp.forEach { openSession(it) } }
                    delay(pauseMs)
                    continue
                }
                val now = System.currentTimeMillis()
                if (clock() - lastAnswer > 20_000 && !restarted) {
                    // Contact coupé, ou boîtier redémarré (baisse de tension au démarrage du moteur) qui a perdu ses réglages : une remise en route le dit.
                    restarted = true
                    val back = try { prepare().also { ok -> if (ok) for (t in kwp) openSession(t) } } catch (x: IOException) { false }
                    if (back) { lastAnswer = clock(); continue }
                }
                if (clock() - lastAnswer > 20_000) { ui.line("⏹ La voiture ne répond plus depuis 20 s (contact coupé ?) : enregistrement terminé"); break }
                if (now - lastSnap > 10_000 && lastRefs.isNotEmpty() && lastBlocks.isNotEmpty()) {
                    data.addSnapshot(Snapshot(ExplorerData.stamp(), "route", LinkedHashMap(lastRefs), LinkedHashMap(lastBlocks)))
                    lastBlocks.clear()
                    lastSnap = now
                }
                if (now - lastFlush > 15_000) {
                    fObd.flush(); fDiag.flush(); fBus.flush()
                    data.flags["refus_21"] = refused.sorted().joinToString(",")
                    save(true)
                    lastFlush = now
                }
                ui.detail("%.1f min · OBD %d · blocs %d (+%d nouveaux) · bus %d · %s".format((now - t0) / 60000.0, nObd, nDiag, nNew, nBus,
                    lastRefs["vitesse"]?.let { "%.0f km/h".format(it) } ?: ""))
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { fObd.close() }; runCatching { fDiag.close() }; runCatching { fBus.close() }
                data.flags["refus_21"] = refused.sorted().joinToString(",")
                ui.line("💾 ${"%.1f".format((System.currentTimeMillis() - t0) / 60000.0)} min : $nObd lectures OBD, $nDiag blocs ($nNew découverts), $nBus trames bus")
                finish(version, vehicle)
            }
        }
        return end
    }

    /**
     * Horloge (ms) du silence de la voiture, qui s'arrête quand le téléphone dort : au réveil, un trajet ne doit pas passer
     * pour « 20 s sans réponse ». Remplacée dans les tests.
     */
    internal var clock: () -> Long = { System.nanoTime() / 1_000_000 }

    private fun stampFile() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    /** Vitesse actuelle (km/h), ou null si la voiture ne répond pas. */
    suspend fun speed(): Double? = obdValues(listOf(0x0D), grouped = false)["vitesse"]
}
