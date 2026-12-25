package com.cardeck.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Double appui pendant un changement de page : il ne doit atteindre ni la page qui part, ni un bouton de celle qui arrive. */
class TransitionTest {
    @Test fun ouvertureDUnePage() {
        for (m in listOf(Move.Forward, Move.Through)) {
            assertTrue("page qui part", ignoresTouch(m, top = false, settled = false))
            assertTrue("page qui part, fin de la transition", ignoresTouch(m, top = false, settled = true))
            assertTrue("page qui arrive, tout de suite", ignoresTouch(m, top = true, settled = false))
            assertFalse("page qui arrive, après le délai d'un double appui", ignoresTouch(m, top = true, settled = true))
        }
    }

    @Test fun retour() {
        assertTrue("page qui part, au-dessus", ignoresTouch(Move.Back, top = true, settled = true))
        assertFalse("page retrouvée", ignoresTouch(Move.Back, top = false, settled = true))
    }

    @Test fun auRepos() {
        assertFalse(ignoresTouch(Move.None, top = true, settled = true))
        assertTrue("page aperçue sous le geste de retour", ignoresTouch(Move.None, top = false, settled = true))
    }
}
