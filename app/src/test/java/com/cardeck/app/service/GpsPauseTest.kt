package com.cardeck.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GpsPauseTest {
    private val pause = GpsPause.Action.Pause
    private val reprise = GpsPause.Action.Reprise
    private val rien = GpsPause.Action.Rien

    @Test fun pauseApres20sALArretPuisReprise() {
        val g = GpsPause()
        assertEquals(rien, g.onSpeed(0, 1_000, fixed = true))
        assertEquals(rien, g.onSpeed(0, 20_999, fixed = true))
        assertEquals(pause, g.onSpeed(0, 21_000, fixed = true))
        assertTrue(g.paused)
        // Déjà en pause : rien de plus tant que la voiture ne bouge pas.
        assertEquals(rien, g.onSpeed(0, 60_000, fixed = true))
        assertEquals(reprise, g.onSpeed(3, 61_000, fixed = true))
        assertFalse(g.paused)
        assertEquals(rien, g.onSpeed(30, 62_000, fixed = true))
    }

    @Test fun pasDePauseAvantLaPremierePosition() {
        val g = GpsPause()
        g.onSpeed(0, 0, fixed = false)
        assertEquals(rien, g.onSpeed(0, 40_000, fixed = false))
        // Première position trouvée, voiture toujours arrêtée depuis plus de 20 s : la pause vient tout de suite.
        assertEquals(pause, g.onSpeed(0, 41_000, fixed = true))
    }

    @Test fun lesRedemarragesRelancentLeDelai() {
        val g = GpsPause()
        g.onSpeed(0, 0, fixed = true)
        g.onSpeed(5, 15_000, fixed = true) // bouchon : la voiture avance un peu
        assertEquals(rien, g.onSpeed(0, 16_000, fixed = true))
        assertEquals(rien, g.onSpeed(0, 35_000, fixed = true))
        assertEquals(pause, g.onSpeed(0, 36_000, fixed = true))
    }

    @Test fun vitesseNonLueSansEffet() {
        val g = GpsPause()
        g.onSpeed(0, 0, fixed = true)
        assertEquals(rien, g.onSpeed(null, 10_000, fixed = true))
        assertEquals(pause, g.onSpeed(0, 20_000, fixed = true))
        // En pause, une lecture ratée ne rallume pas le GPS.
        assertEquals(rien, g.onSpeed(null, 25_000, fixed = true))
        assertTrue(g.paused)
    }

    @Test fun liaisonPerdueRallumeLeGps() {
        val g = GpsPause()
        g.onSpeed(0, 0, fixed = true)
        assertEquals(pause, g.onSpeed(0, 20_000, fixed = true))
        assertEquals(reprise, g.onSpeedUnknown())
        assertEquals(rien, g.onSpeedUnknown())
        // Le délai repart de zéro après la liaison retrouvée.
        assertEquals(rien, g.onSpeed(0, 30_000, fixed = true))
        assertEquals(rien, g.onSpeed(0, 49_999, fixed = true))
        assertEquals(pause, g.onSpeed(0, 50_000, fixed = true))
    }
}
