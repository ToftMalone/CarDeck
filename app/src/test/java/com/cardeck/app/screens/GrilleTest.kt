package com.cardeck.app.screens

import org.junit.Assert.assertEquals
import org.junit.Test

/** Grilles des grands écrans : cartes carrées de l'accueil et tuiles des données OBD2, jamais étirées. */
class GrilleTest {
    @Test fun cartesDeLAccueil() {
        assertEquals(2, tileColumns(379f, 6)) // téléphone : 2 colonnes de 183 dp
        assertEquals(6, tileColumns(992f, 6)) // autoradio 1024 : une rangée de 155 dp
        assertEquals(6, tileColumns(1248f, 6)) // tablette : une rangée de 197 dp
        assertEquals(5, tileColumns(768f, 6)) // autoradio 800 : 5 colonnes de 144 dp (6 seraient trop petites)
        assertEquals(2, tileColumns(300f, 6)) // très étroit : jamais moins de 2
    }

    @Test fun tuilesDesDonnees() {
        assertEquals(2, metricColumns(379f)) // téléphone
        assertEquals(3, metricColumns(652f)) // volet de droite d'un autoradio : 212 dp
        assertEquals(2, metricColumns(300f))
        assertEquals(4, metricColumns(900f))
    }
}
