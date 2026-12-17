package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RedactTest {
    private val vin = "TSMAZC33S00123456"
    private fun hex(s: String, sep: String = " ") = s.map { "%02X".format(it.code) }.joinToString(sep)

    @Test fun vinEnClair() {
        assertEquals("VIN : TSMAZC33S00****** lu", Redact.text("VIN : $vin lu"))
        assertEquals("TSMAZC33S00******", Redact.mask(vin))
        // Minuscules : masqué aussi quand le VIN est connu.
        assertEquals("tsmazc33s00******", Redact.text(vin.lowercase(), listOf(vin)))
    }

    @Test fun vinEnOctetsColles() {
        val r = Redact.text("22F190 -> 62F190${hex(vin, "")}")
        assertEquals("22F190 -> 62F190${hex(vin.take(11), "")}************", r)
    }

    @Test fun vinEnOctetsSepares() {
        val r = Redact.text("49 02 01 ${hex(vin)}", listOf(vin))
        assertEquals("49 02 01 ${hex(vin.take(11))} ** ** ** ** ** **", r)
    }

    @Test fun vinCoupeEnTrames() {
        // Réponse ELM327 en plusieurs trames, en-têtes affichés : le numéro de série est coupé par « 7E8 22 ».
        val b = hex(vin).split(' ')
        val log = "7E8 10 14 49 02 01 ${b.subList(0, 3).joinToString(" ")}\n" +
            "7E8 21 ${b.subList(3, 10).joinToString(" ")}\n" +
            "7E8 22 ${b.subList(10, 17).joinToString(" ")}\n"
        val r = Redact.text(log, listOf(vin))
        assertFalse(r.contains(b.subList(11, 17).joinToString(" ")))
        assertTrue(r.contains("7E8 22 ${b[10]} ** ** ** ** ** **"))
        // Les octets du début (constructeur, modèle, année) restent lisibles.
        assertTrue(r.contains("7E8 21 ${b.subList(3, 10).joinToString(" ")}"))
        // Format sans en-têtes : « 0: », « 1: »…
        val elm = "014\n0: 49 02 01 ${b.subList(0, 3).joinToString(" ")}\n1: ${b.subList(3, 10).joinToString(" ")}\n2: ${b.subList(10, 17).joinToString(" ")}\n"
        assertFalse(Redact.text(elm, listOf(vin)).contains(b.subList(11, 17).joinToString(" ")))
    }

    @Test fun rienDAutreNeChange() {
        val log = "> 0100\n41 00 BE 3F A8 13\n> 03\n43 01 03 00\n# Boîtier ELM327 v1.5"
        assertEquals(log, Redact.text(log, listOf(vin)))
        // Suite hexadécimale de 17 caractères : pas un VIN.
        assertEquals("0123456789ABCDEF0", Redact.text("0123456789ABCDEF0"))
        assertFalse(Redact.looksLikeVin("0123456789ABCDEF0"))
        assertFalse(Redact.looksLikeVin("TSMAZC33SO0123456")) // O interdit
        assertTrue(Redact.looksLikeVin(vin))
    }

    @Test fun vinsTrouves() {
        assertEquals(setOf(vin), Redact.findVins("""{"F190":"${hex(vin, "")}"}"""))
        assertEquals(setOf(vin), Redact.findVins("Réponse en texte : $vin"))
    }

    @Test fun grosFichierParMorceaux() {
        val dir = java.nio.file.Files.createTempDirectory("redact").toFile()
        try {
            val src = File(dir, "bus.csv")
            val b = hex(vin, "")
            // VIN à cheval entre deux morceaux de 2000 lignes.
            val lines = (0 until 1999).map { "7E8,0102030405" } + listOf("7E8,10144902${b.take(22)}", "7E8,21${b.substring(22)}") + (0 until 3000).map { "7E8,0A0B" }
            src.writeText(lines.joinToString("\n") + "\n")
            val dst = File(dir, "out.csv")
            Redact.file(src, dst, listOf(vin))
            val out = dst.readLines()
            assertEquals(lines.size, out.size)
            assertFalse(out.joinToString("").contains(hex(vin.substring(11), "")))
            assertEquals("7E8,0102030405", out.first())
            assertEquals("7E8,0A0B", out.last())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun autresDonneesIntactes() {
        // Long identifiant texte (numéro de pièce de 20 caractères) : pas un VIN, rien n'est masqué.
        val part = "33920M74LA0ABCDEFGHJ"
        val json = """{"F187":"62F187${hex(part, "")}"}"""
        assertTrue(Redact.findVins(json).isEmpty())
        assertEquals(json, Redact.text(json))
        // Tableau de nombres décimaux qui contient les « octets » du numéro de série (30 30 31 32 33 34…) : intact.
        val csv = (0 until 40).joinToString("\n") { "${1000 + it},30,30,31,32,33,34,35,36" }
        assertEquals(csv, Redact.text(csv, listOf(vin)))
    }
}
