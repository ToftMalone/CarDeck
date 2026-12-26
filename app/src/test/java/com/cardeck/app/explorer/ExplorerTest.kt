package com.cardeck.app.explorer

import com.cardeck.app.obd.Elm327
import com.cardeck.app.obd.ObdTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Trames ISO-TP (en-têtes affichés) d'une réponse [payload] du calculateur [rx]. */
private fun frames(rx: String, payload: String): String {
    val b = payload.split(" ").filter { it.isNotEmpty() }
    if (b.size <= 7) return "$rx %02X ".format(b.size) + b.joinToString(" ")
    val out = mutableListOf("$rx 1%01X %02X ".format(b.size shr 8, b.size and 0xFF) + b.take(6).joinToString(" "))
    var seq = 1
    for (chunk in b.drop(6).chunked(7)) out += "$rx 2%01X ".format(seq++ and 0x0F) + chunk.joinToString(" ")
    return out.joinToString("\r")
}

private fun text(s: String) = s.map { "%02X".format(it.code) }.joinToString(" ")

/** Calculateur factice : réponses aux requêtes (charge utile, sans PCI). */
private class FakeEcu(val rx: String, val answers: Map<String, String>, val unknown: (String) -> String?)

/** Trame en adressage BMW : adresse du testeur (F1) en premier octet, puis le message (une seule trame). */
private fun bmwFrame(rx: String, payload: String): String {
    val b = payload.split(" ").filter { it.isNotEmpty() }
    require(b.size <= 6)
    return "$rx F1 %02X ".format(b.size) + b.joinToString(" ")
}

/**
 * Voiture factice façon Swift : calculateurs à +0x10 (sauf le moteur), KWP et UDS. Calculateurs « BMWxx » : adressage BMW
 * (demandes sur 6F1, adresse réglée par AT CEA). [bus] : trames vues pendant l'écoute (ATMA).
 */
private class FakeCar(private val ecus: Map<String, FakeEcu>, private val broadcast: Map<String, String>, private val bus: String = "") : ObdTransport {
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    override suspend fun open() {}
    val sent = mutableListOf<String>()
    /** Commande pendant laquelle on touche « Arrêter » (une seule fois). */
    var stopAt: String? = null
    /** Adresses BMW interrogées par une demande de présence (3E00). */
    val bmwProbes = mutableListOf<Int>()
    /** Contact coupé : le boîtier répond toujours, la voiture plus. [offAt] : commande pendant laquelle il est coupé. */
    var off = false
    var offAt: String? = null
    /** Commande pendant laquelle le boîtier redémarre : réglages perdus, en-têtes masqués jusqu'au prochain ATH1. */
    var rebootAt: String? = null
    private var bare = false
    /** Commandes auxquelles le boîtier ne répond pas (raté de la liaison). */
    var fails: (String) -> Boolean = { false }
    /** Boîtier conforme à sa notice : ATFCSM1 refusé (« ? ») tant que l'adresse et les données du contrôle de flux ne sont pas réglées. */
    var strictFlow = true
    /** Boîtier qui, en réponse rapide, rend la main après la première trame d'un long message. */
    var cutQuick = false
    private var flowHeader: String? = null
    private var flowData = false
    private var flowCustom = false
    private var header = "7DF"
    private var cea: Int? = null

    /** Réponse longue coupée après sa première trame si le contrôle de flux ne part pas vers le calculateur [tx]. */
    private fun flow(tx: String, rx: String, text: String): String {
        val to = if (flowCustom) flowHeader else "%03X".format(rx.toInt(16) - 8)
        return if (to == tx) text else text.substringBefore('\r')
    }

    override suspend fun send(data: ByteArray) {
        val cmd = String(data).trim()
        sent += cmd
        if (cmd == stopAt) { stopAt = null; throw CancellationException("Arrêter") }
        if (cmd == offAt) { offAt = null; off = true }
        if (cmd == rebootAt) { rebootAt = null; header = "7DF"; flowHeader = null; flowData = false; flowCustom = false; bare = true }
        if (cmd == "ATH1") bare = false
        if (fails(cmd)) throw IOException("Écriture BLE sans réponse")
        val r = when {
            cmd == "ATZ" -> { header = "7DF"; cea = null; flowHeader = null; flowData = false; flowCustom = false; "ELM327 v1.5" }
            cmd.startsWith("ATFCSH") -> { flowHeader = cmd.removePrefix("ATFCSH"); "OK" }
            cmd.startsWith("ATFCSD") -> { flowData = true; "OK" }
            cmd == "ATFCSM1" -> if (strictFlow && (flowHeader == null || !flowData)) "?" else { flowCustom = true; "OK" }
            cmd == "ATDPN" -> "A6"
            cmd == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            cmd == "ATFI" || cmd == "ATSI" -> "BUS INIT: ...ERROR"
            cmd == "ATMA" -> if (off) "" else bus
            cmd.startsWith("ATSH") -> { header = cmd.removePrefix("ATSH"); "OK" }
            cmd.startsWith("ATCEA") -> { cea = cmd.removePrefix("ATCEA").takeIf { it.isNotEmpty() }?.toInt(16); "OK" }
            cmd.startsWith("AT") -> "OK"
            off -> "NO DATA"
            else -> {
                val quick = cmd.length % 2 == 1
                val req = if (quick) cmd.dropLast(1) else cmd
                val r = when (header) {
                    "7DF" -> broadcast[req]?.let { if (bare) it else frames("7E8", it) } ?: "NO DATA"
                    "6F1" -> cea?.let { a ->
                        if (req == "3E00") bmwProbes += a
                        ecus["BMW%02X".format(a)]?.let { e -> (e.answers[req] ?: e.unknown(req))?.let { bmwFrame(e.rx, it) } }
                    } ?: "NO DATA"
                    else -> ecus[header]?.let { e -> (e.answers[req] ?: e.unknown(req))?.let { if (bare) it else flow(header, e.rx, frames(e.rx, it)) } } ?: "NO DATA"
                }
                if (quick && cutQuick) r.substringBefore('\r') else r
            }
        }
        incoming.trySend("$r\r\r>".toByteArray())
    }
    override fun close() {}
}

/**
 * Voiture à ligne K façon VW : l'ABS se réveille en 5 bauds à 0x03 mais n'écoute que les messages adressés à 0x28 et répond
 * depuis 0x28 (piège connu de l'ABS MK60). Le réveil rapide ne marche pour personne.
 */
private class FakeKCar : ObdTransport {
    override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
    override suspend fun open() {}
    val sent = mutableListOf<String>()
    /** Commande pendant laquelle on touche « Arrêter » (une seule fois). */
    var stopAt: String? = null
    private var iia = 0x33
    private var target = 0x33
    private var awake = false
    private fun k(src: Int, payload: String): String {
        val d = payload.split(" ").filter { it.isNotEmpty() }.map { it.toInt(16) }
        val o = listOf(0x80 or d.size, 0xF1, src) + d
        return (o + (o.sum() and 0xFF)).joinToString(" ") { "%02X".format(it) }
    }
    override suspend fun send(data: ByteArray) {
        val cmd = String(data).trim()
        sent += cmd
        if (cmd == stopAt) { stopAt = null; throw CancellationException("Arrêter") }
        val r = when {
            cmd == "ATZ" -> "ELM327 v1.5"
            cmd == "ATDPN" -> "A6"
            cmd == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            cmd.startsWith("ATIIA") -> { iia = cmd.removePrefix("ATIIA").toInt(16); "OK" }
            cmd.startsWith("ATSH81") -> { target = cmd.substring(6, 8).toInt(16); "OK" }
            cmd == "ATFI" -> { awake = false; "BUS INIT: ...ERROR" }
            cmd == "ATSI" -> if (iia == 0x03) { awake = true; "BUS INIT: ...OK" } else { awake = false; "BUS INIT: ...ERROR" }
            cmd.startsWith("AT") -> "OK"
            cmd.startsWith("0100") -> "41 00 BE 3F A8 13" // contact mis
            awake && target == 0x28 -> when {
                cmd == "3E" -> k(0x28, "7E")
                cmd == "1A8A" -> k(0x28, "5A 8A " + text("MK60"))
                cmd.startsWith("1A") -> k(0x28, "7F 1A 12")
                cmd == "2101" -> k(0x28, "61 01 0A 0B 0C")
                cmd.startsWith("21") -> k(0x28, "7F 21 12")
                cmd.startsWith("18") -> k(0x28, "58 00")
                else -> "NO DATA"
            }
            else -> "NO DATA"
        }
        incoming.trySend("$r\r\r>".toByteArray())
    }
    override fun close() {}
}

private class NoUi : ExplorerListener {
    val lines = mutableListOf<String>()
    val steps = mutableListOf<String>()
    override fun step(index: Int, total: Int, name: String) { steps += name }
    override fun detail(text: String?, progress: Float?) {}
    override fun line(text: String) { lines += text }
}

class ExplorerTest {
    @Test fun reassemblageVerifieLesSequences() {
        val ok = listOf("7E8 10 0A 62 F1 90 41 42 43", "7E8 21 44 45 46 47 00 00 00")
        val (m, missed) = Explore.reassemble(ok)
        assertEquals("62F190414243444546 47".replace(" ", ""), Explore.hex(m.getValue(0x7E8)[0]))
        assertTrue(missed.isEmpty())
        // Trame 1 perdue : le message est écarté, pas recollé avec un trou.
        val (m2, missed2) = Explore.reassemble(listOf("7E8 10 14 62 F1 90 41 42 43", "7E8 22 44 45 46 47 48 49 4A"))
        assertTrue(m2[0x7E8].isNullOrEmpty())
        assertTrue(0x7E8 in missed2)
        // 29 bits
        val (m3, _) = Explore.reassemble(listOf("18 DA F1 10 03 7E 00 00"), wide = true)
        assertEquals("7E0000", Explore.hex(m3.getValue(0x18DAF110)[0]))
    }

    @Test fun reassemblageAdressageBmw() {
        // Adressage étendu BMW : F1 (le testeur) en premier octet, retiré avant le recollage ; une trame sans lui est ignorée.
        val (m, missed) = Explore.reassemble(listOf("612 F1 05 62 44 02 00 98", "612 05 62 44 02 00 98 00 00"), ext = true)
        assertEquals(listOf("6244020098"), m.getValue(0x612).map { Explore.hex(it) })
        assertTrue(missed.isEmpty())
        val (m2, _) = Explore.reassemble(listOf("612 F1 10 08 62 40 2B 01 02", "612 F1 21 03 04 05 00 00"), ext = true)
        assertEquals("62402B0102030405", Explore.hex(m2.getValue(0x612)[0]))
        assertEquals("BMW 12", Ecu("BMW12", Bus.Bmw, 0x12, 0x612, "uds").label)
    }

    @Test fun reponseTardiveEcartee() {
        val req = Explore.bytes("22F187")
        assertTrue(Explore.correspond(Explore.bytes("62F18731"), req))
        assertTrue(!Explore.correspond(Explore.bytes("62F19031"), req)) // réponse à la requête précédente
        assertTrue(Explore.correspond(Explore.bytes("7F2231"), req))
        val a = Explore.classify(mapOf(0x7E8 to listOf(Explore.bytes("7F2278"), Explore.bytes("62F18731"))), 0x7E8, req)
        assertTrue(a.ok)
        assertEquals(AnswerState.Attente, Explore.classify(mapOf(0x7E8 to listOf(Explore.bytes("7F2278"))), 0x7E8, req).state)
        assertEquals(0x31, Explore.classify(mapOf(0x7E8 to listOf(Explore.bytes("7F2231"))), 0x7E8, req).nrc)
    }

    @Test fun ligneK() {
        val (src, d) = Explore.kDecode("83 F1 40 5A 8A 31 C9")!!
        assertEquals(0x40, src)
        assertEquals("5A8A31", Explore.hex(d))
        assertNull(Explore.kDecode("48 6B 10 41 0C"))
        // Trame abîmée (somme de contrôle fausse, ou signalée par le boîtier) : jamais prise pour une réponse.
        assertNull(Explore.kDecode("83 F1 40 5A 8A 32 C9"))
        assertNull(Explore.kDecode("83 F1 40 61 01 55 0B <DATA ERROR"))
        assertNull(Explore.kDecode("83 F1 40 5A 8A 31 C9 <DATA ERROR"))
    }

    @Test fun obdGroupe() {
        val v = Explore.decodeMode01(Explore.bytes("41 0C 1A F8 0D 32 05 5A".replace(" ", "")), listOf(0x0C, 0x0D, 0x05))
        assertEquals(1726.0, v.getValue("regime"), 0.01)
        assertEquals(50.0, v.getValue("vitesse"), 0.01)
        assertEquals(50.0, v.getValue("temp_eau"), 0.01)
    }

    @Test fun cartesMoteur() {
        val rows = (0 until 300).map { i -> mapOf("regime" to 2000.0 + (i % 2) * 10, "charge_calculee" to 50.0, "avance_allumage" to 20.0 + (i % 3), "pression_admission" to 100.0) }
        val maps = Explore.engineMaps(rows)
        assertTrue(maps.contains("### Avance à l'allumage, par charge (°)"))
        assertTrue(maps.contains("| 50 | 21.0 |"))
    }

    @Test fun balayageUdsOrdonne() {
        assertEquals(0xF400, Explore.udsAt(0))
        assertEquals(65280, Explore.UDS_TOTAL)
        assertTrue((0 until Explore.UDS_TOTAL).map { Explore.udsAt(it) }.none { it in 0xF100..0xF1FF })
    }

    @Test fun correlationTrouveLaFormule() {
        // Octet 5 du bloc = température d'eau + 40 ; octet 6 = bruit.
        val hist = (0 until 10).map { i ->
            val temp = 20.0 + i * 7
            Snapshot("t$i", "", mapOf("temp_eau" to temp, "regime" to 800.0 + (i * 37 % 5) * 10), mapOf("7E0:2101" to "6101AABB%02X%02X".format((temp + 40).toInt(), (i * 53) % 256)))
        }
        val clues = Explore.correlate(hist)
        val c = clues.first { it.reference == "temp_eau" }
        assertEquals("7E0:2101", c.key)
        assertEquals("octet 4", c.position)
        assertEquals("temp_eau ≈ octet − 40", c.formula)
    }

    private fun swift(speed: Int = 0, echo: Boolean = false) = FakeCar(
            ecus = (if (echo) mapOf(
                // Écho : adresse sans calculateur qui renvoie la réponse du moteur (7E8), à un écart inhabituel.
                "700" to FakeEcu("7E8", mapOf("3E00" to "7E 00")) { null },
            ) else emptyMap()) + mapOf(
                // Moteur KWP2000 sur CAN (écart +8) : refuse 3E00 mais répond.
                "7E0" to FakeEcu("7E8", mapOf("3E00" to "7F 3E 11", "1081" to "50 81", "1A90" to "5A 90 " + text("TSMZC33S000123456"), "2100" to "61 00 01 02 03 04 05 06 07 08 7D 0A", "1800FF00" to "58 00")) { r ->
                    when { r.startsWith("21") -> "7F 21 12"; r.startsWith("1A") -> "7F 1A 12"; r.startsWith("23") -> "7F 23 11"; else -> null }
                },
                // Calculateur KWP à +0x10 (particularité Suzuki).
                "776" to FakeEcu("786", mapOf("3E00" to "7E 00", "1081" to "50 81", "2101" to "61 01 10 20 30")) { r ->
                    when { r.startsWith("21") -> "7F 21 12"; r.startsWith("1A") -> "7F 1A 12"; r.startsWith("23") -> "7F 23 11"; r.startsWith("18") -> "58 00"; else -> null }
                },
                // Airbag UDS à +0x10.
                "793" to FakeEcu("7A3", mapOf("3E00" to "7E 00", "1001" to "50 01 00 32 01 F4", "22F197" to "62 F1 97 " + text("SDM SUZUKI"), "22F190" to "62 F1 90 " + text("TSMZC33S000123456"), "22F400" to "62 F4 00 12 34", "1902FF" to "59 02 FF 01 23 00 08", "190A" to "59 0A FF 01 23 00 08 C1 21 00 00")) { r ->
                    when { r.startsWith("1081") -> "7F 10 12"; r.startsWith("22") -> "7F 22 31"; r.startsWith("23") -> "7F 23 33"; else -> null }
                },
            ),
            broadcast = mapOf(
                "0100" to "41 00 BE 3F A8 13", "010D" to "41 0D %02X".format(speed), "010C" to "41 0C 1A F8", "0104" to "41 04 80", "0105" to "41 05 5A",
                "03" to "43 00", "07" to "47 00", "0A" to "4A 00",
            ),
        )

    @Test fun repriseApresArret(): Unit = runBlocking {
        val car = swift()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("reprise").toFile()
        val data = ExplorerData()
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        // Arrêt pendant la recherche des calculateurs (adresse 0x700), après les étapes sans reprise propre.
        data.progress["can11"] = 0x700
        data.flags["reprise"] = "2/13"
        data.flags["faites"] = "Codes défaut avant le balayage"
        data.save(File(dir, "decouvertes.json"))
        // Application fermée puis relancée : tout est relu depuis le fichier.
        val back = ExplorerData.load(File(dir, "decouvertes.json"))
        val ui = NoUi()
        val ex = Explorer(e, back, dir, ui)
        assertTrue(ex.prepare())
        ex.stationary("test", "Swift")
        assertTrue(ui.lines.contains("↩️ Reprise du balayage interrompu (étape 2/13)"))
        assertTrue(ui.lines.contains("✔ Déjà fait : Codes défaut avant le balayage"))
        assertTrue(ui.lines.any { it.startsWith("↩️ Reprise à l'adresse 0x700") })
        // Les adresses d'avant l'arrêt ne sont pas réinterrogées (le moteur 7E0 n'est pas retrouvé par la recherche).
        assertTrue(car.sent.none { it == "ATSH600" || it == "ATSH6FF" })
        assertNull(back.flags["reprise"])
        dir.deleteRecursively()
    }

    @Test fun balayageALArretVoitureFactice(): Unit = runBlocking {
        val car = swift()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("explo").toFile()
        val data = ExplorerData()
        // Étapes longues en temps réel (écoute du bus, réveils de la ligne K) : marquées comme faites.
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        val ui = NoUi()
        val ex = Explorer(e, data, dir, ui)
        assertTrue(ex.prepare())
        assertEquals(0.0, ex.speed()!!, 0.01)
        ex.stationary("test", "Swift")

        assertEquals(setOf("7E0", "776", "793"), data.ecus.keys)
        assertEquals(0x786, data.ecus.getValue("776").rx)
        assertEquals("kwp", data.ecus.getValue("7E0").proto)
        assertEquals("kwp", data.ecus.getValue("776").proto)
        assertEquals("uds", data.ecus.getValue("793").proto)
        assertTrue(data.answers.containsKey("7E0:2100"))
        assertTrue(data.answers.containsKey("776:2101"))
        assertTrue(data.answers.containsKey("793:22F400"))
        assertEquals("SDM SUZUKI", data.names()["793"])
        // Balayage 22 xxxx complet (plus de tranches), et les KWP2000 qui ne connaissent pas le service 22 sont écartés.
        assertEquals(Explore.UDS_TOTAL, data.progress["22:793"])
        // Balayage allé jusqu'au bout : plus de point de reprise.
        assertNull(data.flags["reprise"])
        assertNull(data.flags["faites"])
        assertEquals("muet", data.flags["s22:7E0"])
        assertEquals(listOf("793"), data.sweep22().map { it.key })
        assertTrue(data.faultChanges().isEmpty())
        assertEquals(setOf("7E0", "776", "793"), data.faults.getValue("apres").keys.filter { !it.startsWith("OBD") }.toSet())
        // Codes défaut : la demande acceptée par chaque calculateur est retenue ; en UDS, la liste des codes possibles (19 0A).
        assertEquals("1800FF00", data.flags["dtc:7E0"])
        assertEquals("1800FF00", data.flags["dtc:776"])
        assertEquals("1902FF", data.flags["dtc:793"])
        assertEquals("590AFF01230008C1210000", data.flags["dtc0A:793"])
        assertTrue(data.flags.getValue("s23:793").contains("verrouillé"))
        // Lecture seule : uniquement des services de lecture, jamais 7F1 / 7F9.
        val services = car.sent.filter { !it.startsWith("AT") }.map { it.take(2) }.toSet()
        assertTrue("Services : $services", services.all { it in setOf("01", "02", "03", "06", "07", "09", "0A", "10", "18", "19", "1A", "21", "22", "23", "3E") })
        assertTrue(car.sent.filter { it.startsWith("10") }.all { it.startsWith("1001") || it.startsWith("1081") })
        assertTrue(car.sent.none { it == "ATSH7F1" || it == "ATSH7F9" })
        // Profil sans marque : pas d'adressage BMW.
        assertTrue(car.sent.none { it.startsWith("ATCEA") })
        assertTrue(car.bmwProbes.isEmpty())
        assertEquals(13, ui.steps.size)
        assertTrue(ui.steps.none { it.contains("BMW") })
        assertNull(data.flags["marque"])
        // Découvertes et rapport enregistrés, puis relus à l'identique.
        val report = File(dir, "RAPPORT.md").readText()
        assertTrue(report.contains("| `793` | `7A3` | CAN 11 bits | UDS | **SDM SUZUKI** |"))
        assertTrue(report, report.contains("## Codes défaut"))
        assertTrue(report, report.contains("| `19 02 FF` | `P0123` |"))
        assertTrue(report, report.contains("· `P0123` : "))
        assertTrue(report, report.contains("sait enregistrer (2)"))
        assertTrue(report, report.contains("- `U0121` : "))
        val back = ExplorerData.load(File(dir, "decouvertes.json"))
        assertEquals(data.ecus, back.ecus)
        assertEquals(data.answers.keys, back.answers.keys)
        assertEquals(data.progress, back.progress)
        assertEquals(data.history, back.history)
        assertEquals(data.flags, back.flags)
        assertEquals(data.can11Seen, back.can11Seen)
        assertEquals(mapOf(0x776 to listOf(0x786), 0x793 to listOf(0x7A3), 0x7E0 to listOf(0x7E8)), back.can11Seen.toMap())

        // Deuxième passage : reprise, rien n'est refait (balayage 22 xxxx déjà complet).
        val before = car.sent.size
        Explorer(e, back, dir, NoUi()).also { it.prepare() }.stationary("test", "Swift")
        assertEquals(Explore.UDS_TOTAL, back.progress["22:793"])
        assertTrue(car.sent.subList(before, car.sent.size).none { it.startsWith("ATSH6") }) // pas de nouvelle recherche des calculateurs
        dir.deleteRecursively()
    }

    @Test fun enregistrementEnRoulant(): Unit = runBlocking {
        val car = swift(speed = 50)
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("route").toFile()
        val data = ExplorerData()
        data.ecus["7E0"] = Ecu("7E0", Bus.Can11, 0x7E0, 0x7E8, "kwp")
        data.ecus["776"] = Ecu("776", Bus.Can11, 0x776, 0x786, "kwp")
        val ex = Explorer(e, data, dir, NoUi())
        assertTrue(ex.prepare())
        assertEquals(50.0, ex.speed()!!, 0.01)
        kotlinx.coroutines.withTimeoutOrNull(4000) { ex.drive("test", "Swift") }
        val folder = File(dir, "route/" + data.drives.single())
        val obd = folder.resolve("obd.csv").readLines()
        assertTrue(obd.size > 2)
        assertTrue(obd[0].split(",").containsAll(listOf("t", "hex", "regime", "vitesse")))
        val diag = folder.resolve("diag.csv").readText()
        assertTrue(diag.contains(",7E0,2100,") && diag.contains(",776,2101,"))
        assertTrue(data.answers.containsKey("7E0:2100"))
        assertTrue(File(dir, "RAPPORT.md").exists())
        // (une commande vide = l'espace qui arrête l'écoute du bus)
        val svc = car.sent.filter { !it.startsWith("AT") && it.isNotBlank() }.map { it.take(2) }.toSet()
        assertTrue("Services : $svc", svc.all { it in setOf("01", "10", "21") })
        dir.deleteRecursively()
    }

    @Test fun rechercheDesBlocsEnRoulantReprise(): Unit = runBlocking {
        val car = swift(speed = 50)
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("reprise").toFile()
        val data = ExplorerData()
        data.ecus["7E0"] = Ecu("7E0", Bus.Can11, 0x7E0, 0x7E8, "kwp")
        data.ecus["776"] = Ecu("776", Bus.Can11, 0x776, 0x786, "kwp")
        data.flags["bus"] = "0"
        // Le balayage à l'arrêt a déjà testé tous les blocs du moteur, un trajet précédent s'est arrêté à 21 30 sur 776.
        data.progress["21:7E0"] = 0x100
        data.progress["21route:776"] = 0x30
        val ex = Explorer(e, data, dir, NoUi())
        assertTrue(ex.prepare())
        val before = car.sent.size
        kotlinx.coroutines.withTimeoutOrNull(3000) { ex.drive("test", "Swift") }
        val asked = car.sent.subList(before, car.sent.size).filter { it.startsWith("21") }.map { it.take(4) }
        // Rien de refait : aucune découverte sur le moteur, et 776 reprend à 21 30.
        val headers = mutableListOf<Pair<String, String>>()
        var h = ""
        for (c in car.sent.subList(before, car.sent.size)) if (c.startsWith("ATSH")) h = c.removePrefix("ATSH") else if (c.startsWith("21")) headers += h to c.take(4)
        val fresh776 = headers.filter { it.first == "776" }.map { it.second.substring(2).toInt(16) }
        assertTrue(asked.isNotEmpty())
        assertTrue("776 : $fresh776", fresh776.filter { "776:21%02X".format(it) !in data.answers }.all { it >= 0x30 })
        assertTrue(headers.filter { it.first == "7E0" }.all { "7E0:${it.second}" in data.answers })
        assertTrue(data.progress.getValue("21route:776") > 0x30)
        dir.deleteRecursively()
    }

    @Test fun ligneKAdresseDeMessagesDifferente(): Unit = runBlocking {
        val car = FakeKCar()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("kline").toFile()
        val data = ExplorerData()
        val ui = NoUi()
        val ex = Explorer(e, data, dir, ui)
        ex.findK()
        // Trouvé sous son adresse de réveil, interrogé à 0x28, réponses de 0x28 acceptées.
        val abs = data.ecus.getValue("K03")
        assertEquals(Bus.K, abs.bus)
        assertEquals(0x28, abs.tx)
        assertEquals(0x28, abs.rx)
        assertEquals("K 03 → 28", abs.label)
        assertEquals(1, data.ecus.size)
        assertTrue(data.answers.containsKey("K03:2101"))
        assertTrue(data.answers.containsKey("K03:1A8A"))
        assertTrue(ui.lines.any { it.contains("messages à 0x28") })
        // Requêtes envoyées à 0x28 après la découverte, et jamais autre chose que de la lecture.
        assertTrue(car.sent.contains("ATSH8128F1"))
        val services = car.sent.filter { !it.startsWith("AT") && it.isNotBlank() }.map { it.take(2) }.toSet()
        // (« 01 » : la remise au protocole de la voiture en fin de recherche.)
        assertTrue("Services : $services", services.all { it in setOf("3E", "1A", "21", "18", "01") })
        // Relu à l'identique depuis le fichier des découvertes.
        ex.save(true)
        assertEquals(data.ecus, ExplorerData.load(File(dir, "decouvertes.json")).ecus)
        dir.deleteRecursively()
    }

    @Test fun ligneKAdresseHabituelle() {
        assertEquals("K 10", Ecu("K10", Bus.K, 0x10, 0x10, "kwp").label)
    }

    @Test fun echosCan11() {
        // Écho (0x700) et moteur (0x7E0) répondent tous deux de 0x7E8 : seul l'écart habituel (+8) est gardé.
        assertEquals(setOf(0x700), Explore.can11Artefacts(mapOf(0x700 to listOf(0x7E8), 0x7E0 to listOf(0x7E8), 0x776 to listOf(0x786))))
        // Sans écart habituel, rien n'est écarté.
        assertEquals(emptySet<Int>(), Explore.can11Artefacts(mapOf(0x700 to listOf(0x7E8), 0x701 to listOf(0x7E8))))
        // Écarté dès que l'adresse à l'écart habituel arrive, et toujours écarté quand d'autres réponses s'ajoutent.
        val seen = sortedMapOf(0x700 to listOf(0x7E8))
        assertTrue(Explore.can11Artefacts(seen).isEmpty())
        seen[0x7E0] = listOf(0x7E8)
        assertEquals(setOf(0x700), Explore.can11Artefacts(seen))
        seen[0x7F0] = listOf(0x7E8, 0x7F8)
        assertEquals(setOf(0x700, 0x7F0), Explore.can11Artefacts(seen))
    }

    /** Adresses essayées par la recherche CAN 11 bits (l'en-tête est réglé deux commandes avant le filtre ATCM600). */
    private fun probed11(s: List<String>) = s.indices.filter { s[it] == "ATCM600" }.map { s[it - 2].removePrefix("ATSH").toInt(16) }

    @Test fun arretPendantLaRechercheCan11(): Unit = runBlocking {
        val car = swift(echo = true)
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("arret11").toFile()
        val data = ExplorerData()
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        val ex = Explorer(e, data, dir, NoUi())
        assertTrue(ex.prepare())
        // « Arrêter » à l'adresse 0x7C0 : l'écho 0x700, 0x776 et 0x793 sont déjà trouvés, le moteur (0x7E0) pas encore.
        car.stopAt = "ATSH7C0"
        val stopped = try { ex.stationary("test", "Swift"); false } catch (c: CancellationException) { true }
        assertTrue(stopped)
        assertEquals(0x7BF, probed11(car.sent).max())
        val saved = ExplorerData.load(File(dir, "decouvertes.json"))
        assertEquals(setOf("700", "776", "793"), saved.ecus.keys)
        assertEquals("kwp", saved.ecus.getValue("776").proto)
        assertEquals("uds", saved.ecus.getValue("793").proto)
        assertEquals(0x7C0, saved.progress["can11"])
        assertEquals(data.can11Seen, saved.can11Seen)
        assertNull(saved.flags["can11"])

        // Relance : la recherche reprend à 0x7C0, trouve le moteur et écarte l'écho, puis le balayage va au bout.
        val before = car.sent.size
        val ui = NoUi()
        Explorer(e, saved, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Swift")
        assertEquals(0x7C0, probed11(car.sent.subList(before, car.sent.size)).min())
        assertTrue(ui.lines.contains("↩️ Reprise à l'adresse 0x7C0 : 3 déjà trouvé(s)"))
        assertTrue(ui.lines.contains("   0x700 écarté : écho d'un autre calculateur"))
        assertEquals(setOf("7E0", "776", "793"), saved.ecus.keys)
        assertEquals("700", saved.flags["artefacts"])
        assertEquals("4", saved.flags["can11"])
        assertTrue(saved.answers.containsKey("7E0:2100"))
        dir.deleteRecursively()
    }

    @Test fun arretPendantLaRechercheBmw(): Unit = runBlocking {
        // Moteur (12), freins (29) et clé (40) en adressage BMW ; tout autre service est refusé (non pris en charge).
        fun bmw(rx: String) = FakeEcu(rx, mapOf("3E00" to "7E 00", "1081" to "50 81", "1800FF00" to "58 00")) { r -> "7F ${r.take(2)} 11" }
        val car = FakeCar(
            mapOf("BMW12" to bmw("612"), "BMW29" to bmw("629"), "BMW40" to bmw("640")),
            mapOf("0100" to "41 00 BE 3F A8 13", "03" to "43 00", "07" to "47 00", "0A" to "4A 00"),
        )
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("arretbmw").toFile()
        val data = ExplorerData()
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        data.progress["22bmw:BMW12"] = 0x2000 // mesures du moteur : déjà balayées
        val ex = Explorer(e, data, dir, NoUi(), "BMW")
        assertTrue(ex.prepare())
        // « Arrêter » à l'adresse 30 : le moteur (12) et les freins (29) sont déjà trouvés.
        car.stopAt = "ATCEA30"
        val stopped = try { ex.stationary("test", "135i"); false } catch (c: CancellationException) { true }
        assertTrue(stopped)
        val saved = ExplorerData.load(File(dir, "decouvertes.json"))
        assertEquals(setOf("BMW12", "BMW29"), saved.ecus.keys)
        assertEquals(0x629, saved.ecus.getValue("BMW29").rx)
        assertEquals("kwp", saved.ecus.getValue("BMW29").proto)
        assertNull(saved.flags["bmw"])

        // Relance : la recherche reprend à l'adresse 30, sans réinterroger les adresses déjà essayées.
        val before = car.bmwProbes.size
        Explorer(e, saved, dir, NoUi(), "BMW").also { assertTrue(it.prepare()) }.stationary("test", "135i")
        val again = car.bmwProbes.drop(before)
        assertEquals(0x30, again.first())
        assertTrue(again.none { it < 0x30 })
        assertEquals(setOf("BMW12", "BMW29", "BMW40"), saved.ecus.keys)
        assertEquals("3", saved.flags["bmw"])
        dir.deleteRecursively()
    }

    @Test fun arretPendantLaCarteDuBus(): Unit = runBlocking {
        val car = FakeCar(emptyMap(), mapOf("0100" to "41 00 BE 3F A8 13"), bus = "1A0 01 02\r1A0 01 03\r3B4 00 11 22 33\r")
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("arretbus").toFile()
        val data = ExplorerData()
        val ex = Explorer(e, data, dir, NoUi())
        assertTrue(ex.prepare())
        ex.busWindowMs = 5
        // « Arrêter » pendant l'écoute de la tranche 0x3B0 : la tranche 0x1A0 est déjà écoutée.
        car.stopAt = "ATCF3B0"
        val stopped = try { ex.busMap(); false } catch (c: CancellationException) { true }
        assertTrue(stopped)
        ex.save(true) // (fait par le balayage à l'arrêt quand on l'arrête)
        assertEquals(setOf(0x1A0), data.bus.keys)
        assertEquals(0x3B0, data.progress["bus"])

        // Relance : l'écoute reprend à la tranche 0x3B0, et ses trames s'ajoutent au même fichier.
        val back = ExplorerData.load(File(dir, "decouvertes.json"))
        val before = car.sent.size
        Explorer(e, back, dir, NoUi()).also { it.busWindowMs = 5 }.busMap()
        assertEquals("ATCF3B0", car.sent.subList(before, car.sent.size).first { it.startsWith("ATCF") })
        assertEquals(setOf(0x1A0, 0x3B4), back.bus.keys)
        assertEquals(2, back.bus.getValue(0x1A0).seen)
        assertEquals("2", back.flags["bus"])
        assertEquals(listOf("id,hex", "1A0,0102", "1A0,0103", "3B4,00112233"), File(dir, "can").listFiles()!!.single().readLines())
        dir.deleteRecursively()
    }

    @Test fun arretPendantLesLecturesLigneK(): Unit = runBlocking {
        val car = FakeKCar()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("arretk").toFile()
        val data = ExplorerData()
        // « Arrêter » pendant les lectures de l'ABS, au bloc 21 50 (113e lecture sur 290).
        car.stopAt = "2150"
        val stopped = try { Explorer(e, data, dir, NoUi()).findK(); false } catch (c: CancellationException) { true }
        assertTrue(stopped)
        assertTrue(data.answers.containsKey("K03:2101"))
        assertEquals(32 + 0x50, data.progress["kx:K03"])

        // Relance : nouveau réveil, puis les lectures reprennent au bloc 21 50, sans relire les précédentes.
        val before = car.sent.size
        val ui = NoUi()
        Explorer(e, data, dir, ui).findK()
        val again = car.sent.subList(before, car.sent.size)
        assertTrue(again.containsAll(listOf("2150", "21FF", "1800FF00", "1802FF00")))
        assertTrue(again.none { it == "2101" || it == "1A8A" })
        assertTrue(ui.lines.contains("↩️ Ligne K 0x03 : reprise des lectures à 112/290"))
        assertEquals(290, data.progress["kx:K03"])
        assertEquals("1", data.flags["k"])
        dir.deleteRecursively()
    }

    @Test fun bmwSeulementAvecUnProfilBmw(): Unit = runBlocking {
        // Même voiture à adressage BMW : avec un profil d'une autre marque, aucune demande BMW (ni AT CEA, ni présence sur 6F1).
        fun bmw(rx: String) = FakeEcu(rx, mapOf("3E00" to "7E 00", "1081" to "50 81")) { r -> "7F ${r.take(2)} 11" }
        val car = FakeCar(mapOf("BMW12" to bmw("612")), mapOf("0100" to "41 00 BE 3F A8 13", "03" to "43 00", "07" to "47 00", "0A" to "4A 00"))
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("pasbmw").toFile()
        val data = ExplorerData()
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        val ui = NoUi()
        Explorer(e, data, dir, ui, "Kia").also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertTrue(car.sent.none { it.startsWith("ATCEA") })
        assertTrue(car.bmwProbes.isEmpty())
        assertTrue(data.ecus.values.none { it.bus == Bus.Bmw })
        assertTrue(ui.steps.none { it.contains("BMW") })
        assertNull(data.flags["bmw"])
        // Profil BMW : la recherche BMW a lieu.
        val ui2 = NoUi()
        Explorer(e, ExplorerData().also { it.flags["bus"] = "0"; it.flags["k"] = "0"; it.progress["22bmw:BMW12"] = 0x2000 }, dir, ui2, "BMW")
            .also { assertTrue(it.prepare()) }.stationary("test", "135i")
        assertEquals(0x12, car.bmwProbes.first())
        assertEquals(listOf("Calculateurs BMW (adressage étendu)", "Mesures du moteur BMW"), ui2.steps.filter { it.contains("BMW") })
        dir.deleteRecursively()
    }

    @Test fun combineHyundaiKiaB0(): Unit = runBlocking {
        // Combiné Kia (7C6 → 7CE, KWP2000) : muet sur les identifiants 22 qu'il ne connaît pas, répond à 22 B002 (kilométrage, carburant).
        fun kia() = FakeCar(
            mapOf(
                "7E0" to FakeEcu("7E8", mapOf("3E00" to "7E 00", "1081" to "50 81", "2101" to "61 01 10 20 30", "1800FF00" to "58 00")) { r ->
                    when { r.startsWith("21") -> "7F 21 12"; r.startsWith("1A") -> "7F 1A 12"; r.startsWith("22") -> "7F 22 11"; r.startsWith("23") -> "7F 23 11"; else -> null }
                },
                "7C6" to FakeEcu("7CE", mapOf("3E00" to "7E 00", "1081" to "50 81", "2101" to "61 01 AA", "22B002" to "62 B0 02 1E 02 4B 13")) { null },
            ),
            mapOf("0100" to "41 00 BE 3F A8 13", "03" to "43 00", "07" to "47 00", "0A" to "4A 00"),
        )
        val dir = Files.createTempDirectory("combine").toFile()
        val car = kia()
        val e = Elm327(car).also { it.readOnly = true }
        val data = ExplorerData().also { it.flags["bus"] = "0"; it.flags["k"] = "0" }
        val ui = NoUi()
        Explorer(e, data, dir, ui, "Kia").also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertTrue("Combiné Hyundai / Kia (22 B0 xx)" in ui.steps)
        assertEquals("62B0021E024B13", data.answers.getValue("7C6:22B002").hex)
        assertEquals(0x100, data.progress["22b0:7C6"])
        assertEquals(0x100, data.progress["22b0:7E0"])
        // Combiné balayé en premier ; sa réponse est relue avec les blocs (instantanés, enregistrement en roulant).
        assertTrue(ui.lines.indexOfFirst { it.startsWith("── ") && "7C6" in it && "/256" in it } < ui.lines.indexOfFirst { it.startsWith("── ") && "7E0" in it && "/256" in it })
        assertTrue("7C6" to "22B002" in data.dataBlocks())
        // Autre marque : pas d'étape combiné.
        val ui2 = NoUi()
        Explorer(e, ExplorerData().also { it.flags["bus"] = "0"; it.flags["k"] = "0" }, dir, ui2, "Suzuki").also { assertTrue(it.prepare()) }.stationary("test", "Swift")
        assertTrue(ui2.steps.none { it.startsWith("Combiné") })
        dir.deleteRecursively()
    }

    @Test fun ligneKReveilLent(): Unit = runBlocking {
        val car = FakeKCar()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("kline").toFile()
        val data = ExplorerData()
        fun slowInits(from: Int) = car.sent.subList(from, car.sent.size).filter { it.startsWith("ATIIA") }.map { it.removePrefix("ATIIA").toInt(16) }.toSet()
        // Réveil lent aux 27 adresses habituelles, quelle que soit la marque.
        Explorer(e, data, dir, NoUi(), "Kia").findK()
        assertEquals(27, slowInits(0).size)
        assertEquals("1", data.flags["k"])
        // Recherche finie : plus rien à refaire.
        val after = car.sent.size
        Explorer(e, data, dir, NoUi(), "Kia").findK()
        assertTrue(slowInits(after).isEmpty())
        dir.deleteRecursively()
    }

    @Test fun codesDefautDesReponses() {
        // UDS 59 02 : masque, puis code sur 3 octets et état ; le type de défaut (3e octet) en suffixe.
        assertEquals(listOf("P0123", "C0120-1C"), Explore.dtcs(Explore.bytes("59 02 FF 01 23 00 08 41 20 1C 09")))
        // KWP2000 58 : nombre, puis code et état ; 53 : nombre, puis codes.
        assertEquals(listOf("P0420", "B1A30"), Explore.dtcs(Explore.bytes("58 02 04 20 60 9A 30 20")))
        assertEquals(listOf("P0300"), Explore.dtcs(Explore.bytes("53 01 03 00")))
        // OBD : nombre de codes en CAN, paires complétées de zéros sinon.
        assertEquals(listOf("P0171", "U0100"), Explore.dtcs(Explore.bytes("43 02 01 71 C1 00")))
        assertEquals(listOf("P0171"), Explore.dtcs(Explore.bytes("43 01 71 00 00 00 00"), can = false))
        assertTrue(Explore.dtcs(Explore.bytes("58 00")).isEmpty())
        assertTrue(Explore.dtcs(Explore.bytes("7F 19 11")).isEmpty())
        // Ordre d'essai : les demandes du protocole du calculateur d'abord.
        assertEquals("1800FF00", Explore.dtcRequests("kwp").first())
        assertEquals("1902FF", Explore.dtcRequests("uds").first())
        assertEquals(Explore.DTC_REQUESTS.toSet(), Explore.dtcRequests("kwp").toSet())
    }

    // ------------------------------------------------------------------ Résultat fiable malgré les ratés

    private val obdOk = mapOf("0100" to "41 00 00 00 00 00", "010D" to "41 0D 00", "03" to "43 00", "07" to "47 00", "0A" to "4A 00")

    /** Moteur d'une Kia (7E0) : KWP2000, connaît le 21 01, refuse le service 22. */
    private val kiaEngine = FakeEcu("7E8", mapOf("3E00" to "7E 00", "1081" to "50 81", "2101" to "61 01 10 20 30", "1800FF00" to "58 01 01 23 60")) { r ->
        when { r.startsWith("21") -> "7F 21 12"; r.startsWith("1A") -> "7F 1A 12"; r.startsWith("22") -> "7F 22 11"; r.startsWith("23") -> "7F 23 11"; else -> null }
    }

    /** Kia factice : moteur, et combiné (7C6) muet sur ce qu'il ne connaît pas, dont [b0] donne les réponses. */
    private fun kia(b0: Map<String, String> = emptyMap(), others: Map<String, FakeEcu> = emptyMap(), unknown: (String) -> String? = { null }) = FakeCar(
        mapOf("7E0" to kiaEngine, "7C6" to FakeEcu("7CE", mapOf("3E00" to "7E 00", "1081" to "50 81", "2101" to "61 01 AA") + b0, unknown)) + others, obdOk,
    )

    private fun explorer(car: FakeCar, data: ExplorerData, dir: File, ui: ExplorerListener = NoUi()) =
        Explorer(Elm327(car).also { it.readOnly = true }, data, dir, ui, "Kia").also { it.pauseMs = 1; it.retryMs = listOf(1L, 1L, 1L); it.busWindowMs = 1 }

    /** Découvertes déjà faites sur la Kia factice : calculateurs trouvés, ligne K et bus terminés. */
    private fun kiaData(vararg more: Ecu) = ExplorerData().also { d ->
        for (t in listOf(Ecu("7E0", Bus.Can11, 0x7E0, 0x7E8, "kwp"), Ecu("7C6", Bus.Can11, 0x7C6, 0x7CE, "kwp")) + more) d.ecus[t.key] = t
        for (f in listOf("can11", "can29", "k", "bus")) d.flags[f] = "2"
    }

    private fun json(dir: File) = File(dir, "decouvertes.json")

    @Test fun rateDuBoitierReprendLaMemeEtape(): Unit = runBlocking {
        val dir = Files.createTempDirectory("rate").toFile()
        val data = kiaData()
        val car = kia(mapOf("22B0F0" to "62 B0 F0 12 34"))
        // Un seul raté au milieu du combiné (22 B0 50), et un autre pendant la lecture des codes défaut.
        val once = mutableSetOf("22B050", "1800FF00")
        car.fails = { c -> once.any { c.startsWith(it) && once.remove(it) } }
        val ui = NoUi()
        val ex = explorer(car, data, dir, ui)
        assertTrue(ex.prepare())
        assertEquals(ExplorerEnd.Done, ex.stationary("test", "Picanto"))
        assertTrue(once.isEmpty())
        // La fin du combiné n'est pas perdue, et rien n'est refait depuis le début.
        assertEquals(0x100, data.progress["22b0:7C6"])
        assertEquals("62B0F01234", data.answers.getValue("7C6:22B0F0").hex)
        assertEquals(3, car.sent.count { it == "22B0201" }) // une fois chez 7C6 et 7E0, puis dans le balayage complet de 7C6
        assertEquals("5801012360", "58" + data.faults.getValue("avant").getValue("7E0"))
        assertTrue(data.unread.isEmpty())
        assertNull(data.flags["reprise"])
        dir.deleteRecursively()
    }

    @Test fun rateRepeteNoteEtSaute(): Unit = runBlocking {
        val dir = Files.createTempDirectory("bloque").toFile()
        val data = kiaData()
        val car = kia(mapOf("22B0F0" to "62 B0 F0 12 34"))
        // Une demande que le boîtier ne termine jamais : notée non lue, le reste est balayé.
        car.fails = { it.startsWith("22B050") }
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals(0x100, data.progress["22b0:7C6"])
        assertTrue("7C6:22B0F0" in data.answers)
        assertEquals(setOf("7C6:22B050", "7E0:22B050"), data.unread.keys)
        assertTrue(File(dir, "RAPPORT.md").readText().contains("| `7C6:22B050` |"))
        // Au lancement suivant, elles bloquent encore : gardées dans la liste, sans empêcher le reste.
        val back = ExplorerData.load(json(dir))
        assertEquals(ExplorerEnd.Done, explorer(car, back, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals(data.unread.keys, back.unread.keys)
        dir.deleteRecursively()
    }

    @Test fun boitierRedemarrePendantLeBalayage(): Unit = runBlocking {
        val dir = Files.createTempDirectory("redemarre").toFile()
        val data = kiaData()
        val car = kia(mapOf("22B0F0" to "62 B0 F0 12 34", "22B051" to "62 B0 51 01"))
        // Baisse de tension au démarrage du moteur : le boîtier perd ses réglages (en-têtes, adresse) sans que la liaison tombe.
        car.rebootAt = "22B0501"
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertTrue("7C6:22B051" in data.answers)
        assertTrue("7C6:22B0F0" in data.answers)
        dir.deleteRecursively()
    }

    @Test fun liaisonPerduePendantLeBalayage(): Unit = runBlocking {
        val dir = Files.createTempDirectory("perdue").toFile()
        val data = kiaData()
        val car = kia()
        var dead = false
        car.fails = { c -> if (c.startsWith("22B050")) dead = true; dead }
        val ex = explorer(car, data, dir)
        assertTrue(ex.prepare())
        val end = ex.stationary("test", "Picanto")
        assertEquals(ExplorerEnd.LinkLost, end)
        assertTrue(end.lost)
        assertTrue("Combiné Hyundai / Kia (22 B0 xx)" == data.flags["reprise_etape"])
        assertTrue(data.progress.getValue("22b0:7C6") in 0x3C..0x50)
        dir.deleteRecursively()
    }

    @Test fun contactCoupePendantLeBalayage(): Unit = runBlocking {
        val dir = Files.createTempDirectory("contact").toFile()
        val b0 = mapOf("22B0F0" to "62 B0 F0 12 34")
        val data = kiaData().also { it.flags.remove("k"); it.flags.remove("bus"); it.flags.remove("can29") }
        val car = kia(b0)
        car.offAt = "22B0451"
        val ex = explorer(car, data, dir)
        assertTrue(ex.prepare())
        assertEquals(ExplorerEnd.CarSilent, ex.stationary("test", "Picanto"))
        // Rien n'est conclu du silence, et la reprise est gardée avant le début du silence.
        assertEquals("Combiné Hyundai / Kia (22 B0 xx)", data.flags["reprise_etape"])
        assertTrue("${data.progress["22b0:7C6"]}", data.progress.getValue("22b0:7C6") <= 0x45)
        for (f in listOf("k", "bus", "s22:7C6", "s22:7E0", "s23:7C6")) assertNull(f, data.flags[f])
        assertNull(data.faults["apres"])
        assertTrue(data.faults.getValue("avant").containsKey("7E0"))
        val report = File(dir, "RAPPORT.md").readText()
        assertTrue(report, report.contains("| 7E0 | `18 00 FF 00` | `P0123` |"))
        assertTrue(!report.contains("Identiques"))

        // Contact remis : le balayage reprend, va au bout et trouve la suite.
        car.off = false
        val back = ExplorerData.load(json(dir))
        assertEquals(ExplorerEnd.Done, explorer(car, back, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertTrue("7C6:22B0F0" in back.answers)
        assertEquals("non", back.flags["s22:7E0"])
        assertNull(back.flags["reprise"])
        dir.deleteRecursively()
    }

    @Test fun contactCoupePendantLesRecherches(): Unit = runBlocking {
        // Contact coupé pendant la recherche en 11 bits (0x7C5), en 29 bits, sur la ligne K, pendant l'écoute du bus, puis la lecture des codes.
        val dir = Files.createTempDirectory("vide").toFile()
        val fresh = ExplorerData()
        val car = kia()
        car.offAt = "ATSH7C5"
        assertEquals(ExplorerEnd.CarSilent, explorer(car, fresh, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertNull(fresh.flags["can11"])
        assertEquals(0x7C0, fresh.progress["can11"])
        for ((at, flag) in listOf("ATSHDA45F1" to "can29", "ATIIA40" to "k", "ATCF3B0" to "bus")) {
            val data = kiaData().also { it.flags.remove(flag) }
            val c = kia()
            c.offAt = at
            assertEquals(at, ExplorerEnd.CarSilent, explorer(c, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
            assertNull(at, data.flags[flag])
        }
        // Coupé juste avant la dernière étape : les codes lus avant le balayage restent.
        val data = kiaData()
        val c = kia()
        var n = 0
        c.fails = { cmd -> if (cmd == "03" && ++n == 2) c.off = true; false }
        assertEquals(ExplorerEnd.CarSilent, explorer(c, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals("1800FF00", data.flags["dtc:7E0"])
        assertTrue(data.report("Picanto", "test").contains("| 7E0 | `18 00 FF 00` | `P0123` |"))
        dir.deleteRecursively()
    }

    @Test fun reponseEnAttenteReessayee(): Unit = runBlocking {
        val dir = Files.createTempDirectory("attente").toFile()
        val data = kiaData()
        // 22 B002 : « patientez » deux fois, puis la valeur ; 22 B003 : toujours « patientez » ; 22 B004 : erreur du boîtier une fois.
        var asked = 0
        var ready = false
        val car = kia { r ->
            when (r) {
                "22B002" -> if (++asked < 3) "7F 22 78" else "62 B0 02 1E 02"
                "22B003" -> if (ready) "62 B0 03 55" else "7F 22 78"
                else -> null
            }
        }
        val ui = NoUi()
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        // Lue pendant l'étape du combiné, sans attendre le balayage complet.
        assertEquals("62B0021E02", data.answers.getValue("7C6:22B002").hex)
        assertTrue(ui.lines.none { it.startsWith("🟡 7C6 22B002") })
        assertEquals(setOf("7C6:22B003"), data.unread.keys)
        assertTrue(ui.lines.any { it.startsWith("🟡 7C6 22B003 : réponse non lue") })
        assertTrue(File(dir, "RAPPORT.md").readText().contains("| `7C6:22B003` | a demandé un délai (7F xx 78), puis plus rien |"))
        // Délai long remis à la normale après chaque essai.
        assertEquals(car.sent.count { it == "ATSTFF" || it == "ATST64" }, car.sent.count { it == "ATAT0" })
        assertTrue(car.sent.lastIndexOf("ATAT1") > car.sent.lastIndexOf("ATAT0"))

        // Lancement suivant : réessayée, lue, sortie de la liste.
        ready = true
        val back = ExplorerData.load(json(dir))
        assertEquals(data.unread, back.unread)
        val ui2 = NoUi()
        assertEquals(ExplorerEnd.Done, explorer(car, back, dir, ui2).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertTrue("Réponses non lues la dernière fois" in ui2.steps)
        assertEquals("62B00355", back.answers.getValue("7C6:22B003").hex)
        assertTrue(back.unread.isEmpty())
        dir.deleteRecursively()
    }

    @Test fun calculateurOccupeRedemande(): Unit = runBlocking {
        val dir = Files.createTempDirectory("occupe").toFile()
        val data = kiaData()
        // 22 B001 : « patientez », puis « occupé » tant qu'il prépare sa réponse. 22 B005 : toujours « occupé ».
        var asked = 0
        val car = kia { r ->
            when (r) {
                "22B001" -> listOf("7F 22 78", "7F 22 21", "7F 22 21").getOrNull(asked++) ?: "62 B0 01 0E 0A"
                "22B005" -> "7F 22 21"
                else -> null
            }
        }
        val ui = NoUi()
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals("62B0010E0A", data.answers.getValue("7C6:22B001").hex)
        // Jamais lue : ni un refus, ni un silence, elle sera redemandée au lancement suivant.
        assertEquals("calculateur occupé", data.unread["7C6:22B005"])
        assertTrue(data.refusals.keys.none { it.startsWith("7C6") })
        // Un combiné muet sur l'inconnu est attendu deux fois plus longtemps, et le délai habituel revient ensuite.
        assertTrue("ATST64" in car.sent)
        assertTrue(car.sent.lastIndexOf("ATST32") > car.sent.lastIndexOf("ATST64"))
        dir.deleteRecursively()
    }

    @Test fun reponseTardiveNotee(): Unit = runBlocking {
        val dir = Files.createTempDirectory("tardive").toFile()
        val data = kiaData()
        // Réponse longue à 22 B002, plus lente que le délai du boîtier : elle arrive pendant la demande suivante, dont le boîtier
        // ne rend que la première trame. Seul le délai le plus long permet de la lire.
        val km = "62 B0 02 E0 00 00 00 AA BB CC 24 07 1E 02"
        lateinit var car: FakeCar
        var waiting = false
        car = kia { r ->
            when {
                r == "22B002" -> if (car.sent.last { it.startsWith("ATST") } == "ATSTFF") km else { waiting = true; null }
                waiting -> { waiting = false; km }
                else -> null
            }
        }
        car.cutQuick = true
        val ui = NoUi()
        val ex = explorer(car, data, dir, ui)
        assertTrue(ex.prepare())
        // « Arrêter » dès la fin du combiné : la réponse est déjà là, sans attendre un autre balayage.
        car.stopAt = "22B0FF1"
        runCatching { ex.stationary("test", "Picanto") }
        assertTrue(ui.lines.any { it == "🟡 7C6 22B002 : réponse non lue (réponse arrivée trop tard)" })
        assertEquals(setOf("7C6:22B002"), data.unread.keys)
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertTrue("7C6:22B003" !in data.answers)
        assertEquals(km.replace(" ", ""), data.answers.getValue("7C6:22B002").hex)
        assertTrue(data.unread.isEmpty())
        dir.deleteRecursively()
    }

    @Test fun reponseTardiveLueDansLeMemeBalayage(): Unit = runBlocking {
        val dir = Files.createTempDirectory("tardive2").toFile()
        val data = kiaData()
        lateinit var car: FakeCar
        var waiting = false
        car = kia { r ->
            when {
                r == "22B002" -> if (car.sent.last { it.startsWith("ATST") } == "ATSTFF") "62 B0 02 1E 02" else { waiting = true; null }
                waiting -> { waiting = false; "62 B0 02 1E 02" }
                else -> null
            }
        }
        val ui = NoUi()
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        val read = ui.lines.indexOfFirst { it.startsWith("🟢 7C6 22B002") }
        assertTrue(read in 1 until ui.lines.indexOfFirst { it == "   ✔ 7C6 : 256 testés, 1 réponse(s)" })
        dir.deleteRecursively()
    }

    @Test fun calculateurToujoursOccupe(): Unit = runBlocking {
        val dir = Files.createTempDirectory("sature").toFile()
        val data = kiaData()
        val car = kia { r -> if (r.startsWith("22")) "7F 22 21" else null }
        data.flags["s22:7C6"] = "oui"
        val ui = NoUi()
        assertEquals(ExplorerEnd.Partial, explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        // Laissé après quelques dizaines de demandes, au lieu d'un jour entier ; reprise au même endroit, sans liste sans fin.
        assertTrue(ui.lines.any { it == "⚠️ 7C6 est occupé sans arrêt : on passe au suivant (relancez pour reprendre)" })
        assertEquals(0, data.progress["22:7C6"])
        assertEquals(0, data.progress["22b0:7C6"])
        assertTrue("${data.unread.size}", data.unread.keys.count { it.startsWith("7C6:22") } <= 3)
        assertTrue(car.sent.count { it.startsWith("22") } < 1_500)
        dir.deleteRecursively()
    }

    @Test fun zoneToujoursOccupeeSautee(): Unit = runBlocking {
        val dir = Files.createTempDirectory("zone").toFile()
        val data = kiaData()
        // 22 B010 à B04F : « patientez » sans suite. Le combiné répond nettement au reste : le balayage va jusqu'au bout.
        val car = kia { r ->
            when {
                !r.startsWith("22B0") -> null
                r.substring(4).toInt(16) in 0x10..0x4F -> "7F 22 78"
                r == "22B080" -> "62 B0 80 12 34"
                else -> "7F 22 31"
            }
        }
        val ui = NoUi()
        explorer(car, data, dir, ui).also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertEquals(0x100, data.progress["22b0:7C6"])
        assertEquals("62B0801234", data.answers.getValue("7C6:22B080").hex)
        assertEquals(0x40, data.unread.keys.count { it.startsWith("7C6:22B0") })
        // Lancements suivants : 40 demandes en attente au plus, chaque fois à partir d'un autre endroit ; les autres raisons
        // sont toujours réessayées.
        data.unread["7C6:22B0F0"] = ExplorerData.UNREAD.getValue(AnswerState.Incomplet)
        fun asked() = car.sent.filter { it.startsWith("22B0") }.map { it.take(6) }.toSet()
        car.sent.clear()
        explorer(car, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertTrue("7C6:22B0F0" !in data.unread)
        assertTrue(asked().size in 41..42)
        car.sent.clear()
        explorer(car, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertTrue("22B04F" in asked())
        dir.deleteRecursively()
    }

    @Test fun reponseTardiveReconnue() {
        fun late(msg: String, req: String) = Explore.late(Explore.bytes(msg), Explore.bytes(req))
        assertEquals("22B002", late("62B0021E02", "22B003"))
        assertEquals("2101", late("6101AA", "2102"))
        assertNull(late("62B0031E02", "22B003")) // la bonne réponse
        assertNull(late("7F2231", "22B003"))
        assertNull(late("6101AA", "22B003")) // autre service
        assertNull(late("62B002", "22B003")) // sans valeur
        assertNull(late("410C1AF8", "010D"))
    }

    /** Exploration d'une version précédente (fichier au format 1) : 71A (réponses sur 71B) arrêté en plein balayage, conclusions vides. */
    private fun oldExploration(dir: File) {
        val d = kiaData(Ecu("71A", Bus.Can11, 0x71A, 0x71B, "kwp"))
        d.flags["marque"] = "Kia"
        d.flags["can29"] = "0"; d.flags["k"] = "0"
        d.flags["s22:7C6"] = "non"; d.flags["s22:71A"] = "oui"; d.flags["s23:7C6"] = "aucun format accepté"
        d.flags["reprise"] = "11/13"; d.flags["reprise_etape"] = "Identifiants 22 xxxx (balayage complet)"
        d.flags["faites"] = "Codes défaut avant le balayage|Mesures OBD standard|Relevé des blocs (début)"
        d.faults["avant"] = mapOf("7E0" to "01012360")
        d.flags["dtc:7E0"] = "1800FF00"
        d.progress["can29"] = 0x100; d.progress["k_rapide"] = 254; d.progress["k_lent"] = 27
        d.progress["22:71A"] = 8850; d.progress["21:71A"] = 0x100; d.progress["21:7E0"] = 0x100; d.progress["21:7C6"] = 0x100
        d.answers["71A:22F400"] = Resp("62F4000A", "", "")
        d.answers["7E0:2101"] = Resp("6101102030", "", "")
        d.answers["OBD:010D"] = Resp("410D00", "", "")
        d.flags["s23:7E0"] = "calculateur occupé"
        d.refusals["7E0:2101"] = "calculateur occupé"; d.refusals["7E0:2102"] = "calculateur occupé"; d.refusals["7E0:2104"] = "conditions non remplies"
        d.format = 1
        d.save(json(dir))
    }

    private val ecu71A = FakeEcu("71B", mapOf("3E00" to "7E 00", "1081" to "50 81", "22F400" to "62 F4 00 0A", "22F401" to "62 F4 01 " + text("LONGUE REPONSE"))) { r ->
        "7F ${r.take(2)} ${if (r.startsWith("22")) "31" else "11"}"
    }

    @Test fun ancienneExplorationFluxRefuse(): Unit = runBlocking {
        val dir = Files.createTempDirectory("ancienne").toFile()
        oldExploration(dir)
        val car = kia(mapOf("22B002" to "62 B0 02 1E 02"), mapOf("71A" to ecu71A))
        val data = ExplorerData.load(json(dir))
        assertEquals(1, data.format)
        val ui = NoUi()
        val ex = explorer(car, data, dir, ui)
        assertTrue(ex.prepare())
        // Le boîtier refusait le contrôle de flux des versions précédentes : 71A repart de zéro, le moteur (écart + 8) non.
        assertEquals("refusé", data.flags["flux"])
        assertNull(data.progress["22:71A"]); assertNull(data.progress["21:71A"])
        assertEquals("62F4000A", data.answers.getValue("71A:22F400").hex)
        assertTrue(ui.lines.any { it.startsWith("↩️ Longues réponses perdues") && "71A" in it && "7E0" !in it })
        // Conclusions vides oubliées, le reste gardé.
        for (f in listOf("can29", "k", "s22:7C6", "s23:7C6")) assertNull(f, data.flags[f])
        assertEquals("2", data.flags["can11"]); assertEquals("oui", data.flags["s22:71A"])
        assertEquals("11/13", data.flags["reprise"])
        assertEquals(ExplorerEnd.Done, ex.stationary("test", "Picanto"))
        assertEquals("62F401" + Explore.hex("LONGUE REPONSE".map { it.code }.toIntArray()), data.answers.getValue("71A:22F401").hex)
        assertEquals(Explore.UDS_TOTAL, data.progress["22:71A"])
        assertEquals("0", data.flags["k"])
        // Une seule fois : au lancement suivant, rien n'est oublié.
        val back = ExplorerData.load(json(dir))
        assertEquals(ExplorerData.FORMAT, back.format)
        val ui2 = NoUi()
        assertTrue(explorer(car, back, dir, ui2).prepare())
        assertEquals("0", back.flags["k"]); assertEquals(Explore.UDS_TOTAL, back.progress["22:71A"])
        assertTrue(ui2.lines.isEmpty())
        dir.deleteRecursively()
    }

    @Test fun ancienneExplorationFluxAccepte(): Unit = runBlocking {
        val dir = Files.createTempDirectory("ancienne2").toFile()
        oldExploration(dir)
        val car = kia(others = mapOf("71A" to ecu71A)).also { it.strictFlow = false }
        val data = ExplorerData.load(json(dir))
        // Voiture muette au premier essai : le contrôle attend qu'elle réponde.
        car.off = true
        assertTrue(!explorer(car, data, dir).prepare())
        assertEquals(1, data.format)
        car.off = false
        val ui = NoUi()
        assertTrue(explorer(car, data, dir, ui).prepare())
        // Boîtier tolérant : le long balayage garde son avancement. Les courts sont refaits : une réponse « patientez » ou
        // « occupé » y était comptée comme testée, ou comme un refus.
        assertEquals("accepté", data.flags["flux"])
        assertEquals(8850, data.progress["22:71A"])
        assertNull(data.progress["21:71A"])
        assertEquals(setOf("7E0:2102"), data.unread.keys)
        assertNull(data.flags["s23:7E0"])
        assertEquals(setOf("7E0:2104"), data.refusals.keys)
        assertNull(data.flags["can29"])
        assertTrue(ui.lines.none { it.startsWith("↩️ Longues") })
        dir.deleteRecursively()
    }

    @Test fun codesPasRelusApresLeBalayage() {
        val data = kiaData()
        data.flags["dtc:7E0"] = "1800FF00"; data.flags["dtc:7C6"] = "1800FF00"
        data.faults["avant"] = mapOf("7E0" to "01012360", "7C6" to "0101C060")
        // Contact coupé avant la fin (relevé vide, versions précédentes) : les codes lus avant restent, et rien n'est « identique ».
        data.faults["apres"] = emptyMap()
        val none = data.report("Picanto", "test")
        assertTrue(none, none.contains("| 7E0 | `18 00 FF 00` | `P0123` |"))
        assertTrue(none, none.contains("Rien à comparer.") && !none.contains("Identiques"))
        // Un seul calculateur relu : l'autre garde ses codes, et le rapport dit qu'il n'est pas comparé.
        data.faults["apres"] = mapOf("7E0" to "01012360")
        val part = data.report("Picanto", "test")
        assertTrue(part, part.contains("| 7C6 | `18 00 FF 00` | `${Explore.dtcs(Explore.bytes("580101C060")).single()}` |"))
        assertTrue(part, part.contains("donc pas comparés : `7C6`") && part.contains("Identiques"))
    }

    @Test fun controleDeFluxAutomatique() {
        assertTrue(Explore.autoFlow(Ecu("7C6", Bus.Can11, 0x7C6, 0x7CE, "kwp")))
        assertTrue(!Explore.autoFlow(Ecu("71A", Bus.Can11, 0x71A, 0x71B, "kwp")))
        assertTrue(!Explore.autoFlow(Ecu("6D1", Bus.Can11, 0x6D1, 0x6D2, "kwp")))
        assertTrue(Explore.autoFlow(Ecu("18DA10F1", Bus.Can29, 0x18DA10F1, 0x18DAF110, "uds")))
        assertTrue(!Explore.autoFlow(Ecu("BMW12", Bus.Bmw, 0x12, 0x612, "kwp")))
    }

    @Test fun calculateurMuetEtService22(): Unit = runBlocking {
        val dir = Files.createTempDirectory("muet").toFile()
        // 7D2 muet à tout service 22 ; 7C6 muet au test, mais répond à 22 B002 : balayé en entier, identification 22 F1 xx comprise.
        val car = kia(
            mapOf("22B002" to "62 B0 02 1E 02", "22F18A" to "62 F1 8A 31 32", "225678" to "62 56 78 01"),
            mapOf("7D2" to FakeEcu("7DA", mapOf("3E00" to "7E 00", "1081" to "50 81")) { null }),
        )
        val data = kiaData(Ecu("7D2", Bus.Can11, 0x7D2, 0x7DA, "kwp"))
        assertEquals(ExplorerEnd.Done, explorer(car, data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals("muet", data.flags["s22:7D2"])
        assertEquals("non", data.flags["s22:7E0"])
        assertEquals(listOf("7C6"), data.sweep22().map { it.key })
        assertTrue("7C6:225678" in data.answers)
        assertTrue("7C6:22F18A" in data.answers)
        val report = File(dir, "RAPPORT.md").readText()
        assertTrue(report, report.contains("- Calculateur 7D2 : muet aux demandes 22 xxxx d'essai"))
        assertTrue(report, report.contains("- Calculateur 7C6 : 65280/65280 identifiants 22 xxxx testés ✅"))
        // Résultat du combiné : dans le rapport, et sur la carte d'exploration.
        assertTrue(report, report.contains("- 7C6 (combiné) : 256 testés, 1 réponse(s)"))
        assertEquals("✔ Combiné 7C6 terminé : 256 testés, 1 réponse(s)", com.cardeck.app.screens.clusterText(data.cluster()!!))
        // Réponse enregistrée par une version précédente, test « non » : le calculateur connaît quand même le service.
        val old = kiaData().also { it.flags["s22:7C6"] = "non"; it.answers["7C6:22B002"] = Resp("62B0021E02", "", "") }
        assertEquals(listOf("7C6"), old.sweep22().map { it.key })
        // Une erreur du boîtier ne prouve rien.
        val err = kiaData().also { it.note("7C6", "22B002", Answer(AnswerState.Erreur)) }
        assertTrue(err.sweep22().isEmpty())
        dir.deleteRecursively()
    }

    @Test fun calculateurDisparuEtapeIncomplete(): Unit = runBlocking {
        val dir = Files.createTempDirectory("disparu").toFile()
        // 7D2 ne répond plus du tout, la voiture si : son balayage n'est pas compté comme fait, et l'exploration n'est pas « terminée ».
        val data = kiaData(Ecu("7D2", Bus.Can11, 0x7D2, 0x7DA, "kwp"))
        assertEquals(ExplorerEnd.Partial, explorer(kia(), data, dir).also { assertTrue(it.prepare()) }.stationary("test", "Picanto"))
        assertEquals(0, data.progress["22b0:7D2"])
        assertEquals("Combiné Hyundai / Kia (22 B0 xx)", data.flags["reprise_etape"])
        assertTrue(data.flags.containsKey("faites"))
        dir.deleteRecursively()
    }

    @Test fun cartesMoteurGardeesALExport() {
        val dir = Files.createTempDirectory("cartes").toFile()
        val data = ExplorerData()
        fun drive(name: String, n: Int) {
            data.drives += name
            File(dir, "route/$name").mkdirs()
            File(dir, "route/$name/obd.csv").writeText("t,hex,avance_allumage,charge_calculee,regime\n" + (0 until n).joinToString("") { "$it.000,41,20.000,50.000,2000.000\n" })
        }
        drive("20261201-100000", 300)
        drive("20261202-100000", 5) // trop court : les cartes du précédent restent
        val report = data.report("Picanto", "test", DriveDecode.maps(dir, data.drives))
        assertTrue(report, report.contains("## Cartes moteur (route/20261201-100000)"))
        assertTrue(report, report.contains("| 50 | 20"))
        dir.deleteRecursively()
    }

    @Test fun finDUnEnregistrementEnRoulant(): Unit = runBlocking {
        val dir = Files.createTempDirectory("fin").toFile()
        suspend fun end(prepare: (FakeCar, Explorer) -> Unit): Pair<ExplorerEnd, List<String>> {
            val car = swift(speed = 50)
            val data = ExplorerData().also { it.ecus["7E0"] = Ecu("7E0", Bus.Can11, 0x7E0, 0x7E8, "kwp"); it.bus[0x100] = BusId(1, 1.0, "00") }
            val ui = NoUi()
            val ex = Explorer(Elm327(car).also { it.readOnly = true }, data, dir, ui).also { it.pauseMs = 1 }
            assertTrue(ex.prepare())
            prepare(car, ex)
            return ex.drive("test", "Swift") to ui.lines
        }
        // Contact coupé : 20 s de silence sur une horloge qui ne compte pas le sommeil du téléphone.
        val (silent, lines) = end { car, ex -> car.offAt = "21051"; var t = 0L; ex.clock = { if (car.off) t += 5_000; t } }
        assertEquals(ExplorerEnd.DriveCarSilent, silent)
        assertTrue(lines.any { it.startsWith("⏹ La voiture ne répond plus depuis 20 s") })
        // Liaison perdue pour de bon.
        var dead = false
        val (lost, _) = end { car, _ -> car.fails = { c -> if (c == "21051") dead = true; dead } }
        assertEquals(ExplorerEnd.DriveLinkLost, lost)
        dir.deleteRecursively()
    }

    @Test fun textesDeLExplorateurTraduits() {
        com.cardeck.app.data.I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
        val scan = ExplorerData.ScanB0("7C6", 256, 2, 0)
        val fr = ExplorerEnd.entries.map { it.text } + listOf(
            "❌ " + ExplorerEnd.CarSilent.text, "❌ " + ExplorerEnd.LinkLost.text,
            "Réponses non lues la dernière fois", "Réponses non lues, à réessayer", "Réponses non lues · 7C6:22B002 · 1/3",
            "✔ Toutes les réponses manquantes sont lues", "✔ 2 réponse(s) récupérée(s), 1 toujours non lue(s)",
            "🟡 7C6 22B002 : réponse non lue (a demandé un délai (7F xx 78), puis plus rien)", "🟡 7C6 22B002 : réponse non lue (réponse incomplète (trames perdues))",
            "🟡 7C6 22B002 : réponse non lue (calculateur occupé)", "🟡 7C6 22B002 : réponse non lue (réponse arrivée trop tard)",
            "🟡 7C6 22B002 : réponse non lue (erreur du boîtier)", "🟡 7C6 22B002 : réponse non lue (le boîtier ne répond pas à cette demande)",
            "ℹ️ Ce boîtier ne permet pas de régler le contrôle de flux : certaines longues réponses ne pourront pas être lues",
            "ℹ️ Exploration d'une version précédente : les recherches qui ont pu manquer une réponse sont refaites une fois",
            "↩️ Longues réponses perdues par une version précédente, balayage à refaire : 71A, 6D1 (réponses déjà trouvées gardées)",
            "⚠️ Étape inachevée : le boîtier n'arrive pas à la terminer (relancez pour réessayer)", "⚠️ Le boîtier a perdu ses réglages : remise à zéro du boîtier",
            "⚠️ Écriture BLE sans réponse : remise à zéro du boîtier",
            "7C6 : muet aux demandes de codes défaut", "7C6 : muet aux demandes 22 xxxx d'essai, pas de balayage complet",
            "7C6 : aucune réponse", "7C6 : réponse non lue", "⚠️ 7C6 est occupé sans arrêt : on passe au suivant (relancez pour reprendre)",
            com.cardeck.app.screens.clusterText(scan), com.cardeck.app.screens.clusterText(ExplorerData.ScanB0("7C6", 256, 2, 1)),
            com.cardeck.app.screens.clusterText(ExplorerData.ScanB0("7C6", 100, 2, 0)), com.cardeck.app.screens.clusterText(ExplorerData.ScanB0("7C6", 100, 2, 1)),
            "Si vous ne cherchiez que le combiné, vous pouvez arrêter maintenant.",
        )
        val left = Regex("réponse|boîtier|voiture|combiné|testés|non lue|muet|balayage", RegexOption.IGNORE_CASE)
        try {
            for (l in com.cardeck.app.data.Lang.entries.drop(1)) {
                com.cardeck.app.data.I18n.lang = l
                val bad = fr.filter { com.cardeck.app.data.tr(it) == it || left.containsMatchIn(com.cardeck.app.data.tr(it)) }
                assertTrue("${l.code} : ${bad.map { it to com.cardeck.app.data.tr(it) }}", bad.isEmpty())
            }
        } finally { com.cardeck.app.data.I18n.lang = com.cardeck.app.data.Lang.Fr }
    }
}
