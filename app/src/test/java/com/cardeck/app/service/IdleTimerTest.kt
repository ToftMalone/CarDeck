package com.cardeck.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleTimerTest {
    @Test
    fun veilleApresLeDelai() {
        val t = IdleTimer(5_000)
        assertFalse(t.expired(0))
        assertFalse(t.expired(5_000))
        assertTrue(t.expired(5_001))
    }

    @Test
    fun compteRepartDeZeroApresReset() {
        // CarDeck affichée longtemps (reset à chaque tour), puis écran verrouillé : pas de veille immédiate.
        val t = IdleTimer(5_000)
        assertFalse(t.expired(0))
        t.reset()
        assertFalse(t.expired(60_000))
        assertFalse(t.expired(64_000))
        assertTrue(t.expired(65_001))
    }

    @Test
    fun derniereLectureAvantLaVeille() {
        // Téléphone endormi pendant le délai : la voiture est lue une dernière fois, elle roule peut-être déjà.
        val t = IdleTimer(5_000)
        assertEquals(IdleTimer.Step.Attendre, t.step(0))
        assertEquals(IdleTimer.Step.DerniereLecture, t.step(60_000))
        assertEquals(IdleTimer.Step.Veille, t.step(60_100))
        // Réveillée entre-temps : tout recommence.
        t.reset()
        assertEquals(IdleTimer.Step.Attendre, t.step(60_200))
        assertEquals(IdleTimer.Step.DerniereLecture, t.step(65_201))
    }
}
