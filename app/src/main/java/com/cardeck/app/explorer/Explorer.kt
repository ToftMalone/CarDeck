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

    /**
     * Atelier : affiche la consigne et attend la réponse de l'utilisateur. Sans écran (tests) : la position est prise aussitôt,
     * et l'atelier s'arrête après la première analyse.
     */
    suspend fun await(p: WorkshopPrompt): WorkshopAction = if (p.findings != null) WorkshopAction.Finish else WorkshopAction.Ready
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
    /** Marque du profil du véhicule : les recherches propres à une marque (BMW, Hyundai / Kia) ne se font que pour elle. */
    private val brand: String = "",
) {
    private val file get() = File(dir, "decouvertes.json")

    /** Profil BMW : adressage étendu BMW (6F1) et mesures du moteur BMW. Jamais essayés sur une autre marque. */
    private val bmw get() = brand.equals("BMW", ignoreCase = true)

    /** Profil Hyundai ou Kia : adresses, blocs et décodages connus de ces marques ([HyundaiKia]). */
    private val hk get() = HyundaiKia.concerns(brand)

    init {
        // Gardée avec les découvertes : le rapport s'en sert (décodages connus de la marque).
        if (brand.isNotBlank()) data.flags["marque"] = brand
    }
    private var headers: Boolean? = null
    private var aim: String? = null
    private var proto = ""
    private var fast = true
    private val slow = HashSet<String>()
    private var lastSave = 0L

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
        vehicleProto = e.protocolNum.lastOrNull()?.toString() ?: "6"
        proto = vehicleProto
        headers = false
        aim = null
        cea = null
        // Contrôle de flux : « envoie tout, 5 ms entre trames » (les longs blocs saturent sinon le Bluetooth).
        at("ATFCSD300005"); at("ATFCSM1"); at("ATAL")
        return ok
    }

    private suspend fun lines(cmd: String, timeout: Long = 5000, keepInit: Boolean = false): List<String> =
        e.raw(cmd, timeout, keepInit).lines().map { it.trim() }.filter { it.isNotEmpty() }

    private suspend fun at(c: String) { e.raw(c, 4000) }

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
            for (l in lines(hexReq, 4000)) {
                val (src, d) = Explore.kDecode(l) ?: continue
                // Réponse attendue de l'adresse du calculateur, qui n'est pas toujours celle des requêtes (voir [kTarget]).
                if (src != t.rx || d.isEmpty()) continue
                if (d[0] == req[0] + 0x40) return Answer(AnswerState.Ok, d)
                if (d[0] == 0x7F && d.size >= 3 && d[1] == req[0] && d[2] != 0x78) return Answer(AnswerState.Refus, d)
            }
            return Answer(AnswerState.Rien)
        }
        val quick = fast && hexReq !in slow
        val l = lines(hexReq + if (quick) "1" else "")
        if (quick && l == listOf("?")) {
            // Boîtier qui ne connaît pas le suffixe « 1 » (réponse rapide) : on continue en mode normal.
            fast = false
            ui.line("ℹ️ Ce boîtier ne gère pas la réponse rapide : mode normal (plus lent)")
            return ask(t, hexReq)
        }
        if (l.any { x -> Explore.ELM_ERRORS.any { x.contains(it) } }) return Answer(AnswerState.Erreur)
        val (msgs, missed) = Explore.reassemble(l, t.bus == Bus.Can29, t.bus == Bus.Bmw)
        val a = Explore.classify(msgs, t.rx, req)
        if (quick && (t.rx in missed || (a.state in setOf(AnswerState.Attente, AnswerState.Rien) && msgs[t.rx].orEmpty().isNotEmpty()))) {
            // En réponse rapide, certains boîtiers rendent la main après la 1re trame d'un long message : on relit en mode normal.
            slow += hexReq
            delay(300)
            return ask(t, hexReq)
        }
        if (t.rx in missed && a.state == AnswerState.Rien) return Answer(AnswerState.Incomplet)
        return a
    }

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
        return if (a.ok || (a.nrc != null && a.nrc != 0x11)) "uds" else "kwp"
    }

    // ------------------------------------------------------------------ Balayage générique

    /**
     * Balaye [count] identifiants d'un calculateur (identifiant n = [idAt]), avec reprise ([key] = avancement)
     * et sans jamais bloquer : 20 silences de suite → réouverture de session, sinon calculateur suivant.
     */
    private suspend fun sweep(t: Ecu, service: Int, count: Int, width: Int, key: String, limit: Int? = null, idAt: (Int) -> Int = { it }): Int {
        val start = minOf(data.progress[key] ?: 0, count)
        val end = if (limit != null) minOf(count, start + limit) else count
        if (start >= end) { ui.line("   ✔ ${t.label} : déjà terminé"); return 0 }
        openSession(t)
        var found = 0
        var mute = 0
        val t0 = System.currentTimeMillis()
        for (n in start until end) {
            val req = "%02X%0${width * 2}X".format(service, idAt(n))
            val a = ask(t, req)
            when (data.note(t.key, req, a)) {
                "ok" -> { found++; ui.line("🟢 ${t.label} $req → ${Explore.hex(a.payload).chunked(2).joinToString(" ").take(48)}") }
                "refus!" -> ui.line("🟠 ${t.label} $req existe mais refuse : ${data.refusals["${t.key}:$req"]}")
            }
            mute = if (a.state == AnswerState.Rien || a.state == AnswerState.Erreur) mute + 1 else 0
            if (mute >= 20) {
                data.progress[key] = maxOf(0, n - 19)
                save(true)
                delay(pauseMs)
                // Session retombée, ou calculateur qui se tait sur ce qu'il ne connaît pas et ignore l'ouverture de session
                // (Hyundai / Kia) : on continue tant qu'il répond encore.
                if (!openSession(t).ok && !alive(t)) { ui.line("⚠️ ${t.label} ne répond plus : on passe au suivant (relancez pour reprendre)"); return found }
                mute = 0
            }
            val done = n - start + 1
            if (done % 25 == 0 || n == end - 1) {
                data.progress[key] = n + 1
                save()
                val rate = done * 1000.0 / maxOf(1, System.currentTimeMillis() - t0)
                val left = (end - n - 1) / maxOf(rate, 0.01) / 60
                ui.detail("${t.label} · $req · ${n + 1}/$count · ${"%.1f".format(rate)}/s · reste ${"%.0f".format(left)} min · trouvés $found", (n + 1f - start) / (end - start))
            }
        }
        data.progress[key] = end
        save(true)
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
            if (a.ok || a.state == AnswerState.Refus) return true
        }
        return false
    }

    /** Pause avant de vérifier qu'un calculateur muet répond encore (réduite dans les tests). */
    internal var pauseMs = 1000L

    private val canEcus get() = data.ecus.values.filter { it.bus != Bus.K }

    /**
     * Calculateurs interrogés en blocs 21 xx : ceux en KWP2000, ceux qui ont déjà répondu à un bloc 21 xx (classés UDS
     * mais qui en donnent aussi), et chez Hyundai / Kia tous, leurs mesures étant dans ces blocs.
     */
    private fun blockEcus() = canEcus.filter { t -> hk || t.proto == "kwp" || data.answers.keys.any { it.startsWith("${t.key}:21") } }

    // ------------------------------------------------------------------ Balayage à l'arrêt

    suspend fun stationary(version: String, vehicle: String) {
        val steps = buildList<Pair<String, suspend () -> Unit>> {
            add("Codes défaut avant le balayage" to { faults("avant") })
            // Recherches propres à une marque : seulement si le profil du véhicule est de cette marque.
            if (bmw) {
                add("Calculateurs BMW (adressage étendu)" to { findBmw() })
                add("Mesures du moteur BMW" to { bmwEngineSweep() })
            }
            add("Calculateurs CAN 11 bits" to { findCan11() })
            if (hk) add("Calculateurs Hyundai / Kia connus" to { hyundaiKia() })
            add("Calculateurs CAN 29 bits" to { findCan29() })
            add("Calculateurs sur la ligne K" to { findK() })
            add("Mesures OBD standard" to { obdModes() })
            add("Identification des calculateurs" to { identification() })
            add("Relevé des blocs (début)" to { snapshot("début") })
            add("Blocs de données constructeur (KWP)" to { kwpBlocks() })
            add("Identifiants UDS (tranche de 10 000)" to { udsSweep() })
            add("Lecture mémoire (service 23)" to { memoryRead() })
            add("Cartographie du bus CAN" to { busMap() })
            add("Relevé des blocs (fin)" to { snapshot("fin") })
            add("Codes défaut après le balayage" to { faults("apres") })
        }
        try {
            for ((i, s) in steps.withIndex()) {
                ui.step(i + 1, steps.size, s.first)
                ui.detail(null)
                try {
                    s.second()
                } catch (c: CancellationException) {
                    throw c
                } catch (x: IOException) {
                    ui.line("⚠️ ${x.message} : remise à zéro du boîtier")
                    if (!runCatching { prepare() }.getOrDefault(false)) { ui.line("❌ Le boîtier ou la voiture ne répond plus : relancez, l'exploration reprendra ici."); break }
                }
                save(true)
            }
        } finally {
            withContext(NonCancellable) { finish(version, vehicle) }
        }
    }

    /** Écrit les découvertes et le rapport. */
    suspend fun finish(version: String, vehicle: String, rows: List<Map<String, Double>> = emptyList()) {
        decodeDrives()
        save(true)
        runCatching { File(dir, "RAPPORT.md").writeText(data.report(vehicle, version, rows)) }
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

    private suspend fun faults(moment: String) {
        if (moment == "avant") data.faults.remove("apres")
        // Rempli au fur et à mesure : une lecture interrompue garde les codes déjà lus.
        val res = LinkedHashMap<String, String>()
        data.faults[moment] = res
        for ((mode, label) in listOf("03" to "mémorisés", "07" to "en attente", "0A" to "permanents")) {
            for ((id, p) in obd(mode)) {
                res["OBD $label %X".format(id)] = Explore.hex(p.drop(1).toIntArray())
                ui.line("OBD $label 0x%X → %s".format(id, Explore.hex(p.drop(1).toIntArray())))
            }
        }
        for (t in canEcus) {
            openSession(t)
            val a = ask(t, if (t.proto == "kwp") "1800FF00" else "1902FF")
            if (a.ok) { res[t.key] = Explore.hex(a.payload.drop(1).toIntArray()); ui.line("${t.label} → ${res[t.key]?.take(48)}") }
        }
    }

    private suspend fun findCan11() {
        if (!e.isCan) { ui.line("Voiture hors CAN : étape sans objet"); return }
        if (data.flags["can11"] != null) { ui.line("✔ Déjà fait : ${data.ecus.values.count { it.bus == Bus.Can11 }} calculateur(s)"); return }
        // Chaque calculateur est enregistré dès qu'il est trouvé ([commitCan11]) : une recherche interrompue garde
        // ses réponses (data.can11Seen) et reprend à l'adresse suivante.
        val seen = data.can11Seen
        val start = (data.progress["can11"] ?: 0x600).coerceIn(0x600, 0x800)
        if (start in 0x601..0x7FF) ui.line("↩️ Reprise à l'adresse 0x%03X : %d déjà trouvé(s)".format(start, data.ecus.values.count { it.bus == Bus.Can11 }))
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
                    val rep = probe11(tx, "3E00").ifEmpty { probe11(tx, "1001") }.ifEmpty { probe11(tx, "1081") }
                    if (rep.isNotEmpty()) {
                        seen[tx] = rep.sorted()
                        knownRx += rep
                        ui.line("🟢 0x%03X → %s".format(tx, rep.sorted().joinToString { "0x%03X".format(it) }))
                        // Enregistré même si l'exploration est arrêtée pendant la détection de son protocole.
                        withContext(NonCancellable) { commitCan11(next = tx + 1) }
                    }
                }
                data.progress["can11"] = tx + 1
                if (tx % 16 == 15) {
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

    /**
     * Hyundai / Kia ([HyundaiKia]) : les adresses de diagnostic de la marque sont interrogées directement avec les demandes
     * auxquelles ces calculateurs répondent (bloc 21 01…), car beaucoup se taisent sur celles de la recherche CAN 11 bits.
     * Puis, sur chaque calculateur CAN 11 bits, les blocs et identifiants déjà vus sur ces marques ; enfin les mesures
     * déjà décodées, affichées à côté des mêmes mesures en OBD standard. Reprise là où elle s'est arrêtée.
     */
    private suspend fun hyundaiKia() {
        if (!e.isCan || !e.is11bit) { ui.line("Bus CAN 11 bits non accessible sur cette voiture : étape sans objet"); return }
        fun found() = data.ecus.values.count { t -> t.bus == Bus.Can11 && HyundaiKia.ADDRESSES.any { it.first == t.tx } }
        if (data.flags["hk"] != null) {
            ui.line("✔ Déjà fait : ${found()} calculateur(s)")
            showDecoded()
            return
        }
        val list = HyundaiKia.ADDRESSES
        val start = (data.progress["hk"] ?: 0).coerceIn(0, list.size)
        try {
            for (i in start until list.size) {
                val (tx, name) = list[i]
                ui.detail("Adresses Hyundai / Kia connues · 0x%03X · %d/%d".format(tx, i + 1, list.size), (i + 1f) / list.size)
                if (data.ecus.values.none { it.bus == Bus.Can11 && it.tx == tx }) {
                    var rep = emptySet<Int>()
                    for (req in HyundaiKia.PROBES) {
                        rep = probe11(tx, req)
                        if (rep.isNotEmpty()) break
                    }
                    // Enregistré même si l'exploration est arrêtée pendant la détection de son protocole.
                    if (rep.isNotEmpty()) withContext(NonCancellable) {
                        val rx = if (tx + 8 in rep) tx + 8 else rep.min()
                        data.can11Seen[tx] = rep.sorted()
                        val t = Ecu("%03X".format(tx), Bus.Can11, tx, rx, "kwp")
                        t.proto = detectProto(t)
                        data.ecus[t.key] = t
                        data.progress["hk"] = i + 1
                        save(true)
                        ui.line("🟢 0x%03X → 0x%03X · %s · %s".format(tx, rx, name ?: "Adresse connue Hyundai / Kia", t.proto.uppercase()))
                    }
                }
                data.progress["hk"] = i + 1
                save()
            }
        } finally {
            aim = null
        }
        for (t in canEcus.filter { it.bus == Bus.Can11 }) {
            ui.line("── ${t.label} · blocs et identifiants connus Hyundai / Kia")
            sweep(t, 0x21, HyundaiKia.BLOCKS.size, 1, "21hk:${t.key}") { HyundaiKia.BLOCKS[it] }
            sweep(t, 0x22, HyundaiKia.DIDS.size, 2, "22hk:${t.key}") { HyundaiKia.DIDS[it] }
        }
        data.flags["hk"] = found().toString()
        ui.line("✔ ${found()} calculateur(s) aux adresses Hyundai / Kia")
        showDecoded()
    }

    /** Mesures Hyundai / Kia déjà décodées ([HyundaiKia.FIELDS]), relues maintenant, à côté des mêmes mesures en OBD standard. */
    private suspend fun showDecoded() {
        val blocks = HyundaiKia.FIELDS.keys.filter { data.ecus[it.substringBefore(':')] != null }
        if (blocks.isEmpty()) return
        val refs = obdValues(HyundaiKia.OBD_REFERENCES)
        for (key in blocks) {
            val ecu = key.substringBefore(':')
            val req = key.substringAfter(':')
            val t = data.ecus.getValue(ecu)
            val a = ask(t, req)
            if (!a.ok) continue
            data.note(ecu, req, a)
            for ((f, v) in HyundaiKia.decode(key, a.payload)) ui.line(HyundaiKia.line(f, v, f.obd?.let { refs[it] }))
        }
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
                    ui.line("Pas de réponse du moteur à l'adresse BMW 12 : voiture sans adressage BMW")
                    break
                }
                data.progress["bmw"] = i + 1
                if (i % 16 == 15) {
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
                data.progress["can29"] = target + 1
                if (target % 16 == 15) {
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
        setProto(if (slowInit) "4" else "5")
        hdr(true)
        if (slowInit) at("ATIIA%02X".format(adr))
        at("ATSH81%02XF1".format(adr))
        aim = "${Bus.K}:$adr:$adr"
        val text = e.raw(if (slowInit) "ATSI" else "ATFI", 9000, keepInit = true).uppercase()
        return (text.contains("OK") && !text.contains("ERROR")) to text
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

    /**
     * Réveil lent : [K_SLOW], et chez Hyundai / Kia toutes les autres adresses ensuite (leurs calculateurs d'habitacle peuvent
     * être sur la ligne K). Ajoutées à la fin : une recherche interrompue reprend au même rang.
     */
    private val kSlow get() = if (hk) K_SLOW + (0x01..0xFF).filter { it !in K_SLOW && it != 0xF1 } else K_SLOW

    internal suspend fun findK() {
        val slowList = kSlow
        // Recherche déjà finie (une exploration Hyundai / Kia d'une version précédente reprend au réveil lent des autres adresses).
        if (data.flags["k"] != null && (data.progress["k_lent"] ?: slowList.size) >= slowList.size) {
            ui.line("✔ Déjà fait : ${data.ecus.values.count { it.bus == Bus.K }} calculateur(s)")
            return
        }
        val order = K_FIRST + (0x01..0xFF).filter { it !in K_FIRST && it != 0xF1 }
        try {
            for ((pass, slowInit, list) in listOf(Triple("rapide", false, order), Triple("lent", true, slowList))) {
                val key = "k_$pass"
                val first = data.progress[key] ?: 0
                for (i in first until list.size) {
                    val adr = list[i]
                    ui.detail("Réveil $pass 0x%02X · %d/%d".format(adr, i + 1, list.size), (i + 1f) / list.size)
                    val known = data.ecus["K%02X".format(adr)]
                    if (known != null) {
                        // Déjà trouvé : ses lectures reprennent là où une exploration arrêtée les avait laissées.
                        if ((data.progress["kx:${known.key}"] ?: 0) < K_READS.size && kInit(adr, slowInit).first) kRead(known, adr, pass)
                        data.progress[key] = i + 1
                        continue
                    }
                    val (ok, text) = kInit(adr, slowInit)
                    if (!ok && i == first && text.contains("?")) { ui.line("Le boîtier ne sait pas réveiller la ligne K : étape sautée"); data.progress[key] = list.size; break }
                    if (ok) kExplore(adr, pass)
                    data.progress[key] = i + 1
                    save()
                }
            }
            data.flags["k"] = data.ecus.values.count { it.bus == Bus.K }.toString()
        } finally {
            // Retour au protocole de la voiture, réglages du modèle compris.
            prepare()
        }
    }

    /** Calculateur trouvé sur la ligne K : identification, blocs, défauts (lecture seule). */
    private suspend fun kExplore(adr: Int, pass: String) {
        var t = Ecu("K%02X".format(adr), Bus.K, adr, adr, "kwp")
        var a = ask(t, "3E")
        if (a.state == AnswerState.Rien) a = ask(t, "1A8A")
        if (a.state == AnswerState.Rien) {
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
            val r = ask(t, req)
            if (data.note(t.key, req, r) == "ok" && req.startsWith("1A")) {
                val body = r.payload.drop(2).toIntArray()
                if (Explore.isText(body)) ui.line("   $req → ${Explore.readable(body)}")
            }
            data.progress[key] = i + 1
            save()
            if (r.state == AnswerState.Rien) {
                if (++mute >= 8) {
                    mute = 0
                    if (!kInit(adr, pass == "lent").first) { data.progress[key] = K_READS.size; break } // session retombée et pas de nouveau réveil
                }
            } else mute = 0
        }
    }

    private suspend fun obdModes() {
        for ((mode, label) in listOf(0x01 to "mesures temps réel", 0x09 to "infos véhicule", 0x06 to "résultats d'autotests")) {
            val supported = mutableListOf<Int>()
            var base = 0
            while (base <= 0xE0) {
                val p = obdOne("%02X%02X".format(mode, base)) ?: break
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
                val p = obdOne(req) ?: continue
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

    private suspend fun udsSweep() {
        val list = canEcus.filter { it.proto == "uds" && it.key !in ExplorerData.UDS_SKIPPED }
        if (list.isEmpty()) ui.line("Aucun calculateur UDS à balayer")
        for (t in list) {
            ui.line("── ${t.label} : ${data.progress["22:${t.key}"] ?: 0}/${Explore.UDS_TOTAL} déjà testés")
            sweep(t, 0x22, Explore.UDS_TOTAL, 2, "22:${t.key}", limit = 10_000) { Explore.udsAt(it) }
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
            if (data.flags["s23:${t.key}"] != null) continue
            openSession(t)
            var verdict = "aucun format accepté"
            for ((name, f) in formats) {
                val a = ask(t, f(0, 16))
                if (a.ok) { verdict = "🟢 OUVERT en $name → ${Explore.hex(a.payload.drop(1).toIntArray())}"; break }
                val nrc = a.nrc ?: continue
                if (nrc == 0x33) { verdict = "🔒 verrouillé (accès sécurisé requis)"; break }
                if (nrc == 0x11) { verdict = "service 23 inconnu de ce calculateur"; break }
                verdict = Explore.REFUSALS[nrc]?.first ?: "0x%02X".format(nrc)
            }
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
        for (base in start until 0x800 step 0x10) {
            ui.detail("Écoute 0x%03X-0x%03X".format(base, base + 15), (base + 16) / 2048f)
            val frames = e.monitor(listOf((base until base + 0x10).toList() to ms)).toSortedMap()
            headers = false; aim = null
            for ((id, list) in frames) {
                data.bus[id] = BusId(list.size, Math.round(list.size / (ms / 1000.0) * 100) / 100.0, Explore.hex(list.last()))
                val moving = list.first().indices.filter { i -> list.map { it.getOrNull(i) }.toSet().size > 1 }
                ui.line("0x%03X  %.1f Hz  %s  bougent : %s".format(id, list.size / (ms / 1000.0), Explore.hex(list.last()), moving.joinToString(" ").ifEmpty { "—" }))
                // Trames connues du bus moteur Hyundai / Kia : leurs grandeurs principales, à confirmer sur la voiture.
                if (hk) for (v in HyundaiKia.busValues(id, list.last())) ui.line(HyundaiKia.busLine(id, v))
            }
            if (frames.isNotEmpty()) runCatching {
                csv.appendText(frames.entries.joinToString("") { (id, list) -> list.joinToString("") { "%03X,%s\n".format(id, Explore.hex(it)) } })
            }
            data.progress["bus"] = base + 0x10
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
        val values = LinkedHashMap<String, String>()
        val opened = HashSet<String>()
        var complete = false
        try {
            for ((c, req) in blocks) {
                val t = data.ecus.getValue(c)
                if (opened.add(c)) openSession(t)
                val a = ask(t, req)
                if (a.ok) { values["$c:$req"] = Explore.hex(a.payload); data.note(c, req, a) }
            }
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
    suspend fun drive(version: String, vehicle: String) {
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
        val discover = ArrayDeque((0x00..0xFF).flatMap { i -> kwp.map { it.key to "21%02X".format(i) } }.filter { it !in known && "${it.first}:${it.second}" !in refused })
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

        val rows = ArrayList<Map<String, Double>>()
        val lastRefs = LinkedHashMap<String, Double>()
        val lastBlocks = LinkedHashMap<String, String>()
        var nObd = 0; var nDiag = 0; var nBus = 0; var nNew = 0
        var iObd = 0; var iRot = 0; var iBus = 0; var fails = 0
        var lastAnswer = System.currentTimeMillis()
        var lastSnap = System.currentTimeMillis()
        var lastFlush = System.currentTimeMillis()
        try {
            while (true) {
                try {
                    // 1) OBD : deux requêtes par tour, à tour de rôle
                    repeat(minOf(2, groups.size)) {
                        val g = groups[iObd++ % groups.size]
                        val p = if (g.size > 1) obdOne("01" + g.joinToString("") { "%02X".format(it) }) else obdOne("01%02X".format(g[0]))
                        val v = p?.let { Explore.decodeMode01(it, g) }.orEmpty()
                        if (v.isNotEmpty()) {
                            lastAnswer = System.currentTimeMillis()
                            lastRefs += v
                            rows += v
                            if (rows.size > 60_000) rows.subList(0, 10_000).clear()
                            fObd.write((listOf(t(), Explore.hex(p!!)) + names.map { n -> v[n]?.let { "%.3f".format(Locale.US, it) } ?: "" }).joinToString(",") + "\n")
                            nObd++
                        }
                    }
                    // 2) Diagnostic : 4 découvertes + 3 relectures par tour
                    val batch = mutableListOf<Pair<String, String>>()
                    repeat(4) { discover.removeFirstOrNull()?.let { batch += it } }
                    repeat(3) { if (rotation.isNotEmpty()) batch += rotation[iRot++ % rotation.size] }
                    for ((c, req) in batch) {
                        val t = data.ecus[c] ?: continue
                        val a = ask(t, req)
                        if (a.ok) {
                            lastAnswer = System.currentTimeMillis()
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
                    if (fails >= 12) { ui.line("❌ Liaison perdue pour de bon : enregistrement arrêté"); break }
                    if (fails % 2 == 0) runCatching { prepare(); kwp.forEach { openSession(it) } }
                    delay(1000)
                    continue
                }
                val now = System.currentTimeMillis()
                if (now - lastAnswer > 20_000) { ui.line("⏹ La voiture ne répond plus depuis 20 s (contact coupé ?) : enregistrement terminé"); break }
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
                finish(version, vehicle, rows)
            }
        }
    }

    // ------------------------------------------------------------------ Recherche du cliquetis

    /** Calculateur moteur : 7E0 (CAN 11 bits) ou 18DA10F1 (29 bits), ajouté aux découvertes s'il n'y est pas encore. */
    private suspend fun engineEcu(): Ecu? {
        if (!e.isCan) return null
        val t = if (e.is11bit) Ecu("7E0", Bus.Can11, 0x7E0, 0x7E8, "kwp") else Ecu("18DA10F1", Bus.Can29, 0x18DA10F1, 0x18DAF110, "uds")
        data.ecus[t.key]?.let { return it }
        t.proto = detectProto(t)
        data.ecus[t.key] = t
        return t
    }

    /**
     * Recherche du cliquetis, en roulant : mesures OBD utiles (régime, charge, avance, pression d'admission, papillon, vitesse)
     * et blocs de données du moteur, lus le plus vite possible (pas d'écoute du bus, demandes adressées au seul moteur).
     * Puis classement des octets qui se comportent comme un retard d'allumage dû au cliquetis ([KnockAnalysis]).
     * Tout dans cliquetis/<date>/ : mesures.csv, blocs.csv, candidats.csv, ANALYSE.md.
     */
    suspend fun knock(version: String, vehicle: String) {
        val folder = stampFile()
        val out = File(dir, "cliquetis/$folder").apply { mkdirs() }
        val t0 = System.currentTimeMillis()
        fun secs() = (System.currentTimeMillis() - t0) / 1000.0

        ui.step(1, 3, "Calculateur moteur")
        val engine = engineEcu() ?: run { ui.line("❌ Recherche possible seulement sur une voiture en CAN (la plupart depuis 2008)"); return }
        ui.line("🔧 Moteur : ${engine.label} (${engine.proto.uppercase()})")
        // Blocs du moteur : ceux déjà découverts ; sinon, en KWP, balayage rapide des blocs 21xx (une seule fois, repris s'il est coupé).
        if (data.dataBlocks(engine.key).isEmpty() && engine.proto == "kwp") {
            ui.step(2, 3, "Recherche des blocs du moteur")
            sweep(engine, 0x21, 0x100, 1, "21:${engine.key}")
        }
        val blocks = data.dataBlocks(engine.key).map { it.second }
        if (blocks.isEmpty()) {
            ui.line("❌ Aucun bloc de données du moteur connu : lancez d'abord un balayage à l'arrêt, puis relancez la recherche")
            return
        }
        openSession(engine)

        // Mesures OBD : demandées directement au moteur, groupées si possible (sinon diffusées, une par une).
        val pids = listOf(0x0C, 0x04, 0x0E, 0x0B, 0x11, 0x0D)
        val groupReq = "01" + pids.joinToString("") { "%02X".format(it) }
        var direct = ask(engine, groupReq).let { a -> a.ok && Explore.decodeMode01(a.payload, pids).size >= 4 }
        suspend fun measure(): Map<String, Double> =
            if (direct) ask(engine, groupReq).takeIf { it.ok }?.let { Explore.decodeMode01(it.payload, pids) }.orEmpty()
            else obdValues(pids)

        val fM = File(out, "mesures.csv").bufferedWriter()
        val fB = File(out, "blocs.csv").bufferedWriter()
        val cols = listOf("regime", "charge_calculee", "avance_allumage", "pression_admission", "position_papillon", "vitesse")
        fM.write((listOf("t") + cols).joinToString(",") + "\n")
        fB.write("t,calc,req,hex\n")
        data.knocks += folder
        ui.step(3, 3, "Enregistrement : faites des reprises en charge")
        ui.line("💥 cliquetis/$folder · ${blocks.size} bloc(s) du moteur · mesures ${if (direct) "adressées au moteur" else "diffusées"}")
        ui.line("👉 Moteur chaud : plusieurs reprises franches en 3e ou 4e, de 1 500 à 4 000 tr/min, en sécurité. Arrêtez quand c'est fait.")

        val obdRows = ArrayList<KnockAnalysis.Obd>()
        val blockRows = ArrayList<KnockAnalysis.Block>()
        // Le cliquetis dure une ou deux secondes : le bloc principal du moteur (le plus grand, 21 00 sur la Swift Sport) est lu
        // à chaque tour ; les autres blocs qui bougent, à tour de rôle ; ceux qui restent figés, de loin en loin ; et en charge,
        // le bloc principal seul, pour en avoir le plus possible au moment où le cliquetis peut se produire.
        val main = blocks.firstOrNull { it == "2100" } ?: blocks.maxByOrNull { data.answers["${engine.key}:$it"]?.hex?.length ?: 0 } ?: blocks.first()
        val others = blocks.filter { it != main }
        val seen = HashMap<String, MutableSet<String>>()
        fun moving(req: String) = (seen[req]?.size ?: 0) > 1 || data.answers["${engine.key}:$req"]?.changed == true
        var iLive = 0; var iFrozen = 0; var round = 0
        var mainLoaded = 0
        var fails = 0; var pulls = 0; var wasLoaded = false
        ui.line("⚡ Bloc $main lu à chaque tour, et seul pendant les reprises en charge")
        var lastAnswer = System.currentTimeMillis()
        var lastFlush = System.currentTimeMillis()
        var mute = 0
        try {
            while (true) {
                try {
                    val v = measure()
                    var loadedNow = false
                    if (v.isNotEmpty()) {
                        lastAnswer = System.currentTimeMillis()
                        val o = KnockAnalysis.Obd(secs(), v["regime"], v["charge_calculee"], v["avance_allumage"], v["pression_admission"])
                        if (obdRows.size < 200_000) obdRows += o
                        val loaded = KnockAnalysis.isLoaded(o)
                        loadedNow = loaded
                        if (loaded && !wasLoaded) { pulls++; ui.line("🔥 Reprise en charge n°$pulls") }
                        wasLoaded = loaded
                        fM.write((listOf("%.3f".format(Locale.US, o.t)) + cols.map { c -> v[c]?.let { "%.2f".format(Locale.US, it) } ?: "" }).joinToString(",") + "\n")
                        ui.detail(
                            "%.1f min · %s tr/min · charge %s %% · avance %s° · reprises en charge : %d · lectures du moteur en charge : %d".format(
                                Locale.FRANCE, secs() / 60, v["regime"]?.let { "%.0f".format(it) } ?: "—", v["charge_calculee"]?.let { "%.0f".format(it) } ?: "—",
                                v["avance_allumage"]?.let { "%.1f".format(Locale.FRANCE, it) } ?: "—", pulls, mainLoaded,
                            ),
                        )
                    }
                    round++
                    val reqs = ArrayList<String>(2)
                    reqs += main
                    if (!loadedNow && others.isNotEmpty()) {
                        val live = others.filter { moving(it) }
                        val frozen = others.filter { !moving(it) }
                        // Un bloc figé tous les 8 tours (il pourrait ne bouger qu'en charge), sinon un bloc qui bouge.
                        when {
                            frozen.isNotEmpty() && round % 8 == 0 -> reqs += frozen[iFrozen++ % frozen.size]
                            live.isNotEmpty() -> reqs += live[iLive++ % live.size]
                        }
                    }
                    for (req in reqs) {
                        val a = ask(engine, req)
                        if (a.ok) {
                            lastAnswer = System.currentTimeMillis()
                            mute = 0
                            val hex = Explore.hex(a.payload)
                            seen.getOrPut(req) { HashSet() }.let { if (it.size < 4) it += hex }
                            if (req == main && loadedNow) mainLoaded++
                            fB.write("%.3f,${engine.key},$req,$hex\n".format(Locale.US, secs()))
                            if (blockRows.size < 200_000) blockRows += KnockAnalysis.Block(secs(), "${engine.key}:$req", a.payload.drop(Explore.echoSize(req)).toIntArray())
                            data.note(engine.key, req, a)
                        } else if (++mute >= 10) {
                            openSession(engine) // session retombée ?
                            mute = 0
                        }
                    }
                    fails = 0
                } catch (c: CancellationException) {
                    throw c
                } catch (x: IOException) {
                    fails++
                    if (fails >= 12) { ui.line("❌ Liaison perdue pour de bon : enregistrement arrêté"); break }
                    if (fails % 2 == 0) runCatching { prepare(); openSession(engine); direct = false }
                    delay(1000)
                    continue
                }
                val now = System.currentTimeMillis()
                if (now - lastAnswer > 20_000) { ui.line("⏹ La voiture ne répond plus depuis 20 s (contact coupé ?) : enregistrement terminé"); break }
                if (now - lastFlush > 15_000) { fM.flush(); fB.flush(); save(true); lastFlush = now }
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { fM.close() }; runCatching { fB.close() }
                val r = KnockAnalysis.analyze(obdRows, blockRows)
                val minutes = secs() / 60
                runCatching { File(out, "ANALYSE.md").writeText(KnockAnalysis.report(r, vehicle, version, minutes, folder)) }
                runCatching { File(out, "candidats.csv").writeText(KnockAnalysis.candidatesCsv(r)) }
                ui.line("💾 ${"%.1f".format(Locale.FRANCE, minutes)} min : ${r.obdSamples} mesures, ${r.blockSamples} blocs, ${r.pulls} reprise(s) en charge")
                if (r.candidates.isEmpty()) ui.line("🔍 Aucun octet candidat pour l'instant (voir ANALYSE.md)")
                else r.candidates.take(3).forEach { c -> ui.line("🎯 Candidat ${c.key} position ${c.index} : écarté ${"%.0f".format(c.loaded * 100)} % du temps en charge") }
                finish(version, vehicle)
            }
        }
    }

    // ------------------------------------------------------------------ Atelier de décodage (à l'arrêt)

    /** Durée d'écoute des trames du bus à chaque position de l'atelier (réduite dans les tests). */
    internal var workshopBusMs = 600L

    /**
     * Atelier de décodage, voiture à l'arrêt ([Workshop]) : à chaque position demandée, deux relevés à la suite des blocs
     * constructeur et des mesures OBD déjà connus, et une écoute des trames actives du bus. La vitesse est contrôlée avant chaque
     * position : si la voiture roule, l'atelier s'arrête (en roulant, c'est l'enregistrement en roulant qui s'en charge).
     * Les pistes sont écrites dans atelier/<date>_<commande>/ et gardées pour le rapport. Renvoie le message de fin.
     */
    suspend fun workshop(s: WorkshopScenario, version: String, vehicle: String): String {
        val blocks = data.dataBlocks().filter { data.ecus[it.first]?.bus != Bus.K }
        val pids = data.answers.keys.filter { it.startsWith("OBD:01") && it.length == 8 }.mapNotNull { it.substring(6).toIntOrNull(16) }.filter { it % 0x20 != 0 }
        val busIds = if (e.isCan && e.is11bit) data.bus.keys.toList() else emptyList()
        if (blocks.isEmpty() && busIds.isEmpty() && pids.isEmpty()) {
            return "Rien à lire pour l'instant : lancez d'abord un balayage à l'arrêt, il trouve les blocs des calculateurs et les trames du bus."
        }
        val first = speed() ?: return "Aucun calculateur ne répond : mettez le contact (moteur tournant de préférence)."
        if (first > 0) return WORKSHOP_MOVING

        val folder = "${stampFile()}_${s.id}"
        val readings = ArrayList<Workshop.Reading>()
        val t0 = System.currentTimeMillis()
        val slices = busIds.groupBy { it and 0x7F0 }.toSortedMap().values.toList()
        var grouped = e.isCan
        var message: String? = null
        /** Sources identiques dans tous les relevés d'un tour complet : elles ne suivent pas la commande, elles ne sont plus relues. */
        val still = HashSet<String>()

        /** Tout ce que l'atelier sait lire, une fois ; [bus] : avec l'écoute des trames. */
        suspend fun read(bus: Boolean, pass: Int): Map<String, List<IntArray>> {
            val out = LinkedHashMap<String, MutableList<IntArray>>()
            val opened = HashSet<String>()
            val todo = blocks.filter { (c, req) -> "$c:$req" !in still }
            val work = todo.size + 1 + if (bus) slices.size else 0
            for ((i, b) in todo.withIndex()) {
                val (c, req) = b
                val t = data.ecus[c] ?: continue
                if (pass == 0 && opened.add(c)) openSession(t)
                ui.detail("Lecture ${pass + 1}/2 · $c:$req · gardez la position", (i + 1f) / work)
                val a = ask(t, req)
                if (a.ok) { out.getOrPut("$c:$req") { mutableListOf() } += a.payload.drop(Explore.echoSize(req)).toIntArray(); data.note(c, req, a) }
            }
            // Mesures OBD : par six si le boîtier et la voiture le permettent, sinon une par une.
            val obd = pids.filter { "OBD:01%02X".format(it) !in still }
            val left = obd.toMutableList()
            if (grouped) for (g in obd.chunked(6)) {
                val parts = obdOne("01" + g.joinToString("") { "%02X".format(it) })?.let { Workshop.splitMode01(it) }
                if (parts == null || !parts.keys.containsAll(g)) { grouped = false; break }
                for ((pid, d) in parts) { out.getOrPut("OBD:01%02X".format(pid)) { mutableListOf() } += d; left -= pid }
            }
            for (pid in left) obdOne("01%02X".format(pid))?.takeIf { it.size > 2 && it[1] == pid }?.let { out.getOrPut("OBD:01%02X".format(pid)) { mutableListOf() } += it.drop(2).toIntArray() }
            if (bus) for ((i, ids) in slices.withIndex()) {
                ui.detail("Écoute du bus 0x%03X · gardez la position".format(ids.first() and 0x7F0), (todo.size + i + 2f) / work)
                ext(null)
                val frames = e.monitor(listOf(ids to workshopBusMs))
                headers = false; aim = null
                for ((id, list) in frames) out.getOrPut("bus:%03X".format(id)) { mutableListOf() } += list
            }
            return out
        }

        ui.line("🧪 ${s.label} · ${blocks.size} bloc(s), ${pids.size} mesure(s) OBD, ${busIds.size} trame(s) du bus")
        var steps = 0
        try {
            var cycle = 0
            work@ while (true) {
                for ((k, st) in s.sequence.withIndex()) {
                    val total = (cycle + 1) * s.sequence.size
                    steps = cycle * s.sequence.size + k + 1
                    // Consigne, puis contrôles : voiture à l'arrêt (sinon fin de l'atelier), moteur coupé si la commande l'exige.
                    var warning: String? = null
                    while (true) {
                        ui.step(steps, total, s.states[st])
                        ui.detail(null)
                        if (ui.await(WorkshopPrompt(s, st, steps, total, warning = warning)) != WorkshopAction.Ready) break@work
                        val v = speed()
                        if (v == null) { message = "La voiture ne répond plus : relancez l'atelier, contact mis."; break@work }
                        if (v > 0) { message = WORKSHOP_MOVING; break@work }
                        if (s.engineOff && (obdValues(listOf(0x0C), grouped = false)["regime"] ?: 0.0) >= 300) {
                            warning = "Moteur tournant : coupez-le en laissant le contact mis, puis reprenez la position."
                            ui.line("⚠️ $warning")
                            continue
                        }
                        break
                    }
                    for (pass in 0..1) readings += Workshop.Reading(st, System.currentTimeMillis() - t0, read(bus = pass == 0, pass = pass))
                    ui.line("✔ ${s.states[st]} : relevé")
                }
                cycle++
                for (key in readings.flatMap { it.values.keys }.toSet()) {
                    val all = readings.flatMap { it.values[key].orEmpty() }
                    if (all.size >= 2 && all.all { it.contentEquals(all[0]) }) still += key
                }
                val found = Workshop.analyze(s, readings)
                ui.line(if (found.isEmpty()) "🔍 Aucune piste pour l'instant" else "🎯 ${found.size} piste(s) · la meilleure : ${Workshop.source(found[0].key, data.names())} · ${Workshop.where(found[0])}")
                ui.step(steps, steps, s.label)
                ui.detail(null)
                if (ui.await(WorkshopPrompt(s, -1, steps, steps, found)) != WorkshopAction.More) break
            }
        } finally {
            withContext(NonCancellable) {
                if (readings.isNotEmpty()) {
                    val found = Workshop.analyze(s, readings)
                    val out = File(dir, "atelier/$folder")
                    runCatching {
                        out.mkdirs()
                        File(out, "releves.csv").writeText(Workshop.csv(s, readings))
                        val date = SimpleDateFormat("dd/MM/yyyy 'à' HH:mm", Locale.FRANCE).format(Date())
                        File(out, "RESULTATS.md").writeText(Workshop.markdown(s, readings, found, data.names(), vehicle, version, date))
                    }
                    data.workshops.removeAll { it.folder == folder }
                    data.workshops += WorkshopRun(folder, s.id, s.label, s.states, readings.size, found)
                    ui.line("💾 atelier/$folder : ${readings.size} relevés, ${found.size} piste(s)")
                }
                finish(version, vehicle)
            }
        }
        return message ?: when {
            readings.isEmpty() -> "Atelier arrêté avant le premier relevé."
            else -> "Atelier terminé : les pistes sont dans les résultats (touchez « Partager les résultats » pour le détail)."
        }
    }

    private fun stampFile() = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())

    companion object {
        /** Fin de l'atelier quand la voiture roule : il se fait à l'arrêt, l'enregistrement en roulant prend le relais. */
        const val WORKSHOP_MOVING = "🚗 La voiture roule : l'atelier se fait à l'arrêt. En roulant, « Lancer l'exploration » fait l'enregistrement en roulant."
    }

    /** Vitesse actuelle (km/h), ou null si la voiture ne répond pas. */
    suspend fun speed(): Double? = obdValues(listOf(0x0D), grouped = false)["vitesse"]
}
