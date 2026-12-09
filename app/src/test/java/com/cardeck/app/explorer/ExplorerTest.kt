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
    private var header = "7DF"
    private var cea: Int? = null
    override suspend fun send(data: ByteArray) {
        val cmd = String(data).trim()
        sent += cmd
        if (cmd == stopAt) { stopAt = null; throw CancellationException("Arrêter") }
        val r = when {
            cmd == "ATZ" -> { header = "7DF"; cea = null; "ELM327 v1.5" }
            cmd == "ATDPN" -> "A6"
            cmd == "ATDP" -> "AUTO, ISO 15765-4 (CAN 11/500)"
            cmd == "ATFI" || cmd == "ATSI" -> "BUS INIT: ...ERROR"
            cmd == "ATMA" -> bus
            cmd.startsWith("ATSH") -> { header = cmd.removePrefix("ATSH"); "OK" }
            cmd.startsWith("ATCEA") -> { cea = cmd.removePrefix("ATCEA").takeIf { it.isNotEmpty() }?.toInt(16); "OK" }
            cmd.startsWith("AT") -> "OK"
            else -> {
                val req = if (cmd.length % 2 == 1) cmd.dropLast(1) else cmd
                when (header) {
                    "7DF" -> broadcast[req]?.let { frames("7E8", it) } ?: "NO DATA"
                    "6F1" -> cea?.let { a ->
                        if (req == "3E00") bmwProbes += a
                        ecus["BMW%02X".format(a)]?.let { e -> (e.answers[req] ?: e.unknown(req))?.let { bmwFrame(e.rx, it) } }
                    } ?: "NO DATA"
                    else -> ecus[header]?.let { e -> (e.answers[req] ?: e.unknown(req))?.let { frames(e.rx, it) } } ?: "NO DATA"
                }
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

/** Picanto TA 2012, bloc 21 01 du moteur, moteur au ralenti (relevé réel). */
private const val PICANTO_ENGINE = "61 01 D9 ED 70 00 B9 B9 00 DD 08 61 00 00 00 00 29 02 D2 41 80 26 0F 00 00 11 00 B3 00 00 52 00 00 9C 00 79 DB 00 00 00 00 00 00 00 00 00 00 00 00 00"

/** Même bloc, moteur arrêté, contact mis (relevé réel). */
private const val PICANTO_ENGINE_OFF = "61 01 D9 ED 70 00 AC AB 00 00 00 57 00 00 00 00 1F 03 BD 62 A0 1D 03 00 00 18 00 A5 00 00 4B 00 00 98 00 7B CF 00 00 00 00 00 00 00 00 00 00 00 00 00"

/** Picanto TA 2012, bloc 21 01 de l'ABS, les quatre roues à 15 km/h (relevé réel). */
private const val PICANTO_ABS = "61 01 DF E3 FF 07 0D 3A 0F 07 01 E2 FF 0F 0F 0F 0F FF FF FF 00 F4 04 FC 00 00 00 00 5B F5 00 28 00 02 02 C7 FC FF D7"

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
        val (src, d) = Explore.kDecode("83 F1 40 5A 8A 31 C0")!!
        assertEquals(0x40, src)
        assertEquals("5A8A31", Explore.hex(d))
        assertNull(Explore.kDecode("48 6B 10 41 0C"))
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
        assertEquals("non", data.flags["s22:7E0"])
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
        // Profil sans marque : ni adressage BMW, ni recherche Hyundai / Kia.
        assertTrue(car.sent.none { it.startsWith("ATCEA") })
        assertTrue(car.bmwProbes.isEmpty())
        assertEquals(13, ui.steps.size)
        assertTrue(ui.steps.none { it.contains("BMW") || it.contains("Hyundai") })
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
        assertTrue(ui2.steps.none { it.contains("Hyundai") })
        dir.deleteRecursively()
    }

    /** Picanto TA (relevés réels) : moteur et ABS muets sur tout, sauf sur leur bloc 21 01. */
    private fun picanto() = FakeCar(
        ecus = mapOf(
            "7E0" to FakeEcu("7E8", mapOf("2101" to PICANTO_ENGINE)) { null },
            "7D1" to FakeEcu("7D9", mapOf("2101" to PICANTO_ABS)) { null },
        ),
        broadcast = mapOf(
            "0100" to "41 00 BE 3F A8 13", "010C" to "41 0C 08 DD", "010B" to "41 0B 42", "0105" to "41 05 7E", "010F" to "41 0F 52", "010D" to "41 0D 0F",
            "03" to "43 00", "07" to "47 00", "0A" to "4A 00",
        ),
    )

    @Test fun kiaPicanto(): Unit = runBlocking {
        val car = picanto()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("picanto").toFile()
        val data = ExplorerData()
        data.flags["bus"] = "0"
        data.flags["k"] = "0"
        val ui = NoUi()
        val ex = Explorer(e, data, dir, ui, "Kia").also { it.pauseMs = 0 }
        assertTrue(ex.prepare())
        ex.stationary("test", "Picanto")

        // Muets sur les demandes de la recherche CAN 11 bits : trouvés par l'étape Hyundai / Kia, avec leur bloc 21 01.
        assertTrue(ui.steps.contains("Calculateurs Hyundai / Kia connus"))
        assertEquals("0", data.flags["can11"])
        assertEquals(setOf("7E0", "7D1"), data.ecus.keys)
        assertEquals(0x7E8, data.ecus.getValue("7E0").rx)
        assertEquals(0x7D9, data.ecus.getValue("7D1").rx)
        assertEquals("kwp", data.ecus.getValue("7E0").proto)
        assertTrue(ui.lines.contains("🟢 0x7E0 → 0x7E8 · Moteur · KWP"))
        assertTrue(ui.lines.contains("🟢 0x7D1 → 0x7D9 · ABS / ESP · KWP"))
        assertEquals("2", data.flags["hk"])
        assertEquals("Kia", data.flags["marque"])
        assertEquals(PICANTO_ENGINE.replace(" ", ""), data.answers.getValue("7E0:2101").hex)
        assertEquals(PICANTO_ABS.replace(" ", ""), data.answers.getValue("7D1:2101").hex)
        // Muets sur tout le reste : les balayages vont quand même au bout (le calculateur répond encore à son bloc).
        for (c in listOf("7E0", "7D1")) {
            assertEquals(HyundaiKia.BLOCKS.size, data.progress["21hk:$c"])
            assertEquals(HyundaiKia.DIDS.size, data.progress["22hk:$c"])
            assertEquals(0x100, data.progress["1A:$c"])
            assertEquals(0x100, data.progress["21:$c"])
        }
        assertTrue(ui.lines.none { it.contains("ne répond plus") })
        // Mesures décodées, à côté des mêmes mesures en OBD standard.
        assertTrue(ui.lines.contains("📐 Régime : 567 tr/min (OBD : 567 tr/min)"))
        assertTrue(ui.lines.contains("📐 Régime de ralenti visé : 970 tr/min"))
        assertTrue(ui.lines.contains("📐 Pression collecteur (MAP) : 65,8 kPa (OBD : 66,0 kPa)"))
        assertTrue(ui.lines.contains("📐 Temp. liquide : 86,3 °C (OBD : 86,0 °C)"))
        assertTrue(ui.lines.contains("📐 Temp. admission : 42,8 °C (OBD : 42,0 °C)"))
        assertTrue(ui.lines.contains("📐 Temp. huile : 116,3 °C"))
        assertTrue(ui.lines.contains("📐 Roue arrière droite : 15 km/h (OBD : 15 km/h)"))
        // Lecture seule, et rien de BMW.
        val services = car.sent.filter { !it.startsWith("AT") }.map { it.take(2) }.toSet()
        assertTrue("Services : $services", services.all { it in setOf("01", "03", "06", "07", "09", "0A", "10", "13", "18", "19", "1A", "21", "22", "23", "3E") })
        assertTrue(car.sent.filter { it.startsWith("10") }.all { it.startsWith("1001") || it.startsWith("1081") })
        assertTrue(car.sent.none { it.startsWith("ATCEA") })
        // Rapport : calculateurs reconnus à leur adresse, mesures décodées avec la référence OBD du même relevé.
        val report = File(dir, "RAPPORT.md").readText()
        assertTrue(report.contains("| `7E0` | `7E8` | CAN 11 bits | KWP | *à identifier (d'habitude : Moteur chez Hyundai / Kia)* |"))
        assertTrue(report.contains("## Mesures décodées (formules Hyundai / Kia connues)"))
        assertTrue(report.contains("| Temp. liquide | `7E0:2101` | 25 | octet × 0,75 − 48 | 86,3 °C | 86,0 °C |"))
        assertTrue(report.contains("| Temp. huile | `7E0:2101` | 34 | octet × 0,75 − 48 | 116,3 °C | — |"))
        assertTrue(report.contains("| Roue avant gauche | `7D1:2101` | 11 | octet | 15 km/h | 15 km/h |"))

        // Deuxième passage : rien n'est recherché à nouveau, les mesures sont relues.
        val before = car.sent.size
        val ui2 = NoUi()
        Explorer(e, data, dir, ui2, "Kia").also { assertTrue(it.prepare()) }.stationary("test", "Picanto")
        assertTrue(ui2.lines.contains("✔ Déjà fait : 2 calculateur(s)"))
        assertTrue(ui2.lines.contains("📐 Temp. huile : 116,3 °C"))
        assertTrue(car.sent.subList(before, car.sent.size).none { it == "ATCM600" })
        dir.deleteRecursively()
    }

    @Test fun ligneKHyundaiKiaReveilLentPartout(): Unit = runBlocking {
        val car = FakeKCar()
        val e = Elm327(car)
        e.readOnly = true
        val dir = Files.createTempDirectory("klinekia").toFile()
        val data = ExplorerData()
        fun slowInits(from: Int) = car.sent.subList(from, car.sent.size).filter { it.startsWith("ATIIA") }.map { it.removePrefix("ATIIA").toInt(16) }.toSet()
        // Autre marque : réveil lent aux 27 adresses habituelles.
        Explorer(e, data, dir, NoUi()).findK()
        val usual = slowInits(0)
        assertEquals(27, usual.size)
        assertEquals("1", data.flags["k"])
        // Profil Kia : la recherche déjà finie reprend au réveil lent de toutes les autres adresses, sans refaire les premières.
        val before = car.sent.size
        Explorer(e, data, dir, NoUi(), "Kia").findK()
        val more = slowInits(before)
        assertEquals(227, more.size)
        assertTrue(more.none { it in usual || it == 0xF1 })
        assertEquals(254, data.progress["k_lent"])
        assertEquals("1", data.flags["k"])
        // Puis plus rien à refaire.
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

    @Test fun decodagesHyundaiKia() {
        fun values(key: String, p: String) = HyundaiKia.decode(key, Explore.bytes(p)).associate { it.first.name to it.second }
        val idle = values("7E0:2101", PICANTO_ENGINE)
        assertEquals(567.25, idle.getValue("Régime"), 1e-9)
        assertEquals(970.0, idle.getValue("Régime de ralenti visé"), 1e-9)
        assertEquals(65.82031, idle.getValue("Pression collecteur (MAP)"), 1e-5)
        assertEquals(86.25, idle.getValue("Temp. liquide"), 1e-9)
        assertEquals(42.75, idle.getValue("Temp. admission"), 1e-9)
        assertEquals(116.25, idle.getValue("Temp. huile"), 1e-9)
        val off = values("7E0:2101", PICANTO_ENGINE_OFF)
        assertEquals(0.0, off.getValue("Régime"), 1e-9)
        assertEquals(870.0, off.getValue("Régime de ralenti visé"), 1e-9)
        assertEquals(98.73828, off.getValue("Pression collecteur (MAP)"), 1e-5)
        assertEquals(75.75, off.getValue("Temp. liquide"), 1e-9)
        assertEquals(44.25, off.getValue("Temp. admission"), 1e-9)
        assertEquals(107.25, off.getValue("Temp. huile"), 1e-9)
        assertEquals(listOf(15.0, 15.0, 15.0, 15.0, 15.0), HyundaiKia.decode("7D1:2101", Explore.bytes(PICANTO_ABS)).map { it.second })
        // Relevés d'un trajet réel : vitesse du bloc 21 02, rapport engagé et vitesse fine du 21 14, pression atmosphérique,
        // temps depuis le démarrage, vitesse et régime vus par la direction assistée.
        assertEquals(61.25, values("7E0:2102", "61 02 A3 2E 00 00 AB 00 79 00 00 00 00 00 31 84 06").getValue("Vitesse"), 1e-9)
        val gear = values("7E0:2114", "61 14 FF BF DB F0 2F 0E EE 00 EE 00 95 0D 14 EC 7E 0E 00 00 00 03 0A 1E")
        assertEquals(3.0, gear.getValue("Rapport engagé"), 1e-9)
        assertEquals(60.078125, gear.getValue("Vitesse"), 1e-9)
        assertEquals("3", HyundaiKia.FIELDS.getValue("7E0:2114")[0].text(3.0))
        assertEquals(102.0, values("7E0:2113", "61 13" + " 00".repeat(39) + " CC").getValue("Pression atmosphérique"), 1e-9)
        assertEquals(201.9, values("7E0:2119", "61 19" + " 00".repeat(18) + " E3 07").getValue("Temps depuis le démarrage"), 1e-9)
        assertEquals(mapOf("Vitesse" to 55.0, "Régime" to 2640.0), values("7D4:21A2", "61 A2 7A 71 02 37 84 03 00 00"))
        assertEquals(mapOf("Vitesse" to 56.0, "Régime" to 2670.0), values("7D4:21A6", "61 A6 00 38 0A 6E 00 37"))
        // Bloc inconnu, réponse trop courte ou refus : rien.
        assertTrue(HyundaiKia.decode("7E0:2103", Explore.bytes(PICANTO_ENGINE)).isEmpty())
        assertTrue(HyundaiKia.decode("7E0:2101", Explore.bytes("61 01 D9 ED")).isEmpty())
        assertTrue(HyundaiKia.decode("7E0:2101", Explore.bytes("7F 21 12")).isEmpty())
        // Bus moteur : EMS11 (régime, vitesse), EMS12 (température d'eau), WHL_SPD11 (roues, 14 bits).
        val ems11 = HyundaiKia.busValues(0x316, Explore.bytes("05 1E 2C 0C 1E 00 32 00"))
        assertEquals(listOf("📐 Régime : 779 tr/min (bus 0x316)", "📐 Vitesse : 50 km/h (bus 0x316)"), ems11.take(2).map { HyundaiKia.busLine(0x316, it) })
        assertEquals(listOf(11.71875, 0.0), ems11.drop(2).map { it.value })
        assertEquals(listOf(86.25, -15.0235, 0.0), HyundaiKia.busValues(0x329, Explore.bytes("00 B3 00 00 00 00 00 00")).map { it.value })
        // Trames vérifiées sur la Picanto TA 1.0 : moteur (0A0, 0A1, 260, 2A0, 545) et roues de l'ABS (580).
        fun bus(id: Int, hex: String) = HyundaiKia.busValues(id, Explore.bytes(hex)).associate { it.name to it.value }
        assertEquals(mapOf("Charge moteur" to 20.0, "Temp. liquide" to 88.0, "Régime" to 850.0, "Vitesse" to 50.0, "Papillon" to 40.0),
            bus(0x0A0, "33 80 48 0D 32 66 02 00"))
        assertEquals(mapOf("Correction carburant court terme" to 0.0, "Correction carburant long terme" to 6.25), bus(0x0A1, "80 88 00 00 2D 00 00 00"))
        assertEquals(mapOf("Couple réel" to 25.0, "Couple demandé" to 50.0, "Avance à l'allumage" to 9.375), bus(0x260, "00 40 80 30 00 00 78 00"))
        assertEquals(mapOf("Temp. admission" to 24.0), bus(0x2A0, "00 00 60 00 00 00 00 00"))
        val ems14 = bus(0x545, "00 50 00 8C 40 01 40 01")
        assertEquals(3.6864, ems14.getValue("Consommation instantanée"), 1e-9)
        assertEquals(14.21875, ems14.getValue("Tension du système"), 1e-9)
        assertEquals(listOf(50.0, 50.125, 49.875, 511.875), HyundaiKia.busValues(0x580, Explore.bytes("00 12 90 11 19 8F F1 FF")).map { it.value })
        assertEquals("📐 Roue 2 : 50,1 km/h (bus 0x580)", HyundaiKia.busLine(0x580, HyundaiKia.busValues(0x580, Explore.bytes("00 12 90 11 19 8F F1 FF"))[1]))
        assertTrue(HyundaiKia.busValues(0x580, Explore.bytes("00 12 90")).isEmpty())
        assertEquals(listOf(50.0, 50.0, 0.0, 511.96875), HyundaiKia.busValues(0x386, Explore.bytes("40 46 40 06 00 C0 FF FF")).map { it.value })
        assertTrue(HyundaiKia.busValues(0x4F1, Explore.bytes("00 00 00 00")).isEmpty())
        assertTrue(HyundaiKia.concerns("Kia") && HyundaiKia.concerns("Hyundai") && !HyundaiKia.concerns("BMW") && !HyundaiKia.concerns(null))
    }
}
