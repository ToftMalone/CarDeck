package com.cardeck.app.explorer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HuntTest {
    private fun hex(vararg b: Int) = b.joinToString(" ") { "%02X".format(it) }

    /** Combiné fictif : kilométrage sur 3 octets (poids fort en tête) aux octets 4-6 du bloc 21 01, jauge à l'octet 2 du bus 0x4F1. */
    private fun session(km: Int, fuelRaw: Int, outsideRaw: Int, eau: Double, oilRaw: Int) = Hunt.Session(
        "2026-12-09T10:00:00",
        mapOf("kilometrage" to km.toDouble(), "jauge" to fuelRaw * 100.0 / 255, "exterieur" to outsideRaw / 2.0 - 40),
        mapOf("temp_eau" to eau),
        mapOf(
            "7C6:2101" to hex(0x61, 0x01, 0x00, 0x00, 0x00, 0x00, km shr 16, (km shr 8) and 0xFF, km and 0xFF, 0x00),
            "bus:4F1" to hex(0x00, 0x00, fuelRaw, 0x00, 0x00, 0x00, 0x00, 0x00),
            "bus:350" to hex(0x00, 0x00, 0x00, outsideRaw, 0x00, 0x00, 0x00, 0x00),
            "7E0:2101" to hex(0x61, 0x01, oilRaw, 0x00),
        ),
        mapOf("bus:350" to listOf(0, 1)),
    )

    @Test
    fun retrouveLesDonneesSurDeuxChasses() {
        val sessions = listOf(session(87_412, 128, 90, 30.0, 72), session(87_530, 40, 100, 88.0, 130))
        val odo = Hunt.search(Hunt.Target.Odometer, sessions).first()
        assertEquals("7C6:2101", odo.source)
        assertEquals("4-6", odo.bytes)
        assertEquals("3 octets, poids fort en tête", odo.formula.name)
        assertEquals(listOf(87_412.0, 87_530.0), odo.values)
        assertEquals(2, odo.hits)
        assertTrue(Hunt.search(Hunt.Target.Fuel, sessions).any { it.source == "bus:4F1" && it.start == 2 && it.hits == 2 })
        assertTrue(Hunt.search(Hunt.Target.Outside, sessions).any { it.source == "bus:350" && it.start == 3 && it.formula.name == "octet ÷ 2 − 40" })
        // Huile : octet qui suit le liquide (72 − 40 = 32 °C à froid, 130 − 40 = 90 °C à chaud).
        assertTrue(Hunt.search(Hunt.Target.Oil, sessions).any { it.source == "7E0:2101" && it.start == 0 && it.formula.name == "octet − 40" })
    }

    @Test
    fun ecarteLesOctetsQuiBougentEtLesValeursFigees() {
        val s = session(87_412, 128, 90, 30.0, 72)
        val moving = Hunt.Session(s.t, s.inputs, s.refs, s.sources, mapOf("bus:350" to listOf(3)))
        assertTrue(Hunt.search(Hunt.Target.Outside, listOf(moving)).none { it.source == "bus:350" && it.start == 3 })
        // Liquide passé de 30 à 88 °C : un octet resté à la même valeur n'est pas l'huile.
        val cold = session(87_412, 128, 90, 30.0, 72)
        val hot = session(87_530, 40, 100, 88.0, 72)
        assertTrue(Hunt.search(Hunt.Target.Oil, listOf(cold, hot)).none { it.source == "7E0:2101" && it.start == 0 })
    }

    @Test
    fun chassesGardeesEtRapport() {
        val d = ExplorerData()
        d.hunts += session(87_412, 128, 90, 30.0, 72)
        val back = ExplorerData.load(java.io.File.createTempFile("chasse", ".json").also { d.save(it) })
        assertEquals(1, back.hunts.size)
        assertEquals(87_412.0, back.hunts[0].inputs.getValue("kilometrage"), 1e-9)
        assertEquals(listOf(0, 1), back.hunts[0].varying["bus:350"])
        val report = back.report("Test", "1.0")
        assertTrue(report.contains("## Chasse ciblée — 1 chasse(s)"))
        assertTrue(report.contains("| `7C6:2101` | 4-6 | 3 octets, poids fort en tête | 87 412,0 km | 1/1 |"))
    }
}
