package com.cardeck.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RefreshCapTest {
    private fun m(id: Int, w: Int, h: Int, hz: Float) = RefreshCap.Mode(id, w, h, hz)

    @Test fun ecran120HzPasseA60() {
        val modes = listOf(m(1, 1080, 2400, 120f), m(2, 1080, 2400, 90f), m(3, 1080, 2400, 60f), m(4, 1080, 2400, 30f))
        assertEquals(3, RefreshCap.pick(modes[0], modes))
        // Mode à 59,94 Hz : compté comme 60 Hz.
        assertEquals(5, RefreshCap.pick(m(1, 1080, 2400, 120f), listOf(m(1, 1080, 2400, 120f), m(5, 1080, 2400, 59.94f))))
    }

    @Test fun ecran60HzRienAChanger() {
        val modes = listOf(m(1, 1080, 2400, 60f))
        assertNull(RefreshCap.pick(modes[0], modes))
    }

    @Test fun memeDefinitionSeulement() {
        // 60 Hz seulement dans une autre définition : rien n'est imposé (surtout pas le 120 Hz).
        val modes = listOf(m(1, 1080, 2400, 120f), m(2, 1440, 3200, 60f), m(3, 1440, 3200, 120f))
        assertNull(RefreshCap.pick(modes[0], modes))
        assertEquals(2, RefreshCap.pick(modes[2], modes))
    }
}
