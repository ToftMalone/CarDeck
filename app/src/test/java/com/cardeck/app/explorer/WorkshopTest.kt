package com.cardeck.app.explorer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkshopTest {
    private val frein = Workshop.scenario("frein")!!
    private val volant = Workshop.scenario("volant")!!

    /**
     * Relevés d'un atelier : chaque position de la séquence relevée deux fois de suite, [cycles] tours ; [frames] donne les trames
     * de chaque source pour le relevé n° i, position [st].
     */
    private fun run(s: WorkshopScenario, cycles: Int = 1, frames: (i: Int, st: Int) -> Map<String, List<IntArray>>): List<Workshop.Reading> {
        val out = ArrayList<Workshop.Reading>()
        var i = 0
        repeat(cycles) { for (st in s.sequence) repeat(2) { out += Workshop.Reading(st, i * 1000L, frames(i, st)); i++ } }
        return out
    }

    private fun one(vararg b: Int) = listOf(b)

    /** Valeur signée sur 16 bits, octet de poids fort d'abord. */
    private fun be16(v: Int) = intArrayOf((v shr 8) and 0xFF, v and 0xFF)

    @Test fun deuxPositionsAlterneesDeuxFois() {
        assertEquals(listOf(0, 1, 0, 1), frein.sequence)
        assertEquals(listOf(0, 1, 0, 2), volant.sequence)
        assertEquals(Workshop.SCENARIOS.size, Workshop.SCENARIOS.map { it.id }.toSet().size)
        assertTrue(Workshop.SCENARIOS.all { s -> s.sequence.toSet() == s.states.indices.toSet() })
    }

    @Test fun contacteurDeFreinParmiLeBruit() {
        val noise = intArrayOf(-3, 2, 0, 3, -2, 1, -1, 2)
        val r = run(frein) { i, st -> mapOf("7E0:2101" to one(i * 3 and 0xFF, 100 + noise[i], 0x20 or if (st == 1) 0x04 else 0, 0x55)) }
        val found = Workshop.analyze(frein, r)
        val best = found.first()
        assertEquals("7E0:2101", best.key)
        assertEquals(Workshop.Kind.Bit, best.kind)
        assertEquals(2, best.byte)
        assertEquals(2, best.bit)
        assertEquals(listOf("0", "1"), best.values)
        assertEquals(8, best.readings)
        assertEquals(3, best.switches)
        assertEquals("probable", Workshop.confidence(best))
        assertEquals("octet 2, bit 2 (masque 0x04)", Workshop.where(best))
        // Ni le compteur, ni la mesure bruitée : une seule piste.
        assertEquals(1, found.size)
    }

    @Test fun compteurEtDeriveEcartes() {
        // Compteurs qui avancent à chaque relevé (+1, +5) : leur retenue suit l'alternance des positions, ce n'est pas une piste.
        // Mesure qui monte lentement : pas de plages séparées.
        val drift = intArrayOf(80, 80, 80, 81, 81, 82, 82, 82)
        val r = run(frein) { i, _ -> mapOf("7E0:2102" to one(i), "7E0:2103" to one(i * 5), "7E0:2104" to one(drift[i])) }
        assertTrue(Workshop.analyze(frein, r).isEmpty())
        // Deux tours : toujours rien.
        val r2 = run(frein, cycles = 2) { i, _ -> mapOf("7E0:2102" to one(i), "7E0:2103" to one(i * 5)) }
        assertTrue(Workshop.analyze(frein, r2).isEmpty())
    }

    @Test fun volantSigneSur16Bits() {
        // Angle signé sur 16 bits (poids fort d'abord) : autour de zéro au centre, l'octet de poids fort passe de 00 à FF.
        val angles = mapOf(
            0 to listOf(1, -1, 0), 1 to listOf(2, -2, 0), 4 to listOf(0, 1, -1), 5 to listOf(-2, 2, 0),
            2 to listOf(450, 451, 449), 3 to listOf(450, 452, 448), 6 to listOf(-450, -449, -451), 7 to listOf(-450, -448, -452),
        )
        val r = run(volant) { i, _ -> mapOf("bus:2B0" to angles.getValue(i).mapIndexed { k, a -> be16(a) + intArrayOf(i * 3 + k, 0) }) }
        val found = Workshop.analyze(volant, r)
        assertEquals(1, found.size)
        val c = found.single()
        assertEquals(Workshop.Kind.Analog, c.kind)
        assertEquals(0, c.byte)
        assertEquals(1, c.pairWith)
        assertTrue(c.signed)
        assertEquals(listOf("≈ 0", "≈ 450", "≈ -450"), c.values)
        assertEquals("octets 0 et 1 (16 bits, poids fort en 0), signé", Workshop.where(c))
        assertEquals(3, c.switches)
    }

    @Test fun mesureSur16BitsQuiPasseUnOctet() {
        // Pédale d'accélérateur en pour mille : au repos, la valeur passe de 0x0FA à 0x106 (l'octet de poids fort change).
        val v = intArrayOf(250, 262, 1000, 994, 255, 257, 1006, 1003)
        val r = run(Workshop.scenario("accelerateur")!!) { i, _ -> mapOf("7E0:2105" to listOf(be16(v[i]))) }
        val c = Workshop.analyze(Workshop.scenario("accelerateur")!!, r).single()
        assertEquals(Workshop.Kind.Analog, c.kind)
        assertEquals(0, c.byte)
        assertEquals(1, c.pairWith)
        assertEquals(false, c.signed)
        assertEquals(listOf("≈ 256", "≈ 1001"), c.values)
    }

    @Test fun mesureEtIndicateurVoisinsRestentSepares() {
        // Pédale sur un octet, indicateur de pied au plancher dans l'octet suivant : deux pistes, pas une valeur sur 16 bits.
        val s = Workshop.scenario("accelerateur")!!
        val r = run(s) { i, st -> mapOf("bus:1A0" to one((if (st == 1) 200 else 10) + i % 3 - 1, if (st == 1) 1 else 0)) }
        val found = Workshop.analyze(s, r)
        assertEquals(2, found.size)
        val flag = found[0]
        assertEquals(Workshop.Kind.Bit, flag.kind)
        assertEquals(1, flag.byte)
        assertEquals(0, flag.bit)
        val pedal = found[1]
        assertEquals(Workshop.Kind.Analog, pedal.kind)
        assertEquals(0, pedal.byte)
        assertNull(pedal.pairWith)
        assertEquals(listOf("≈ 10", "≈ 200"), pedal.values)
        assertEquals("octet 0", Workshop.where(pedal))
    }

    @Test fun clignotantQuiBat() {
        val s = Workshop.scenario("clignotant_gauche")!!
        val r = run(s) { _, st -> mapOf("bus:3A0" to if (st == 1) one(0x30) + one(0x10) + one(0x30) + one(0x10) else one(0x10) + one(0x10)) }
        val c = Workshop.analyze(s, r).single()
        assertEquals(Workshop.Kind.Blink, c.kind)
        assertEquals(0, c.byte)
        assertEquals(5, c.bit)
        assertEquals(listOf("fixe à 0", "clignote"), c.values)
        assertEquals("octet 0, bit 5 (masque 0x20), clignote", Workshop.where(c))
    }

    @Test fun octetEntierQuiChange() {
        val s = Workshop.scenario("marche_arriere")!!
        val r = run(s) { _, st -> mapOf("7E0:2106" to one(if (st == 1) 0x07 else 0x00, 0x42)) }
        val c = Workshop.analyze(s, r).single()
        assertEquals(Workshop.Kind.Byte, c.kind)
        assertEquals(listOf("00", "07"), c.values)
        assertEquals("octet 0", Workshop.where(c))
    }

    @Test fun deuxRelevesParPositionAuMinimum() {
        val r = listOf(Workshop.Reading(0, 0, mapOf("bus:3A0" to one(0))), Workshop.Reading(1, 1000, mapOf("bus:3A0" to one(1))))
        assertTrue(Workshop.analyze(frein, r).isEmpty())
        // Source absente d'une position : ignorée.
        val r2 = run(frein) { i, st -> if (st == 1 && i > 2) emptyMap() else mapOf("bus:3A0" to one(st)) }
        assertTrue(Workshop.analyze(frein, r2).isEmpty())
    }

    @Test fun decoupageDuService01() {
        val m = Workshop.splitMode01(intArrayOf(0x41, 0x0C, 0x1A, 0xF8, 0x0D, 0x00, 0x05, 0x5A))!!
        assertEquals(listOf(0x0C, 0x0D, 0x05), m.keys.toList())
        assertEquals("1AF8", Explore.hex(m.getValue(0x0C)))
        assertEquals("5A", Explore.hex(m.getValue(0x05)))
        assertNull(Workshop.splitMode01(intArrayOf(0x41, 0x0C, 0x1A)))
        assertNull(Workshop.splitMode01(intArrayOf(0x7F, 0x01, 0x12)))
        assertNull(Workshop.splitMode01(intArrayOf(0x41, 0xA6, 0x00)))
    }

    @Test fun textes() {
        assertEquals("Calculateur 7E0 (ECM), bloc 21 01", Workshop.source("7E0:2101", mapOf("7E0" to "ECM")))
        assertEquals("Calculateur 793, bloc 22 F4 00", Workshop.source("793:22F400"))
        assertEquals("Trame du bus 0x3A0", Workshop.source("bus:3A0"))
        assertTrue(Workshop.source("OBD:0111").startsWith("OBD, PID 11"))
        val r = run(frein) { _, st -> mapOf("bus:3A0" to one(if (st == 1) 0x80 else 0)) }
        val found = Workshop.analyze(frein, r)
        val md = Workshop.markdown(frein, r, found, emptyMap(), "Swift", "test", "01/01/2027")
        assertTrue(md.contains("| Source | Où | Type | Pédale de frein relâchée | Pédale de frein enfoncée | Confiance |"))
        assertTrue(md.contains("| Trame du bus 0x3A0 | octet 0, bit 7 (masque 0x80) | bit | `0` | `1` | probable (3 changements, 8 relevés) |"))
        assertTrue(Workshop.csv(frein, r).lines()[1].startsWith("0,Pédale de frein relâchée,bus:3A0,00"))
    }
}
