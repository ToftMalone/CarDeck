package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Découvertes de l'explorateur : jamais montrées sous le nom d'une autre voiture, jamais perdues par une restauration. */
class ExplorerFoldersTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var folders: ExplorerFolders

    @Before fun open() { folders = ExplorerFolders(tmp.root) }

    private fun data(id: Long) = File(tmp.root, "explorateur/$id/decouvertes.json")
    private fun explore(id: Long, what: String) = data(id).run { parentFile!!.mkdirs(); writeText(what) }
    private fun found(id: Long) = data(id).takeIf { it.isFile }?.readText()

    private val swift = 1_000L
    private val picanto = 2_000L

    @Test fun autreVoitureSousLeMemeNumero() {
        explore(1, "swift")
        folders.match(mapOf(1L to swift))
        // Restauration de la sauvegarde d'un autre téléphone, où le n° 1 est une Picanto.
        folders.match(mapOf(1L to picanto))
        assertEquals(null, found(1))
        assertEquals(1, folders.asideCount())
        // La Picanto est explorée à son tour, puis la Swift revient : chacune retrouve ses découvertes.
        explore(1, "picanto")
        folders.match(mapOf(1L to picanto))
        folders.match(mapOf(1L to swift))
        assertEquals("swift", found(1))
        folders.match(mapOf(1L to picanto))
        assertEquals("picanto", found(1))
        assertEquals(1, folders.asideCount())
    }

    @Test fun memeVehiculeGarde() {
        explore(1, "swift")
        folders.match(mapOf(1L to swift))
        // Sauvegarde du même téléphone : rien ne bouge, même après plusieurs lancements.
        repeat(3) { folders.match(mapOf(1L to swift, 2L to picanto)) }
        assertEquals("swift", found(1))
        assertEquals(0, folders.asideCount())
    }

    @Test fun vehiculeAbsentDeLaSauvegarde() {
        explore(1, "swift"); explore(2, "picanto")
        folders.match(mapOf(1L to swift, 2L to picanto))
        folders.match(mapOf(1L to swift))
        assertEquals("swift", found(1)); assertEquals(null, found(2))
        folders.match(mapOf(1L to swift, 2L to picanto))
        assertEquals("picanto", found(2)); assertEquals(0, folders.asideCount())
    }

    @Test fun anciensDossiersSansVehicule() {
        // Dossiers d'avant le marquage, dont le véhicule n'est plus au garage : gardés de côté, sans s'écraser l'un l'autre.
        explore(5, "a"); folders.match(emptyMap())
        explore(5, "b"); folders.match(emptyMap())
        assertEquals(2, folders.asideCount())
        // Sans date de création connue, aucun n'est attribué à un véhicule.
        folders.match(mapOf(5L to swift))
        assertEquals(null, found(5))
        folders.deleteAside()
        assertEquals(0, folders.asideCount())
    }

    @Test fun vehiculeSupprime() {
        explore(1, "swift")
        folders.match(mapOf(1L to swift))
        folders.delete(1)
        assertFalse(data(1).parentFile!!.exists())
        folders.match(emptyMap())
        assertEquals(0, folders.asideCount())
        assertTrue(File(tmp.root, "explorateur").listFiles().orEmpty().isEmpty())
    }

    @Test fun decouvertesEffaceesDepuisLExplorateur() {
        explore(1, "swift")
        folders.match(mapOf(1L to swift))
        // Effacées depuis la page (dossier seul), puis nouvelle exploration : la marque d'avant ne trompe pas.
        data(1).parentFile!!.deleteRecursively()
        folders.match(mapOf(1L to picanto))
        explore(1, "picanto")
        folders.match(mapOf(1L to picanto))
        assertEquals("picanto", found(1))
        assertEquals(0, folders.asideCount())
    }
}
