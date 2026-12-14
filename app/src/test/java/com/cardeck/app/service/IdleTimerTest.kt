package com.cardeck.app.service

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
}
