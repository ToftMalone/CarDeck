package com.cardeck.app.service

import org.junit.Assert.assertEquals
import org.junit.Test

class WakeTest {
    @Test fun reveilsRepetesEspaces() {
        // Trois réveils sans trajet acceptés aussitôt (arrêts courts), puis 5, 10, 20, 40 minutes, au plus une heure.
        assertEquals(listOf(0L, 0L, 0L, 5L, 10L, 20L, 40L, 60L, 60L), (0..8).map { Wake.quietMs(it) / 60_000L })
    }
}
