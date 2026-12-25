package com.cardeck.app.data

import android.content.pm.PackageManager
import com.cardeck.app.carBusyMessage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.InputStream

/** Sauvegarde, restauration et mise à jour : ce qui protège les données de l'utilisateur. */
class DonneesTest {
    @After
    fun reset() { I18n.lang = Lang.Fr }

    // ---- Mise à jour ----

    @Suppress("DEPRECATION")
    @Test fun lesDeuxDrapeauxDeSignatureDesAndroid9() {
        // Android 9 et 10 ne lisent les certificats d'un fichier APK qu'avec l'ancien drapeau.
        for (sdk in 28..36) {
            val f = Updater.signerFlags(sdk)
            assertTrue("$sdk", f and PackageManager.GET_SIGNATURES != 0)
            assertTrue("$sdk", f and PackageManager.GET_SIGNING_CERTIFICATES != 0)
        }
        // Android 8 ne connaît pas le nouveau.
        for (sdk in 26..27) assertEquals(PackageManager.GET_SIGNATURES, Updater.signerFlags(sdk))
    }

    @Test fun seulLApkSigneParLaMemeCleEstAccepte() {
        fun s(vararg now: String, history: Set<String> = now.toSet()) = Updater.Signers(now.toSet(), history)
        assertTrue(Updater.sameSigner(s("a"), s("a")))
        assertFalse(Updater.sameSigner(s("a"), s("b")))
        // Rotation de clé : l'ancienne clé, celle de l'appli installée, figure dans l'historique de l'APK (et pas l'inverse).
        assertTrue(Updater.sameSigner(s("a"), s("b", history = setOf("a", "b"))))
        assertFalse(Updater.sameSigner(s("b", history = setOf("a", "b")), s("a")))
        // Plusieurs signataires : exactement les mêmes.
        assertTrue(Updater.sameSigner(s("a", "b"), s("b", "a")))
        assertFalse(Updater.sameSigner(s("a"), s("a", "b")))
        assertFalse(Updater.sameSigner(s("a", "b"), s("a")))
        // Certificats illisibles, d'un côté ou des deux : jamais accepté.
        assertFalse(Updater.sameSigner(s(), s()))
        assertFalse(Updater.sameSigner(s("a"), s()))
        assertFalse(Updater.sameSigner(s(), s("a")))
    }

    // ---- Lecture de la base par tranches ----

    /** Lit [ids] comme la base : les lignes qui suivent « after », [size] au plus. Renvoie les lignes lues et le nombre de lectures. */
    private fun slices(ids: List<Long>, size: Int): Pair<List<Long>, Int> {
        val seen = ArrayList<Long>()
        var reads = 0
        Backup.slices(size) { after ->
            reads++
            val part = ids.filter { it > after }.sorted().take(size)
            seen += part
            part.size to (part.lastOrNull() ?: after)
        }
        return seen to reads
    }

    @Test fun chaqueLigneLueUneSeuleFois() {
        val ids = (1L..10_000L).filter { it % 7 != 0L } // numéros manquants : trajets supprimés
        assertEquals(ids, slices(ids, 500).first)
        assertEquals(ids.size / 500 + 1, slices(ids, 500).second)
        assertEquals(emptyList<Long>() to 1, slices(emptyList(), 500))
        // Nombre de lignes multiple de la tranche, et numéro négatif.
        assertEquals((1L..1000L).toList(), slices((1L..1000L).toList(), 500).first)
        assertEquals(listOf(-3L, 0L, 4L), slices(listOf(-3L, 0L, 4L), 2).first)
    }

    // ---- Restauration ----

    @Test fun ligneSansParentIgnoree() {
        assertEquals("INSERT INTO vehicles(id,nickname) VALUES(?1,?2)", Backup.insertSql("vehicles", listOf("id", "nickname")))
        assertEquals(
            "INSERT INTO trip_samples(t,trip_id,pid) SELECT ?1,?2,?3 WHERE EXISTS(SELECT 1 FROM trips WHERE id=?2)",
            Backup.insertSql("trip_samples", listOf("t", "trip_id", "pid")),
        )
        assertEquals(
            "INSERT INTO scan_codes(scan_id) SELECT ?1 WHERE EXISTS(SELECT 1 FROM scans WHERE id=?1)",
            Backup.insertSql("scan_codes", listOf("scan_id")),
        )
        // Toutes les tables liées sont couvertes : une seule oubliée ferait refuser toute la sauvegarde.
        mapOf("trips" to "vehicle_id", "trip_points" to "trip_id", "trip_samples" to "trip_id", "scans" to "vehicle_id", "scan_codes" to "scan_id", "perf_runs" to "vehicle_id")
            .forEach { (t, key) -> assertTrue(t, "WHERE EXISTS" in Backup.insertSql(t, listOf(key))) }
    }

    /** Contenu de [size] octets sans rien allouer. */
    private class Zeros(private var size: Long) : InputStream() {
        override fun read(): Int = if (size-- > 0) 0 else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (size <= 0) return -1
            return minOf(size, len.toLong()).toInt().also { size -= it }
        }
    }

    /** Lit tout ; renvoie le message du refus, null si la lecture va au bout. */
    private fun drain(content: Long, packed: Long, free: () -> Long): String? {
        val buf = ByteArray(1024 * 1024)
        val input = Backup.Limited(Zeros(content), { packed }, free)
        return try { while (input.read(buf) >= 0) Unit; null } catch (e: BackupCrypto.BadBackup) { e.message }
    }

    @Test fun grandeSauvegardeAcceptee() {
        val go = 1024L * 1024 * 1024
        // Des années de trajets : 3 Gio de contenu, compressés une dizaine de fois.
        assertNull(drain(3 * go, 3 * go / 10) { 20 * go })
        // Fichier piégé : un petit fichier qui se décompresse sans fin.
        assertEquals("Sauvegarde anormalement volumineuse : restauration refusée", drain(3 * go, 1024 * 1024) { 20 * go })
        // Plus de place sur le téléphone : arrêt avant de le remplir.
        assertEquals(Backup.NO_SPACE, drain(3 * go, 3 * go / 10) { 50L * 1024 * 1024 })
    }

    @Test fun rienNEstRemplacePendantUnTravailAvecLaVoiture() {
        assertNull(carBusyMessage(scanning = false, clearing = false, exploring = false))
        val all = listOf(carBusyMessage(true, false, false), carBusyMessage(false, true, false), carBusyMessage(false, false, true))
        assertEquals(3, all.filterNotNull().toSet().size)
    }

    // ---- Traductions ----

    @Test fun nouveauxMessagesTraduits() {
        I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
        val texts = listOfNotNull(carBusyMessage(true, false, false), carBusyMessage(false, true, false), carBusyMessage(false, false, true)) + listOf(
            Backup.NO_SPACE, "Téléchargement impossible : ${Backup.NO_SPACE}",
            "Trajet en cours : supprimez ce véhicule une fois le moteur arrêté",
            "Diagnostic non enregistré : ce véhicule n'est plus dans le garage",
            "Sauvegarde restaurée · 1 véhicule, 1 trajet · données incomplètes ignorées : 12",
            "Sauvegarde restaurée · 2 véhicules, 31 trajets · données incomplètes ignorées : 12",
            "1 véhicule absent du garage · toucher pour les effacer", "2 véhicules absents du garage · toucher pour les effacer",
            "Téléchargement terminé. Un trajet est en cours : l'installation s'ouvrira à la fin du trajet.",
            "Lecture de la sauvegarde…", "Suppression…", "Masquer", "Explorations mises de côté",
        )
        val french = Regex("\\b(en cours|sauvegarde|véhicule|trajet|du garage|téléphone|ignorées|attendez|toucher|moteur)", RegexOption.IGNORE_CASE)
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            texts.forEach { assertFalse("${l.code} : $it -> ${tr(it)}", tr(it) == it || french.containsMatchIn(tr(it))) }
        }
        I18n.lang = Lang.De
        assertEquals("Sicherung wiederhergestellt · 2 Fahrzeug(e), 31 Fahrt(en) · unvollständige Daten übersprungen: 12", tr("Sauvegarde restaurée · 2 véhicules, 31 trajets · données incomplètes ignorées : 12"))
    }
}
