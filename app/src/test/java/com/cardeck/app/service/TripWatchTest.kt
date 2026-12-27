package com.cardeck.app.service

import com.cardeck.app.service.TripWatch.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TripWatchTest {
    private val min = 60_000L

    @Test fun debutAuRegimeOuEnRoulant() {
        assertEquals(Verdict.Debut, TripWatch().onEngine(800.0, 0, 1, recording = false))
        // Hybride en électrique : moteur arrêté, mais la voiture roule.
        assertEquals(Verdict.Debut, TripWatch().onEngine(0.0, 12, 1, recording = false))
        assertEquals(Verdict.Debut, TripWatch().onEngine(null, 12, 1, recording = false))
        assertEquals(Verdict.Rien, TripWatch().onEngine(0.0, 0, 1, recording = false))
        assertEquals(Verdict.Rien, TripWatch().onEngine(null, null, 1, recording = false))
    }

    @Test fun arretMoteurDeTroisMinutesMemeTrajet() {
        // Bouchon ou long feu rouge avec l'arrêt automatique du moteur.
        val w = TripWatch()
        assertEquals(Verdict.Rien, w.onEngine(800.0, 0, 1_000, true))
        for (s in 2..180) assertEquals(Verdict.Rien, w.onEngine(0.0, 0, s * 1000L, true))
        assertEquals(Verdict.Rien, w.onEngine(900.0, 5, 181_000, true))
        assertNull(w.endedAt)
        assertEquals(0L, w.stoppedSince)
    }

    @Test fun moteurCoupeCinqMinutesTrajetClosSansVeille() {
        val w = TripWatch()
        assertEquals(Verdict.Rien, w.onEngine(0.0, 0, 10_000, true))
        assertEquals(Verdict.Rien, w.onEngine(0.0, 0, 10_000 + 5 * min, true))
        assertEquals(Verdict.FinArret, w.onEngine(0.0, 0, 10_001 + 5 * min, true))
        // Fin réelle : l'arrêt du moteur, pas la fin des cinq minutes.
        assertEquals(10_000L, w.endedAt)
    }

    @Test fun contactCoupeTroisSecondes() {
        val w = TripWatch()
        assertEquals(Verdict.Rien, w.onEngine(null, null, 1_000, true))
        assertEquals(Verdict.Rien, w.onEngine(null, null, 4_000, true))
        assertEquals(Verdict.Fin, w.onEngine(null, null, 4_001, true))
        assertEquals(1_000L, w.endedAt)
    }

    @Test fun uneLectureRateeNeCompteplusApresUneReponse() {
        val w = TripWatch()
        w.onEngine(null, null, 1_000, true)
        w.onEngine(0.0, 0, 3_000, true)
        assertEquals(Verdict.Rien, w.onEngine(null, null, 6_000, true))
        assertEquals(6_000L, w.engineOffSince)
    }

    @Test fun regimeSeulMuetVoitureQuiRepond() {
        // Régime non lu mais vitesse à 0 : le calculateur répond, ce n'est pas un contact coupé.
        val w = TripWatch()
        assertEquals(Verdict.Rien, w.onEngine(null, 0, 1_000, true))
        assertEquals(Verdict.Rien, w.onEngine(null, 0, 60_000, true))
    }

    @Test fun liaisonPerdueUneMinute() {
        val w = TripWatch()
        assertEquals(Verdict.Rien, w.onLinkLost(1_000))
        assertEquals(Verdict.Rien, w.onLinkLost(1_000 + min))
        assertEquals(Verdict.Fin, w.onLinkLost(1_001 + min))
        assertEquals(1_000L, w.endedAt)
        // Liaison revenue, contact coupé entre-temps : la fin reste le moment où elle s'est perdue.
        val x = TripWatch()
        x.onLinkLost(1_000)
        x.onEngine(null, null, 30_000, true)
        assertEquals(0L, x.lostSince)
        assertEquals(1_000L, x.endedAt)
    }

    @Test fun diagnosticPendantUnArret() {
        // Boîtier pris 10 minutes par une exploration : l'arrêt d'avant ne clôt pas le trajet d'une voiture repartie.
        val w = TripWatch()
        w.onEngine(0.0, 0, 1_000, true)
        w.pause()
        assertEquals(Verdict.Rien, w.onEngine(0.0, 0, 10 * min, true))
        // Toujours garé : le trajet s'est fini avant l'exploration, pas après.
        assertEquals(Verdict.FinArret, w.onEngine(0.0, 0, 15 * min + 1, true))
        assertEquals(1_000L, w.endedAt)
        // Repartie : la première lecture oublie cette fin.
        w.pause()
        w.onEngine(1500.0, 40, 16 * min, true)
        assertNull(w.endedAt)
    }

    @Test fun rythmeDeLEcouteDuBus() {
        val b = BusRhythm()
        val ids = listOf("swift_odo", "std2F", "std46")
        assertTrue(ids.all { b.due(it, 5_000) })
        b.done(ids, setOf("swift_odo", "std2F"), 7_000)
        // Kilométrage : chaque minute. Carburant : toutes les 5 minutes.
        assertFalse(b.due("swift_odo", 7_000 + min - 1))
        assertTrue(b.due("swift_odo", 7_000 + min))
        assertFalse(b.due("std2F", 7_000 + 5 * min - 1))
        assertTrue(b.due("std2F", 7_000 + 5 * min))
        // Donnée manquée : un seul essai rapproché, puis le rythme normal.
        assertTrue(b.due("std46", 17_000))
        b.done(listOf("std46"), emptySet(), 19_000)
        assertFalse(b.due("std46", 19_000 + 5 * min - 1))
        assertTrue(b.due("std46", 19_000 + 5 * min))
        // Nouveau trajet : tout est relu.
        b.reset()
        assertTrue(ids.all { b.due(it, 20_000) })
    }

    @Test fun rechercheDeProtocoleEspacee() {
        val inconnu = ContactPlan(known = false, start = 0)
        assertTrue(inconnu.search(0))
        inconnu.searched(30_000)
        assertFalse(inconnu.search(35_000))
        assertFalse(inconnu.search(89_999))
        assertTrue(inconnu.search(90_000))
        // Protocole connu : la voiture répondra dessus dès le contact mis, la recherche attend.
        val connu = ContactPlan(known = true, start = 0)
        assertFalse(connu.search(0))
        assertFalse(connu.search(2 * min))
        assertTrue(connu.search(3 * min))
    }
}
