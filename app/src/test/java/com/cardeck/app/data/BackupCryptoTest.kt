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
    private val mine = ByteArray(32) { (it * 7 + 1).toByte() }
    private val other = ByteArray(32) { (it * 3 + 5).toByte() }
    private val personal = BackupLock.Personal(mine)

    private fun seal(data: ByteArray, lock: BackupLock = personal): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCrypto.encrypt(lock, out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun open(file: ByteArray, key: ByteArray? = mine) =
        BackupCrypto.decrypt(ByteArrayInputStream(file), key).use { it.readBytes() }

    private fun fails(block: () -> Unit): BackupCrypto.BadBackup? = try { block(); null } catch (e: BackupCrypto.BadBackup) { e }

    /** Taille de l'en-tête de la version 2 : « CDBK », version, mode, sel, 4 octets à 0, empreinte, libellé vide. */
    private val header = 4 + 1 + 1 + 32 + 4 + 16 + 2

    @Test fun allerRetourDeuxModes() {
        for (lock in listOf(BackupLock.None, personal)) {
            for (size in listOf(0, 1, 65_536, 65_537, 300_000)) {
                val data = Random(size).nextBytes(size)
                assertArrayEquals(data, open(seal(data, lock)))
            }
        }
    }

    @Test fun enTete() {
        assertEquals(BackupCrypto.MODE_KEY, BackupCrypto.header(ByteArrayInputStream(seal(byteArrayOf(1)))).mode)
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

    @Test fun anciensFormatsRefuses() {
        // Modes 1 à 4 (clé de l'application, mot de passe, liée à l'appareil) et version 1 : message clair, dès l'en-tête.
        for (mode in 1..4) {
            val b = ByteArrayOutputStream()
            DataOutputStream(b).apply { write("CDBK".toByteArray()); writeByte(2); writeByte(mode); write(ByteArray(32)); writeInt(0); write(ByteArray(16)); writeShort(0) }
            val file = b.toByteArray() + ByteArray(100)
            assertTrue(fails { BackupCrypto.header(ByteArrayInputStream(file)) }!!.message!!.contains("plus pris en charge"))
            assertTrue(fails { open(file) }!!.message!!.contains("0.1 à 0.18"))
        }
        val v1 = "CDBK".toByteArray() + byteArrayOf(1, 1) + ByteArray(132)
        assertTrue(fails { open(v1) }!!.message!!.contains("plus pris en charge"))
        // Mode inconnu : sauvegarde d'une version plus récente.
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply { write("CDBK".toByteArray()); writeByte(2); writeByte(9); write(ByteArray(32)); writeInt(0); write(ByteArray(16)); writeShort(0) }
        assertTrue(fails { open(b.toByteArray()) }!!.message!!.contains("plus récente"))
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

    @Test fun fichierEtranger() {
        assertEquals("Ce fichier n'est pas une sauvegarde CarDeck", fails { open("PK\u0003\u0004 zip quelconque".toByteArray() + ByteArray(64)) }?.message)
    }

    // ------------------------------------------------------------------ clé personnelle (fichier-clé)

    private fun openWith(file: ByteArray, key: ByteArray?) = open(file, key)

    @Test fun clePersonnelleAllerRetour() {
        for (size in listOf(0, 1, 65_536, 300_000)) {
            val data = Random(size).nextBytes(size)
            assertArrayEquals(data, openWith(seal(data, BackupLock.Personal(mine)), mine))
        }
    }

    /** Sans la clé, ou avec une autre, la sauvegarde reste fermée, avec un message clair. */
    @Test fun clePersonnelleExigee() {
        val file = seal("secret".toByteArray(), BackupLock.Personal(mine))
        assertEquals("Sauvegarde chiffrée avec une clé personnelle : son fichier-clé est nécessaire", fails { openWith(file, null) }?.message)
        assertEquals("Ce fichier-clé n'est pas celui de cette sauvegarde", fails { openWith(file, other) }?.message)
        assertFalse(String(file, Charsets.ISO_8859_1).contains("secret"))
    }

    /** L'en-tête dit, sans rien déchiffrer, si une clé est la bonne ; jamais pour une sauvegarde d'un autre mode. */
    @Test fun enTeteReconnaitLaCle() {
        val h = BackupCrypto.header(ByteArrayInputStream(seal(byteArrayOf(1), BackupLock.Personal(mine))))
        assertEquals(BackupCrypto.MODE_KEY, h.mode)
        assertTrue(h.opensWith(mine))
        assertFalse(h.opensWith(other))
        assertFalse(BackupCrypto.header(ByteArrayInputStream(seal(byteArrayOf(1), BackupLock.None))).opensWith(mine))
    }

    @Test fun clePersonnelleModifiee() {
        val file = seal(ByteArray(1000) { 9 }, BackupLock.Personal(mine))
        file[file.size - 20] = (file[file.size - 20] + 1).toByte()
        assertEquals("Sauvegarde endommagée ou modifiée", fails { openWith(file, mine) }?.message)
    }

    @Test fun fichierCle() {
        val text = BackupKey.toFile(mine)
        assertArrayEquals(mine, BackupKey.parse(text))
        assertArrayEquals(mine, BackupKey.parse("\uFEFF" + text.replace("\n", "\r\n")))
        assertTrue(Regex("[0-9A-F]{4}-[0-9A-F]{4}").matches(BackupKey.fingerprint(mine)))
        assertFalse(BackupKey.fingerprint(mine) == BackupKey.fingerprint(other))
        assertEquals("CarDeck-cle-" + BackupKey.fingerprint(mine) + ".cdkey", BackupKey.fileName(mine))
        assertTrue(text.toByteArray().size < BackupKey.MAX_FILE)
        // Fichier abîmé, tronqué ou étranger : refusé.
        val lines = text.lines()
        assertEquals(null, BackupKey.parse(""))
        assertEquals(null, BackupKey.parse("pas une clé"))
        assertEquals(null, BackupKey.parse(lines[0] + "\n" + lines[1]))
        assertEquals(null, BackupKey.parse(lines[0] + "\n" + lines[1].replaceFirst(lines[1][3], if (lines[1][3] == 'A') 'B' else 'A') + "\n" + lines[2]))
        assertEquals(null, BackupKey.parse(lines[0] + "\nAAAA\n" + lines[2]))
        // Deux clés créées ne sont jamais les mêmes.
        assertFalse(BackupKey.generate().contentEquals(BackupKey.generate()))
        assertEquals(32, BackupKey.generate().size)
    }

    /** Statut de code défaut inconnu (sauvegarde fabriquée) : ignoré, jamais d'exception. */
    @Test fun statutDeCodeInconnu() {
        assertEquals(DtcStatus.Stored, DtcStatus.of("Stored"))
        assertEquals(null, DtcStatus.of("N'existe pas"))
        assertEquals(null, DtcStatus.of(null))
        assertEquals(null, DtcStatus.of("stored"))
    }
}
