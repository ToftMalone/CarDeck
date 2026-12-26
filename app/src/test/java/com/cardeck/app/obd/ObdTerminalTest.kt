package com.cardeck.app.obd

import com.cardeck.app.data.I18n
import com.cardeck.app.data.Lang
import com.cardeck.app.screens.terminalText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ObdTerminalTest {
    private class Fake(private val answers: Map<String, String>) : ObdTransport {
        override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()
        override suspend fun open() {}
        override suspend fun send(data: ByteArray) {
            val cmd = String(data).trim()
            sent += cmd
            incoming.trySend("${answers[cmd] ?: "OK"}\r\r>".toByteArray())
        }
        override fun close() {}
    }

    private val base = mapOf("ATZ" to "ELM327 v1.5", "0100" to "41 00 BE 3F A8 13", "ATDPN" to "A6", "ATDP" to "AUTO, ISO 15765-4 (CAN 11/500)")

    private fun run(cmd: String, answer: String, dpn: String = "A6"): Pair<TerminalEntry, List<String>> = runBlocking {
        val f = Fake(base + ("ATDPN" to dpn) + (cmd to answer))
        val e = Elm327(f).apply { readOnly = true }
        e.init(); e.probe()
        f.sent.clear()
        TerminalSession.exchange(e, (ObdTerminal.parse(cmd) as TerminalInput.Command).text) to f.sent
    }

    @Test fun calIdDeDeuxCalculateurs() {
        // Moteur et boîte répondent en même temps : trames mélangées, triées par en-tête.
        val (r, _) = run("0904", "7E8 10 13 49 04 01 33 39 31\r7E9 10 13 49 04 01 54 43 55\r7E8 21 30 31 2D 30 34 41 42\r7E9 21 31 00 00 00 00 00 00\r7E8 22 31 32 00 00 00 00 00\r7E9 22 00 00 00 00 00 00 00")
        assertEquals(listOf(TerminalInfo("Moteur", "CAL ID", "39101-04AB12"), TerminalInfo("Boîte de vitesses", "CAL ID", "TCU1")), r.infos)
    }

    @Test fun cvn() {
        assertEquals(listOf(TerminalInfo("Moteur", "CVN", "0A1B2C3D")), run("0906", "7E8 07 49 06 01 0A 1B 2C 3D").first.infos)
        // Deux logiciels, donc deux CVN ; « réponse en préparation » d'abord, ignorée.
        val two = run("0906", "7E8 03 7F 09 78\r7E8 10 0B 49 06 02 0A 1B 2C\r7E8 21 3D 00 00 12 34 55 55").first.infos
        assertEquals(listOf("0A1B2C3D", "00001234"), two.map { it.value })
        // En-têtes masqués par l'utilisateur (ATH0) : traduit quand même, sans nom de calculateur.
        assertEquals(listOf(TerminalInfo("", "CVN", "0A1B2C3D")), run("0906", "49 06 01 0A 1B 2C 3D").first.infos)
        // Ligne K : une ligne par morceau de 4 octets.
        assertEquals("0A1B2C3D", run("0906", "48 6B 10 49 06 01 0A 1B 2C 3D 55", "3").first.infos.single().value)
        assertEquals("ABCDEFGH", run("0904", "48 6B 10 49 04 01 41 42 43 44 55\r48 6B 10 49 04 02 45 46 47 48 55", "3").first.infos.single().value)
    }

    /** Boîtier scripté : chaque commande consomme ses réponses dans l'ordre ; « ~ » = pas d'invite tant qu'aucun espace n'arrive. */
    private class Script(private val script: Map<String, MutableList<String>>) : ObdTransport {
        override val incoming = Channel<ByteArray>(Channel.UNLIMITED)
        val sent = mutableListOf<String>()
        private var open = false
        override suspend fun open() {}
        override suspend fun send(data: ByteArray) {
            val s = String(data)
            if (open) { open = false; incoming.trySend("STOPPED\r\r>".toByteArray()); return }
            sent += s.trim()
            val r = script[s.trim()]?.removeFirstOrNull() ?: "OK"
            if (r.startsWith("~")) { open = true; incoming.trySend(r.drop(1).toByteArray()) } else incoming.trySend("$r\r\r>".toByteArray())
        }
        override fun close() {}
    }

    @Test fun reponseEnAttente() = runBlocking {
        // Le clone rend la main après 7F 09 78 : CarDeck écoute ce calculateur, la réponse courte arrive.
        val a = Script(mapOf("0906" to mutableListOf("7E8 03 7F 09 78"), "ATMA" to mutableListOf("~7E8 03 7F 09 78 \r7E8 07 49 06 01 0A 1B 2C 3D \r")))
        val r = TerminalSession.exchange(Elm327(a).apply { readOnly = true }, "0906")
        assertEquals("0A1B2C3D", r.infos.single().value)
        assertEquals(ObdTerminal.WAITED, r.note)
        assertEquals(listOf("0906", "ATCRA7E8", "ATMA", "ATCRA"), a.sent)
        assertTrue("7E8 03 7F 09 78" in r.raw && "7E8 07 49 06" in r.raw)
        // Réponse longue : la demande est renvoyée une fois prête.
        val b = Script(mapOf(
            "0904" to mutableListOf("7E8 03 7F 09 78", "7E8 10 13 49 04 01 41 42 43\r7E8 21 44 45 46 47 48 49 4A\r7E8 22 4B 4C 4D 4E 4F 50 55"),
            "ATMA" to mutableListOf("~7E8 10 13 49 04 01 41 42 43 \r"),
        ))
        assertEquals("ABCDEFGHIJKLMNOP", TerminalSession.exchange(Elm327(b).apply { readOnly = true }, "0904").infos.single().value)
        assertEquals(listOf("0904", "ATCRA7E8", "ATMA", "ATCRA", "0904"), b.sent)
    }

    @Test fun reponseBruteCompleteEtDelai() = runBlocking {
        val full = Script(mapOf("0100" to mutableListOf("SEARCHING...\r7E8 06 41 00 BE 3F A8 13\r7E9 06 41 00 80 00 00 01")))
        assertEquals("SEARCHING...\n7E8 06 41 00 BE 3F A8 13\n7E9 06 41 00 80 00 00 01", TerminalSession.exchange(Elm327(full).apply { readOnly = true }, "0100").raw)
        // Pas d'invite : interruption par un espace, puis le boîtier est de nouveau prêt.
        val slow = Script(mapOf("ATMA" to mutableListOf("~350 01 02 \r")))
        val r = Elm327(slow).apply { readOnly = true }.terminal("ATMA", 200)
        assertTrue(r.interrupted && r.text.startsWith("350 01 02") && r.text.endsWith("STOPPED"))
    }

    @Test fun autresReponses() {
        assertEquals("P0420", run("03", "7E8 04 43 01 04 20").first.infos.single().value)
        assertEquals("Aucun code", run("03", "7E8 02 43 00").first.infos.single().value)
        assertEquals("83 °C", run("0105", "7E8 03 41 05 7B").first.infos.single().value)
        assertEquals("Refus du calculateur" to "identifiant inconnu", run("0906", "7E8 03 7F 09 12").first.infos.single().let { it.label to it.value })
        assertEquals("calculateur occupé", run("0906", "7E8 03 7F 09 21").first.infos.single().value)
        val none = run("0906", "NO DATA").first
        assertTrue(none.infos.isEmpty() && none.note!!.startsWith("Aucune réponse"))
        assertEquals("12.4V", run("ATRV", "12.4V").first.let { assertTrue(it.infos.isEmpty() && it.note == null); it.raw })
    }

    @Test fun rienNEstEcritDansLaVoiture() {
        val ok = setOf(0x01, 0x02, 0x03, 0x06, 0x07, 0x09, 0x0A)
        for (svc in 0..0xFF) {
            val r = ObdTerminal.parse("%02X01".format(svc))
            if (svc in ok) assertTrue(r is TerminalInput.Command) else assertEquals(TerminalInput.Refused(ObdTerminal.READ_ONLY), r)
        }
        assertEquals("0904", (ObdTerminal.parse(" 09 04 ") as TerminalInput.Command).text)
        assertEquals("ATSH7E0", (ObdTerminal.parse("at sh 7e0") as TerminalInput.Command).text)
        // Un retour chariot caché ne sépare jamais deux commandes : la suite est jugée d'un bloc.
        assertEquals("090404", (ObdTerminal.parse("0904\r04") as TerminalInput.Command).text)
        for (bad in listOf("", "bonjour", "0", "09;04", "09\u000004", "ATPP0CSV23", "AT@3ABC", "ATLP", "ATSPB", "ATSPAC", "ATTPB", "ATPBC001", "ATCV1234", "STSBR1"))
            assertTrue(bad, ObdTerminal.parse(bad) is TerminalInput.Refused)
        // Adresse des airbags : refusée par la liste blanche du boîtier.
        assertFalse("ATSH7F1" in run("ATSH7F1", "OK").second)
    }

    @Test fun partageSansVinEtTraduit() {
        val vin = "KNABE511ACT123456"
        val hex = vin.map { "%02X".format(it.code) }
        val (r, _) = run("0902", "7E8 10 14 49 02 01 ${hex.take(3).joinToString(" ")}\r7E8 21 ${hex.subList(3, 10).joinToString(" ")}\r7E8 22 ${hex.drop(10).joinToString(" ")}")
        assertEquals(vin, r.infos.single().value)
        val shared = terminalText(listOf(r), vin)
        assertFalse(vin in shared)
        assertTrue(Regex("^\\[\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d\\.\\d{3}] > 0902\n").containsMatchIn(shared))
        assertFalse(hex.drop(10).joinToString(" ") in shared)
        try {
            I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
            I18n.lang = Lang.En
            assertTrue("Engine · CAL ID = X" in terminalText(listOf(TerminalEntry("0904", "", listOf(TerminalInfo("Moteur", "CAL ID", "X")))), null))
            for (s in listOf(ObdTerminal.READ_ONLY, ObdTerminal.RAW_FRAMES, ObdTerminal.adapterMessage("NO DATA")!!, ObdTerminal.INTERRUPTED, ObdTerminal.WAITED, ObdTerminal.STILL_PENDING, (ObdTerminal.parse("ATLP") as TerminalInput.Refused).reason, "Refus du calculateur"))
                assertTrue(s, com.cardeck.app.data.tr(s) != s)
        } finally { I18n.lang = Lang.Fr }
    }
}
