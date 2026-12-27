package com.cardeck.app.obd

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** Prise de contact avec la voiture, boîtier déjà connecté : une voiture muette ou lente à trouver ne coupe jamais la liaison. */
class ContactTest {
    @Test fun voitureCanTrouveeSansRecherche() {
        // BMW M135i avec un vLinker : la recherche automatique y dure 11 s, plus que l'attente d'une demande (8 s).
        val t = TempsVirtuel()
        t.run {
            val bus = BoitierSimule(this)
            val e = Elm327(bus)
            e.init()
            val before = t.now
            assertTrue(e.contact(search = true))
            assertTrue("prise de contact en ${t.now - before} ms", t.now - before < 1_000)
            assertEquals("6", e.foundProtocol)
            assertEquals(800.0, e.rpm()!!, 0.01)
            assertTrue("ATSP0" !in bus.sent)
        }
    }

    @Test fun rechercheLongueMeneeASonTerme() = TempsVirtuel().run {
        // Voiture sur un autre protocole que le plus courant : la recherche de 25 s aboutit, puis son résultat est imposé.
        val bus = BoitierSimule(this, protocol = "7", searchMs = 25_000)
        val e = Elm327(bus)
        e.init()
        assertTrue(e.contact(search = true))
        assertEquals("7", e.foundProtocol)
        assertEquals("ATSP7", bus.sent.last { it.startsWith("ATSP") })
        assertEquals(800.0, e.rpm()!!, 0.01)
    }

    @Test fun echangeAbandonneAuMilieuDesReglages() = TempsVirtuel().run {
        val bus = BoitierSimule(this)
        val e = Elm327(bus)
        e.init()
        assertTrue(e.contact(search = true))
        assertFalse(e.unsettled)
        e.rpm(); e.voltage()
        assertFalse(e.unsettled)
        // Diagnostic arrêté net sur l'adresse d'un calculateur : la voiture paraîtrait muette, la liaison est à refaire.
        val scan = launch { e.raw("ATSH7A3"); delay(60_000) }
        delay(500)
        scan.cancel()
        assertTrue(e.unsettled)
        // Remis à zéro (exploration, terminal) : rien à refaire.
        assertTrue(e.reset(search = false))
        assertFalse(e.unsettled)
    }

    @Test fun boitierIncapableDeDireSonProtocole() = TempsVirtuel().run {
        // Vieux clone (ATDPN : « ? »), voiture en CAN 29 bits : trouvée en automatique, elle y reste. Imposer le CAN 11 bits,
        // jamais confirmé, la rendrait muette.
        val bus = BoitierSimule(this, protocol = "7", number = "?")
        val e = Elm327(bus)
        e.init()
        assertTrue(e.contact(search = true))
        assertNull(e.foundProtocol)
        assertEquals("ATSP0", bus.sent.last { it.startsWith("ATSP") })
        assertEquals(800.0, e.rpm()!!, 0.01)
        assertTrue(e.contact(search = false))
        // Même chose après une remise à zéro (fin d'une exploration).
        assertTrue(e.reset(search = false))
        assertEquals("ATSP0", bus.sent.last { it.startsWith("ATSP") })
    }

    @Test fun protocoleRetenuEssayeEnPremier() = TempsVirtuel().run {
        val bus = BoitierSimule(this, protocol = "7")
        val e = Elm327(bus)
        e.init("7")
        assertTrue(e.contact(search = false))
        assertEquals(listOf("ATSP7"), bus.sent.filter { it.startsWith("ATSP") })
    }

    @Test fun demandeTropLongueInterrompueSansPerdreLeBoitier() = TempsVirtuel().run {
        val bus = BoitierSimule(this)
        val e = Elm327(bus)
        e.init()
        e.raw("ATSP0")
        // 8 s dépassées en pleine recherche : pas de valeur, mais le boîtier est toujours là et répond à la suite.
        assertNull(e.rpm())
        assertEquals("OK", e.raw("ATSP6"))
        assertEquals(800.0, e.rpm()!!, 0.01)
    }

    @Test fun contactCoupePuisMis() {
        val t = TempsVirtuel()
        t.run {
            val bus = BoitierSimule(this).apply { ignition = false }
            val e = Elm327(bus)
            e.init()
            assertFalse(e.contact(search = true))
            assertNull(e.foundProtocol)
            // Essais suivants : sans recherche, courts, et sans régler de nouveau le protocole (écrit en mémoire du boîtier).
            assertFalse(e.contact(search = false))
            val settings = bus.sent.count { it.startsWith("ATSP") }
            val before = t.now
            repeat(3) { assertFalse(e.contact(search = false)) }
            assertTrue(t.now - before < 4_000)
            assertEquals(settings, bus.sent.count { it.startsWith("ATSP") })
            bus.ignition = true
            assertTrue(e.contact(search = false))
            assertEquals(800.0, e.rpm()!!, 0.01)
        }
    }

    @Test fun rechercheAbandonneeSurDemande() {
        val t = TempsVirtuel()
        t.run {
            val bus = BoitierSimule(this).apply { ignition = false }
            val e = Elm327(bus)
            e.init()
            var wanted = false
            launch { delay(6_000); wanted = true }
            val before = t.now
            assertFalse(e.contact(search = true) { wanted })
            assertTrue("rendu après ${t.now - before} ms", t.now - before < 6_600)
            // Le boîtier est utilisable tout de suite.
            assertEquals("OK", e.raw("ATH0"))
        }
    }

    @Test fun protocoleConnuSansNouvelleRecherche() = TempsVirtuel().run {
        // Voiture qui a déjà répondu, contact coupé depuis : la remise à zéro (fin d'un diagnostic) ne cherche plus partout.
        val bus = BoitierSimule(this)
        val e = Elm327(bus)
        e.init()
        assertTrue(e.probe())
        bus.ignition = false
        assertFalse(e.reset())
        assertTrue("ATSP0" !in bus.sent)
    }

    @Test fun boitierDebranche() = TempsVirtuel().run {
        val bus = BoitierSimule(this)
        val e = Elm327(bus)
        e.init()
        bus.dead = true
        try {
            e.contact(search = false)
            fail("Boîtier muet : la liaison est perdue")
        } catch (x: IOException) {
            assertTrue(x.message!!.startsWith("Le boîtier ne répond pas"))
        }
    }

    @Test fun echangeAbandonneNeGenePasLeSuivant() = TempsVirtuel().run {
        // Page fermée pendant une recherche : la commande suivante n'est pas avalée par le boîtier encore occupé.
        val bus = BoitierSimule(this)
        val e = Elm327(bus)
        e.init()
        e.raw("ATSP0")
        val job = launch { e.raw("0100", 30_000) }
        delay(2_000)
        job.cancel()
        job.join()
        assertEquals("OK", e.raw("ATSP6"))
        assertEquals(800.0, e.rpm()!!, 0.01)
    }

    // ---- Plusieurs calculateurs sur la demande diffusée ----

    private val deux = mapOf(
        "0100" to "41 00 BE 3F A8 13\r41 00 98 18 80 01",
        // Réponses longues : trames des deux calculateurs mélangées, sans rien pour les trier.
        "010C0D05" to "008\r008\r0: 41 0C 1A F8 0D 32\r0: 41 0C 1A F8 0D 32\r1: 05 5A\r1: 05 00",
        "010C0D" to "41 0C 1A F8 0D 32\r41 0C 00 00 0D 00",
        "0105" to "41 05 5A",
    )

    @Test fun reponseRapideSeulementAvecUnCalculateur() = TempsVirtuel().run {
        val un = Elm327(BoitierSimule(this)).apply { init(); contact(search = false) }
        assertTrue(un.fast)
        // Deux calculateurs : « 010C1 » rendrait la main après le premier, et la réponse du second passerait pour la suivante.
        val e = Elm327(BoitierSimule(this, answers = deux)).apply { init(); contact(search = false) }
        assertEquals(2, e.responders)
        assertFalse(e.fast)
    }

    @Test fun demandesGroupeesSurUneTrameAvecDeuxCalculateurs() = TempsVirtuel().run {
        val bus = BoitierSimule(this, answers = deux)
        val e = Elm327(bus).apply { init(); contact(search = false) }
        val defs = com.cardeck.app.data.StdPids.all.filter { it.id in setOf("std0C", "std0D", "std05") }
        val v = e.readAll(defs).toMap()
        assertEquals(1726.0, v.getValue("std0C"), 0.01)
        assertEquals(50.0, v.getValue("std0D"), 0.01)
        assertEquals(50.0, v.getValue("std05"), 0.01)
        assertTrue("010C0D05" !in bus.sent)
    }

    @Test fun groupesDePids() {
        assertEquals(listOf(listOf(1, 2, 3, 4, 5, 6), listOf(7)), Elm327.pidGroups((1..7).toList(), short = false))
        val g = Elm327.pidGroups(listOf(0x0C, 0x0D, 0x05, 0x0B, 0x10, 0x04), short = true)
        assertEquals(setOf(0x0C, 0x0D, 0x05, 0x0B, 0x10, 0x04), g.flatten().toSet())
        // 0C et 10 : deux octets de données, les autres un seul. Jamais plus de 6 octets après le service.
        assertTrue(g.all { p -> p.sumOf { if (it == 0x0C || it == 0x10) 3L else 2L } <= 6 })
    }

    @Test fun pidRefuseEnGroupeDemandeSeulEnsuite() = TempsVirtuel().run {
        val bus = BoitierSimule(this, answers = mapOf("01001" to "NO DATA", "010C0D" to "41 0C 1A F8", "010D" to "41 0D 32"))
        val e = Elm327(bus).apply { init(); contact(search = false) }
        val defs = com.cardeck.app.data.StdPids.all.filter { it.id in setOf("std0C", "std0D") }
        repeat(5) { assertEquals(50.0, e.readAll(defs).toMap().getValue("std0D"), 0.01) }
        assertEquals(2, bus.sent.count { it == "010C0D" })
    }

    @Test fun vinAvecDeuxCalculateurs() = TempsVirtuel().run {
        // Moteur et boîte donnent tous deux le numéro, trames entrelacées : seuls les en-têtes permettent de les trier.
        val masked = "014\r014\r0: 49 02 01 57 42 41\r0: 49 02 01 57 42 41\r1: 37 4C 31 31 30 30 30\r1: 37 4C 31 31 30 30 30\r2: 37 41 31 32 33 34 35\r2: 37 41 31 32 33 34 35"
        val shown = "7E8 10 14 49 02 01 57 42 41\r7E9 10 14 49 02 01 57 42 41\r7E8 21 37 4C 31 31 30 30 30\r7E9 21 37 4C 31 31 30 30 30\r7E8 22 37 41 31 32 33 34 35\r7E9 22 37 41 31 32 33 34 35"
        val e = Elm327(BoitierSimule(this, answers = deux + mapOf("0902" to masked, "0902H" to shown))).apply { init(); contact(search = false) }
        assertEquals("WBA7L110007A12345", e.vin())
    }

    @Test fun effacementLigneKSansDiagnosticPrealable() = TempsVirtuel().run {
        // Protocole encore inconnu : il est trouvé avant l'effacement, sans l'en-tête CAN 7DF qui rendrait la ligne K muette.
        val bus = BoitierSimule(this, protocol = "5", answers = mapOf("04" to "44"))
        val e = Elm327(bus)
        e.init()
        assertTrue(e.clearDtcs())
        assertTrue("04" in bus.sent)
        assertTrue(bus.sent.none { it.startsWith("ATSH") })
    }

    @Test fun effacementContactCoupeRienEnvoye() = TempsVirtuel().run {
        val bus = BoitierSimule(this).apply { ignition = false }
        val e = Elm327(bus)
        e.init()
        assertFalse(e.clearDtcs())
        assertTrue("04" !in bus.sent)
    }

    /** Boîtier en écoute (ATMA) : chaque trame de [frames] arrive après son délai, jusqu'à l'espace qui arrête l'écoute. */
    private class BoitierEcoute(private val scope: kotlinx.coroutines.CoroutineScope, private val frames: List<Pair<Long, String>>) : ObdTransport {
        override val incoming = kotlinx.coroutines.channels.Channel<ByteArray>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        private var job: kotlinx.coroutines.Job? = null
        val sent = mutableListOf<String>()
        override suspend fun open() {}
        override fun close() {}
        private fun say(s: String) { incoming.trySend(s.toByteArray()) }
        override suspend fun send(data: ByteArray) {
            if (job?.isActive == true) { job?.cancel(); say("STOPPED\r\r>"); return }
            val c = String(data).trim()
            sent += c
            if (c == "ATMA") job = scope.launch { for ((ms, f) in frames) { delay(ms); say(f) }; delay(600_000) }
            else say(when (c) { "ATZ" -> "ELM327 v2.2"; "ATDPN" -> "6"; "0100", "01001" -> "41 00 BE 3F A8 13"; else -> "OK" } + "\r\r>")
        }
    }

    @Test fun ecouteArreteeDesQueLaValeurEstRecue() {
        val odo = com.cardeck.app.data.SWIFT_SPORT_ZC33S.pids.filter { it.id == "swift_odo" }
        fun listen(vararg frames: Pair<Long, String>): Pair<Double?, Long> {
            val t = TempsVirtuel()
            var out: Pair<Double?, Long> = null to 0L
            t.run {
                val bus = BoitierEcoute(this, frames.toList())
                val e = Elm327(bus)
                e.init()
                assertTrue(e.contact(search = false))
                val before = t.now
                val v = e.readAll(odo).toMap()["swift_odo"]
                assertEquals("ATH0", bus.sent.last())
                out = v to t.now - before
            }
            return out
        }
        // 71701 km, trame arrivée en deux morceaux : jamais lue à moitié, et rien n'est attendu ensuite.
        val (km, ms) = listen(300L to "460 01 18 ", 50L to "15 00 00\r")
        assertEquals(71_701.0, km!!, 0.0)
        assertTrue("$ms ms", ms in 350..500)
        // Rien reçu : l'écoute va au bout.
        val (none, all) = listen()
        assertNull(none)
        assertTrue("$all ms", all >= 1_200)
    }
}
