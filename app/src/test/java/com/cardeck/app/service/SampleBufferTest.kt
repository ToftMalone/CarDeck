package com.cardeck.app.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SampleBufferTest {
    private fun v(x: Double) = listOf("std0C" to x, "std0D" to x / 100)

    @Test fun unLotToutesLes10Secondes() {
        val b = SampleBuffer()
        assertNull(b.add(0, v(800.0)))
        assertNull(b.add(4_000, v(900.0)))
        assertNull(b.add(9_999, v(1000.0)))
        val lot = b.add(10_000, v(1100.0))!!
        assertEquals(listOf(0L, 4_000L, 9_999L, 10_000L), lot.map { it.first })
        assertEquals(1100.0, lot.last().second.first().second, 0.0)
        // Le lot suivant repart de la lecture suivante.
        assertNull(b.add(12_000, v(1200.0)))
        assertEquals(listOf(12_000L), b.drain().map { it.first })
        assertTrue(b.drain().isEmpty())
    }

    @Test fun lectureVideIgnoree() {
        val b = SampleBuffer()
        assertNull(b.add(0, emptyList()))
        assertTrue(b.drain().isEmpty())
    }

    @Test fun gardeFouSiLHorlogeRecule() {
        val b = SampleBuffer()
        var lot: List<SampleRow>? = null
        var n = 0
        while (lot == null) lot = b.add(50_000L - n++, v(1.0))
        assertEquals(1000, lot?.size)
    }
}
