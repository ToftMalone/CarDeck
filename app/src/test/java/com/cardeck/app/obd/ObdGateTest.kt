package com.cardeck.app.obd

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Partage du boîtier entre le suivi et les demandes de l'utilisateur. */
class ObdGateTest {
    @Test fun effacementRefusePendantUneExploration() {
        val t = TempsVirtuel()
        t.run {
            val gate = ObdGate()
            var cleared = false
            gate.mark(ObdUser.Explorer, true)
            val exploration = launch { gate.inTurn { delay(60_000) } }
            delay(10)
            val before = t.now
            assertNull(gate.now(ObdUser.Diagnostic) { cleared = true })
            assertEquals("refus immédiat", before, t.now)
            exploration.join()
            gate.mark(ObdUser.Explorer, false)
            delay(60_000)
            assertFalse("jamais fait plus tard", cleared)
        }
    }

    @Test fun demandeNonTenueSiLeBoitierResteOccupe() {
        val t = TempsVirtuel()
        t.run {
            val gate = ObdGate()
            var cleared = false
            launch { gate.inTurn { delay(20_000) } }
            delay(10)
            assertNull(gate.now(ObdUser.Diagnostic) { cleared = true })
            assertTrue(t.now < 4_000)
            assertFalse(gate.wanted)
            delay(60_000)
            assertFalse(cleared)
            assertNotNull(gate.now(ObdUser.Diagnostic) { cleared = true })
            assertTrue(cleared)
            assertTrue(gate.users.value.isEmpty())
        }
    }

    @Test fun demandeFaiteApresUneLectureCourte() = TempsVirtuel().run {
        val gate = ObdGate()
        launch { gate.inTurn { delay(400) } }
        delay(10)
        val r = gate.now(ObdUser.Diagnostic) { gate.users.value }
        assertEquals(setOf(ObdUser.Diagnostic), r!!.value)
        assertTrue(gate.users.value.isEmpty())
    }

    @Test fun suiviJamaisBloqueDerriereUnDiagnostic() {
        val t = TempsVirtuel()
        t.run {
            val gate = ObdGate()
            launch { gate.inTurn { delay(1_000); gate.mark(ObdUser.Diagnostic, true); delay(60_000) } }
            delay(10)
            var read = false
            assertNull(gate.yielding({ gate.users.value.isNotEmpty() }) { read = true })
            assertTrue("rendu après ${t.now} ms", t.now < 1_500)
            assertFalse(read)
        }
    }

    @Test fun suiviPrevenuQuandUneDemandeAttend() = TempsVirtuel().run {
        val gate = ObdGate()
        launch { gate.yielding({ false }) { while (!gate.wanted) delay(250) } }
        delay(10)
        var done = false
        gate.inTurn { done = true }
        assertTrue(done)
    }

    @Test fun demandeAnnuleeRendLeTour() = TempsVirtuel().run {
        val gate = ObdGate()
        val holder = launch { gate.inTurn { delay(1_000) } }
        delay(10)
        val waiting = launch { gate.inTurn { delay(50_000) } }
        delay(10)
        waiting.cancel()
        holder.join()
        assertFalse(gate.wanted)
        assertNotNull(gate.now(null, patienceMs = 10) { })
    }
}
