package com.cardeck.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.random.Random

class BackupCryptoTest {
    private val testKey = BackupCrypto.keyFromSecret("CarDeck test")
    private val app = BackupLock.App(testKey, test = true)

    private fun seal(data: ByteArray, lock: BackupLock = app): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(lock, out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun open(file: ByteArray, legacy: Map<Int, ByteArray> = mapOf(BackupCrypto.KEY_TEST to testKey)) =
        BackupCrypto.decrypt(ByteArrayInputStream(file), legacy).use { it.readBytes() }

    private fun fails(block: () -> Unit): BackupCrypto.BadBackup? = try { block(); null } catch (e: BackupCrypto.BadBackup) { e }

    /** Taille de l'en-tête de la version 2 : « CDBK », version, mode, sel, 4 octets à 0, empreinte, libellé vide. */
    private val header = 4 + 1 + 1 + 32 + 4 + 16 + 2

    @Test fun allerRetourDeuxModes() {
        for (lock in listOf(BackupLock.None, app)) {
            for (size in listOf(0, 1, 65_536, 65_537, 300_000)) {
                val data = Random(size).nextBytes(size)
                assertArrayEquals(data, open(seal(data, lock)))
            }
        }
    }

    @Test fun enTete() {
        assertEquals(BackupHeader(BackupCrypto.MODE_APP_TEST), BackupCrypto.header(ByteArrayInputStream(seal(byteArrayOf(1)))))
        assertEquals(BackupCrypto.MODE_PLAIN, BackupCrypto.header(ByteArrayInputStream(seal(byteArrayOf(1), BackupLock.None))).mode)
        assertEquals(header, seal(ByteArray(0), BackupLock.None).size)
    }

    @Test fun enClairLisible() {
        val data = "Swift Sport · trajet Paris-Lyon".repeat(50).toByteArray()
        assertTrue(String(seal(data, BackupLock.None), Charsets.ISO_8859_1).contains("Swift Sport"))
    }

    @Test fun chiffreIllisible() {
        val data = "Swift Sport · trajet Paris-Lyon".repeat(50).toByteArray()
        val file = seal(data)
        assertFalse(String(file, Charsets.ISO_8859_1).contains("Swift"))
        // Deux sauvegardes identiques donnent deux fichiers différents (sel aléatoire).
        assertFalse(file.contentEquals(seal(data)))
    }

    @Test fun anciennesProtectionsRefusees() {
        // Modes « mot de passe » (2) et « liée à l'appareil » (3) de CarDeck 0.2 à 0.7 : message clair, dès l'en-tête.
        for (mode in listOf(2, 3)) {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply { write("CDBK".toByteArray()); writeByte(2); writeByte(mode); write(ByteArray(32)); writeInt(210_000); write(ByteArray(16)); writeShort(0) }
            val file = b.toByteArray() + ByteArray(100)
            assertTrue(fails { BackupCrypto.header(ByteArrayInputStream(file)) }!!.message!!.contains("0.2 à 0.7"))
            assertTrue(fails { open(file) }!!.message!!.contains("plus prises en charge"))
        }
    }

    @Test fun modificationDetectee() {
        val file = seal(Random(1).nextBytes(100_000))
        file[file.size / 2] = (file[file.size / 2].toInt() xor 1).toByte()
        assertEquals("Sauvegarde endommagée ou modifiée", fails { open(file) }?.message)
    }

    @Test fun enTeteModifieDetecte() {
        // L'en-tête est authentifié avec chaque bloc : en changer un octet hors clé rend le fichier illisible.
        val file = seal(Random(5).nextBytes(1000))
        file[4 + 1 + 1 + 32] = 1
        assertEquals("Sauvegarde endommagée ou modifiée", fails { open(file) }?.message)
    }

    @Test fun troncatureDetectee() {
        val file = seal(Random(2).nextBytes(200_000))
        // Fichier coupé juste après un bloc complet : la marque de fin manque.
        val cut = header + 4 + 65_536 + 16
        assertEquals("Sauvegarde incomplète", fails { open(file.copyOf(cut)) }?.message)
    }

    @Test fun ancienneSauvegardeRelue() {
        val key = BackupCrypto.keyFromSecret("clé officielle")
        val out = ByteArrayOutputStream()
        BackupCrypto.encryptV1(key, BackupCrypto.KEY_OFFICIAL, out).use { it.write(byteArrayOf(7, 8, 9)) }
        val file = out.toByteArray()
        assertEquals(BackupCrypto.MODE_LEGACY, BackupCrypto.header(ByteArrayInputStream(file)).mode)
        assertArrayEquals(byteArrayOf(7, 8, 9), open(file, legacy = mapOf(BackupCrypto.KEY_OFFICIAL to key)))
        assertTrue(fails { open(file, legacy = emptyMap()) }!!.message!!.contains("version publiée"))
        // Une version publiée refuse la clé de test (publique).
        val t = ByteArrayOutputStream()
        BackupCrypto.encryptV1(BackupCrypto.keyFromSecret("CarDeck test"), BackupCrypto.KEY_TEST, t).use { it.write(byteArrayOf(1)) }
        assertTrue(fails { open(t.toByteArray(), legacy = mapOf(BackupCrypto.KEY_OFFICIAL to key)) }!!.message!!.contains("développement"))
    }

    @Test fun chiffreeParCarDeck() {
        val official = BackupCrypto.keyFromSecret("clé officielle")
        val test = BackupCrypto.keyFromSecret("CarDeck test")
        val data = "Swift Sport · trajet Paris-Lyon".repeat(50).toByteArray()
        val file = seal(data, BackupLock.App(official, test = false))
        assertFalse(String(file, Charsets.ISO_8859_1).contains("Swift"))
        assertEquals(BackupCrypto.MODE_APP, BackupCrypto.header(ByteArrayInputStream(file)).mode)
        assertArrayEquals(data, open(file, legacy = mapOf(BackupCrypto.KEY_OFFICIAL to official)))
        // Une version de développement ne relit pas une sauvegarde d'une version publiée, et inversement.
        assertTrue(fails { open(file, legacy = mapOf(BackupCrypto.KEY_TEST to test)) }!!.message!!.contains("version publiée"))
        val dev = seal(data, BackupLock.App(test, test = true))
        assertEquals(BackupCrypto.MODE_APP_TEST, BackupCrypto.header(ByteArrayInputStream(dev)).mode)
        assertTrue(fails { open(dev, legacy = mapOf(BackupCrypto.KEY_OFFICIAL to official)) }!!.message!!.contains("développement"))
        // Clé officielle différente (autre édition signée) : refus clair.
        assertTrue(fails { open(file, legacy = mapOf(BackupCrypto.KEY_OFFICIAL to test)) }!!.message!!.contains("autre édition"))
    }

    @Test fun fichierEtranger() {
        assertEquals("Ce fichier n'est pas une sauvegarde CarDeck", fails { open("PK\u0003\u0004 zip quelconque".toByteArray() + ByteArray(64)) }?.message)
    }
}
