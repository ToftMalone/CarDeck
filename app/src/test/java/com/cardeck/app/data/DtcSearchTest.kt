package com.cardeck.app.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Recherche de codes défaut : accents et majuscules sans importance. */
class DtcSearchTest {
    @After
    fun reset() { I18n.lang = Lang.Fr }

    @Test
    fun sansAccents() {
        for ((sans, avec) in listOf("temperature" to "température", "echappement" to "Échappement", "debitmetre" to "débitmètre", "defaut" to "défaut")) {
            val found = DtcSearch.find(sans, null)
            assertTrue("$sans : ${found.size}", found.size >= 10)
            assertEquals(DtcSearch.find(avec, null).map { it.code }, found.map { it.code })
        }
        assertEquals("P0420", DtcSearch.find("p0420", null).first().code)
        assertTrue(DtcSearch.find("zzzz", null).isEmpty())
    }

    @Test
    fun dansLaLangueAffichee() {
        I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
        assertTrue(DtcSearch.find("zündung", null).isEmpty())
        // Changer de langue refait le texte de recherche ; le français reste cherché.
        I18n.lang = Lang.De
        assertTrue(DtcSearch.find("zundung", null).isNotEmpty())
        assertTrue(DtcSearch.find("temperature", null).isNotEmpty())
        // Préparé une seule fois tant que la langue et la marque ne changent pas.
        assertSame(DtcSearch.prepare(null), DtcSearch.prepare(null))
    }
}
