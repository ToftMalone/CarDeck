package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.URL

/** Protections ajoutées après l'audit de sécurité : serveur SMB, restauration, mise à jour. */
class SecuriteTest {
    @Test fun serveurSmbSeulementSurLeReseauLocal() {
        listOf("192.168.1.20", "10.0.0.5", "172.16.3.4", "169.254.1.1", "100.100.1.2", "fd12::1", "fe80::1")
            .forEach { assertTrue(it, SmbBackup.isLocal(InetAddress.getByName(it))) }
        listOf("8.8.8.8", "127.0.0.1", "0.0.0.0", "224.0.0.1", "100.128.0.1", "172.32.0.1", "2001:db8::1", "::1")
            .forEach { assertFalse(it, SmbBackup.isLocal(InetAddress.getByName(it))) }
    }

    @Test fun reglagesRestaures() {
        assertEquals(true, Backup.prefOk("onboarded", true, true))
        assertEquals(true, Backup.prefOk("activeVehicle", 12L, true))
        assertEquals(true, Backup.prefOk("lastGreeting", 3, true))
        assertEquals(true, Backup.prefOk("fuel_2", "SP98", true))
        // Type inattendu : la sauvegarde est refusée (le réglage ferait planter l'application au démarrage).
        assertEquals(false, Backup.prefOk("activeVehicle", "12", true))
        assertEquals(false, Backup.prefOk("activeVehicle", 12, true))
        assertEquals(false, Backup.prefOk("onboarded", null, true))
        assertEquals(false, Backup.prefOk("fuel_2", "x".repeat(5000), true))
        // Réglage inconnu ou mal nommé : ignoré.
        assertNull(Backup.prefOk("inconnu", "x", true))
        assertNull(Backup.prefOk("fuel_abc", "SP98", true))
        assertNull(Backup.prefOk("fuel_", "SP98", true))
        // Réveil Bluetooth : seulement depuis une sauvegarde chiffrée avec la clé.
        assertEquals(true, Backup.prefOk("wakeBtDevice_3", "AA:BB:CC:DD:EE:FF|Auto", true))
        assertNull(Backup.prefOk("wakeBtDevice_3", "AA:BB:CC:DD:EE:FF|Auto", false))
        assertNull(Backup.prefOk("wakeBt_3", true, false))
    }

    @Test fun cellulesSelonLeTypeDeLaColonne() {
        assertEquals(3L, Backup.cellFor("INTEGER", 3L))
        assertEquals(2.0, Backup.cellFor("REAL", 2L))
        assertEquals("Swift", Backup.cellFor("TEXT", "Swift"))
        assertNull(Backup.cellFor("TEXT", null))
        fun refused(type: String, v: Any?) = try { Backup.cellFor(type, v); false } catch (_: BackupCrypto.BadBackup) { true }
        assertTrue(refused("TEXT", ByteArray(4)))
        assertTrue(refused("INTEGER", "1"))
        assertTrue(refused("REAL", "1.5"))
        assertTrue(refused("TEXT", "x".repeat(70_000)))
    }

    @Test fun miseAJourSeulementDepuisGitHub() {
        assertTrue(Updater.githubHost(URL("https://github.com/ToftMalone/CarDeck/releases/download/v1.2.1/CarDeck-1.2.1.apk")))
        assertTrue(Updater.githubHost(URL("https://release-assets.githubusercontent.com/x")))
        assertFalse(Updater.githubHost(URL("https://github.com.example.net/x")))
        assertFalse(Updater.githubHost(URL("https://evilgithubusercontent.com/x")))
    }
}
