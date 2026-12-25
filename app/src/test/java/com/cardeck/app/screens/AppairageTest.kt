package com.cardeck.app.screens

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.core.app.ActivityOptionsCompat
import com.cardeck.app.data.AdapterConfig
import com.cardeck.app.data.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Appairage laissé ouvert, écran recréé, autorisations refusées et écrans d'Android absents. */
class AppairageTest {
    private val obd = AdapterConfig(Transport.Classic, "00:11:22:33:44:55", "OBDII")

    @Test fun enArrierePlan() {
        val s = PairSession(1)
        assertEquals(PairSession.Hidden.Release, s.whenHidden(forVin = false)) // rien de fait : le suivi des trajets reprend
        s.connecting = true
        assertEquals(PairSession.Hidden.Wait, s.whenHidden(forVin = false)) // l'essai en cours n'est pas coupé
        s.connecting = false
        s.connected = obd
        assertEquals(PairSession.Hidden.Link, s.whenHidden(forVin = false)) // comme « Continuer »
        assertEquals(PairSession.Hidden.Release, s.whenHidden(forVin = true)) // pas encore de véhicule à associer
    }

    @Test fun rechercheAuRetourSurLaPage() {
        val s = PairSession(1)
        assertTrue(s.startsSearch())
        assertTrue("écran recréé sans boîtier choisi", s.startsSearch())
        s.connecting = true
        assertFalse("rotation pendant l'essai", s.startsSearch())
        s.connecting = false
        s.connected = obd
        assertFalse("rotation, boîtier connecté", s.startsSearch())
        s.scanKey++
        assertTrue("« Relancer »", s.startsSearch())
        s.mode = 1
        assertTrue("Bluetooth LE", s.startsSearch())
    }

    @Test fun refusDefinitif() {
        val p = listOf("LOCATION")
        val on = setOf("LOCATION")
        // Android peut encore demander (ou vient de le faire) : on ne quitte pas CarDeck.
        assertFalse(RefusalWatch().forGood(p, before = emptySet(), after = on, ms = 200))
        assertFalse(RefusalWatch().forGood(p, before = on, after = emptySet(), ms = 3000))
        assertFalse(RefusalWatch().forGood(emptyList(), emptySet(), emptySet(), ms = 200))
        // Réponse immédiate, sans fenêtre : refus définitif, le bouton ouvre les réglages.
        assertTrue(RefusalWatch().forGood(p, emptySet(), emptySet(), ms = 200))
        // Réponse lente : fenêtre fermée sans choisir, ou appareil lent. Au deuxième appui, les réglages s'ouvrent.
        val w = RefusalWatch()
        assertFalse(w.forGood(p, emptySet(), emptySet(), ms = 2500))
        assertTrue(w.forGood(p, emptySet(), emptySet(), ms = 2500))
        assertFalse(w.forGood(p, emptySet(), emptySet(), ms = 2500))
    }

    @Test fun listeBluetoothVide() {
        assertEquals(BtProblem.Absent, BtProblem.of(granted = true, on = null, empty = true))
        assertEquals(BtProblem.Refused, BtProblem.of(granted = false, on = true, empty = true))
        assertEquals("Autoriser", BtProblem.Refused.action)
        assertEquals(BtProblem.Off, BtProblem.of(granted = true, on = false, empty = true))
        assertEquals("Activer le Bluetooth", BtProblem.Off.action)
        assertEquals(BtProblem.Empty, BtProblem.of(granted = true, on = true, empty = true))
        assertNull(BtProblem.of(granted = true, on = true, empty = false))
    }

    /** Lanceur qui échoue si [there] est faux, comme sur un autoradio sans sélecteur de fichiers. */
    private class Launcher(private val there: Boolean) : ActivityResultLauncher<String>() {
        var got: String? = null
        override fun launch(input: String, options: ActivityOptionsCompat?) { if (there) got = input else throw IllegalStateException("aucune activité") }
        override fun unregister() {}
        override val contract: ActivityResultContract<String, *> get() = throw UnsupportedOperationException()
    }

    @Test fun ecranAbsentDeLAppareil() {
        var missing = 0
        Launcher(there = false).launchOr("*/*") { missing++ }
        assertEquals(1, missing)
        val l = Launcher(there = true)
        l.launchOr("*/*") { missing++ }
        assertEquals("*/*", l.got)
        assertEquals(1, missing)
    }
}
