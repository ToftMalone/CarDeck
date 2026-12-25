package com.cardeck.app.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grilles des grands écrans : cartes carrées de l'accueil et tuiles des données OBD2, jamais étirées ni coupées. */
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

    @Test fun grilleDesJauges() {
        // Téléphones couchés (largeur et hauteur utiles) : les 6 jauges à l'écran, sans défiler.
        assertEquals(3 to 131f, gaugeGrid(779f, 270f, 6))
        assertEquals(6 to 130f, gaugeGrid(820f, 240f, 6))
        assertEquals(3, gaugeGrid(768f, 312f, 6).first) // autoradio 800 x 480 : 2 rangées de 3
        assertEquals(152f, gaugeGrid(768f, 312f, 6).second, 0.01f)
        val (cols, side) = gaugeGrid(748f, 200f, 6) // écran trop bas : la page défile, cartes de taille téléphone
        assertEquals(3, cols)
        assertEquals(200f, side, 0.01f)
        assertEquals(4 to 200f, gaugeGrid(900f, 270f, 4)) // Sport
    }

    /** Google Sans Flex 500, chiffres alignés : largeurs (dp) mesurées dans la police fournie, à 22 et 30 sp. */
    private val rpm = mapOf(22 to 63f, 30 to 85.4f) // « 3 250 », avec l'espace la plus large
    private val three = mapOf(22 to 42.1f, 30 to 57.1f) // « 118 »
    private val conso = mapOf(22 to 49f, 30 to 66.4f) // « 12,3 »

    @Test fun aucuneValeurDeJaugeCoupee() {
        for (w in 600..1400 step 7) for (h in 150..700 step 7) for (n in listOf(4, 6)) for (scale in listOf(1f, 1.15f, 1.3f)) {
            val (cols, side) = gaugeGrid(w.toFloat(), h.toFloat(), n)
            val size = if (side >= 170f) 30 else 22
            val at = "écran $w x $h, $n jauges, carte de $side dp, texte x$scale"
            assertTrue(at, cols * side + 8 * (cols - 1) <= w + 0.01f && side in 119.9f..200f)
            for ((name, wide) in listOf("régime" to rpm, "vitesse" to three, "consommation" to conso)) {
                val room = gaugeRoom(side, note = name == "consommation", fontScale = scale)
                val asked = wide.getValue(size) * scale
                val k = fitScale(asked, room)
                assertTrue("$name coupé : $at", asked * k <= room)
                if (scale == 1f) assertTrue("$name illisible (${size * k} sp) : $at", size * k >= 12f)
            }
        }
        // Le cas signalé : carte de 131 dp, régime à quatre chiffres et vitesse à trois chiffres.
        assertEquals(1f, fitScale(three.getValue(22), gaugeRoom(131f, note = false)), 0.001f)
        assertTrue(22 * fitScale(rpm.getValue(22), gaugeRoom(131f, note = false)) >= 15f)
    }

    @Test fun jaugesLisiblesInchangees() {
        // Grandes cartes : le régime tenait déjà, il garde sa taille.
        assertEquals(1f, fitScale(rpm.getValue(30), gaugeRoom(200f, note = false)), 0.001f)
        assertEquals(1f, fitScale(rpm.getValue(30), 106f), 0.001f) // téléphone en portrait
    }

    @Test fun nomsDesCartesDeLAccueil() {
        // Roboto Flex 600 à 18 sp : « Tableau de bord », « Diagnostic », « Trajets », « Données OBD2 ».
        val names = listOf(134.65f, 89f, 57.2f, 124.7f)
        // 411 dp de large : rien n'est coupé, rien ne change.
        assertEquals(List(4) { 18f }, nameSizes(names, (411f - 32 - 12) / 2 - 32, 18f))
        // 360 dp : tous les noms un peu plus petits, « Tableau de bord » tient.
        val sizes = nameSizes(names, 126f, 18f)
        assertEquals(List(4) { 16.5f }, sizes)
        assertTrue(names[0] * sizes[0] / 18 <= 126f)
        // Un mot très long (russe) est réduit seul au-delà de 90 %.
        val long = nameSizes(names + 175f, 126f, 18f)
        assertEquals(List(4) { 16f } + 12.5f, long)
        assertTrue(175f * long.last() / 18 <= 126f)
    }

    @Test fun nomSurDeuxLignes() {
        val w = { s: String -> s.length.toFloat() }
        assertEquals(15f, nameWidth("Tableau de bord", 1, w), 0f)
        assertEquals(7f, nameWidth("Tableau de bord", 2, w), 0f) // « Tableau » puis « de bord »
        assertEquals(12f, nameWidth("Performances", 2, w), 0f) // un seul mot : jamais coupé
    }
}
