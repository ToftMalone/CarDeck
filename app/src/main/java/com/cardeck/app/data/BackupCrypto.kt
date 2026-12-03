package com.cardeck.app.data

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.FilterOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Protection d'une sauvegarde, choisie par l'utilisateur. */
sealed class BackupLock {
    /** Aucune : fichier lisible par quiconque le récupère. */
    data object None : BackupLock()

    /** Chiffrée par CarDeck, sans mot de passe : [key] intégrée à l'application, [test] pour celle des versions de développement. */
    class App(val key: ByteArray, val test: Boolean) : BackupLock()

    /** Chiffrée avec la clé personnelle de l'utilisateur ([BackupKey]) : illisible sans son fichier-clé. */
    class Personal(val key: ByteArray) : BackupLock()
}

/** En-tête d'une sauvegarde, lisible sans clé : son mode de protection, affiché avant la restauration. */
class BackupHeader(val mode: Int, private val salt: ByteArray = ByteArray(0), private val check: ByteArray = ByteArray(0)) {
    /** Vrai si la clé personnelle [key] est celle de cette sauvegarde (mode [BackupCrypto.MODE_KEY]) ; rien n'est déchiffré. */
    fun opensWith(key: ByteArray): Boolean = mode == BackupCrypto.MODE_KEY && BackupCrypto.matches(key, salt, check)
}

/**
 * Format des sauvegardes. Version 2 (actuelle) : « CDBK », 2, mode, sel de 32 octets, 0 sur 4 octets et libellé vide (ex-champs
 * des modes « mot de passe » et « liée à l'appareil » de CarDeck 0.2 à 0.7, plus pris en charge), empreinte de la clé ;
 * puis, sauf en clair, AES-256-GCM par blocs de 64 Ko, en flux (rien n'est chargé entier en mémoire).
 * Chaque bloc est authentifié avec l'en-tête complet, son numéro et une marque de fin : un bloc modifié, déplacé ou retiré
 * (fichier tronqué) est détecté.
 *
 * Version 1 (CarDeck 0.1) : clé intégrée à l'application ([KEY_OFFICIAL]) ou de test ([KEY_TEST]), encore relue.
 * Les clés de l'application servent aussi au mode [MODE_APP] (versions publiées) et [MODE_APP_TEST] (développement).
 */
object BackupCrypto {
    // Version 1 : identifiant de clé.
    const val KEY_TEST = 0
    const val KEY_OFFICIAL = 1

    // Version 2 : mode de protection.
    const val MODE_PLAIN = 0
    const val MODE_APP = 1
    const val MODE_APP_TEST = 4

    /** Clé personnelle de l'utilisateur, gardée dans son fichier-clé (CarDeck 0.18 et plus). */
    const val MODE_KEY = 5

    /** Modes « mot de passe » (2) et « liée à l'appareil » (3) de CarDeck 0.2 à 0.7 : refusés avec un message clair. */
    private val MODES_RETIRED = setOf(2, 3)

    /** Sauvegarde de la version 1 (CarDeck 0.1), chiffrée avec la clé intégrée à l'application. */
    const val MODE_LEGACY = -1

    private val MAGIC = "CDBK".toByteArray(Charsets.US_ASCII)
    private const val CHUNK = 64 * 1024
    private const val TAG = 16
    private const val V1_HEADER = 4 + 1 + 1 + 32

    open class BadBackup(message: String) : Exception(message)

    /** Clé dérivée d'un secret (même calcul que le script de compilation pour la clé officielle de la version 1). */
    fun keyFromSecret(secret: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(("CarDeck sauvegarde v1\u0000$secret").toByteArray(Charsets.UTF_8))

    // ------------------------------------------------------------------ écriture (version 2)

    /** Flux protégé selon [lock] : tout ce qui y est écrit va vers [out] ; [OutputStream.close] termine le fichier. */
    fun encrypt(lock: BackupLock, out: OutputStream): OutputStream {
        val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val (mode, master) = when (lock) {
            BackupLock.None -> MODE_PLAIN to null
            is BackupLock.App -> (if (lock.test) MODE_APP_TEST else MODE_APP) to lock.key
            is BackupLock.Personal -> MODE_KEY to lock.key.also { require(it.size == BackupKey.SIZE) { "Clé personnelle invalide" } }
        }
        val key = master?.let { fileKey(it, salt) }
        val header = headerV2(mode, salt, key?.let { check(it) } ?: ByteArray(CHECK))
        out.write(header)
        return if (key == null) out else sealed(out, key, header)
    }

    private const val CHECK = 16

    /** Empreinte de vérification de la clé, dans l'en-tête : distingue une autre clé d'un fichier abîmé. */
    /** Vrai si la clé [master] donne, avec le [salt] du fichier, l'empreinte [check] de son en-tête. */
    internal fun matches(master: ByteArray, salt: ByteArray, check: ByteArray): Boolean =
        salt.size == 32 && check.size == CHECK && MessageDigest.isEqual(check(fileKey(master, salt)), check)

    private fun check(key: SecretKeySpec): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.encoded, "HmacSHA256")) }
            .doFinal("CarDeck vérification".toByteArray(Charsets.UTF_8)).copyOf(CHECK)

    /** Écrit au format de la version 1 (CarDeck 0.1) : réservé aux tests de relecture des anciennes sauvegardes. */
    internal fun encryptV1(master: ByteArray, keyId: Int, out: OutputStream): OutputStream {
        val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val header = MAGIC + byteArrayOf(1, keyId.toByte()) + salt
        out.write(header)
        return sealed(out, fileKey(master, salt), header)
    }

    private fun headerV2(mode: Int, salt: ByteArray, check: ByteArray): ByteArray {
        val b = ByteArrayOutputStream()
        DataOutputStream(b).apply { write(MAGIC); writeByte(2); writeByte(mode); write(salt); writeInt(0); write(check); writeShort(0) }
        return b.toByteArray()
    }

    private fun sealed(out: OutputStream, key: SecretKeySpec, header: ByteArray): OutputStream = object : FilterOutputStream(out) {
        private val buf = ByteArray(CHUNK)
        private var n = 0
        private var counter = 0L
        private var closed = false

        override fun write(b: Int) {
            if (n == CHUNK) emit(false)
            buf[n++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var o = off
            var left = len
            while (left > 0) {
                if (n == CHUNK) emit(false)
                val k = minOf(left, CHUNK - n)
                System.arraycopy(b, o, buf, n, k)
                n += k; o += k; left -= k
            }
        }

        private fun emit(last: Boolean) {
            val c = cipher(Cipher.ENCRYPT_MODE, key, header, counter++, last).doFinal(buf, 0, n)
            out.write(ByteBuffer.allocate(4).putInt(c.size).array())
            out.write(c)
            n = 0
        }

        override fun flush() = out.flush()

        override fun close() {
            if (closed) return
            closed = true
            emit(true)
            out.close()
        }
    }

    // ------------------------------------------------------------------ lecture

    private class Parsed(val header: ByteArray, val mode: Int, val salt: ByteArray, val v1: Boolean, val check: ByteArray = ByteArray(0))

    private fun parse(inp: DataInputStream): Parsed {
        val start = ByteArray(5)
        try { inp.readFully(start) } catch (_: EOFException) { throw BadBackup("Ce fichier n'est pas une sauvegarde CarDeck") }
        if (!start.copyOfRange(0, 4).contentEquals(MAGIC)) throw BadBackup("Ce fichier n'est pas une sauvegarde CarDeck")
        try {
            when (start[4].toInt()) {
                1 -> {
                    val rest = ByteArray(V1_HEADER - 5).also { inp.readFully(it) }
                    val header = start + rest
                    return Parsed(header, header[5].toInt(), header.copyOfRange(6, V1_HEADER), v1 = true)
                }
                2 -> {
                    val mode = inp.readUnsignedByte()
                    val salt = ByteArray(32).also { inp.readFully(it) }
                    val iterations = inp.readInt()
                    val check = ByteArray(CHECK).also { inp.readFully(it) }
                    val labelBytes = ByteArray(inp.readUnsignedShort()).also { inp.readFully(it) }
                    if (mode in MODES_RETIRED) throw BadBackup(
                        "Sauvegarde protégée par un mot de passe ou liée à un appareil (CarDeck 0.2 à 0.7) : ces protections ne sont plus prises en charge",
                    )
                    if (mode !in listOf(MODE_PLAIN, MODE_APP, MODE_APP_TEST, MODE_KEY)) throw BadBackup("Sauvegarde d'une version plus récente de CarDeck")
                    // En-tête tel qu'il est dans le fichier (authentifié avec chaque bloc).
                    val header = ByteArrayOutputStream().also { b ->
                        DataOutputStream(b).apply { write(start); writeByte(mode); write(salt); writeInt(iterations); write(check); writeShort(labelBytes.size); write(labelBytes) }
                    }.toByteArray()
                    return Parsed(header, mode, salt, v1 = false, check = check)
                }
                else -> throw BadBackup("Sauvegarde d'une version plus récente de CarDeck")
            }
        } catch (_: EOFException) {
            throw BadBackup("Sauvegarde incomplète")
        }
    }

    /** Lit seulement l'en-tête de la sauvegarde (mode de protection) ; lève [BadBackup] si ce n'en est pas une. */
    fun header(input: InputStream): BackupHeader {
        val p = parse(DataInputStream(input))
        return if (p.v1) BackupHeader(MODE_LEGACY) else BackupHeader(p.mode, p.salt, p.check)
    }

    /**
     * Flux de lecture du contenu. [legacyKeys] : clés de l'application par identifiant ([KEY_OFFICIAL], [KEY_TEST]),
     * pour les sauvegardes de la version 1 et le mode [MODE_APP]. [personal] : clé personnelle de l'utilisateur, pour le
     * mode [MODE_KEY]. Lève [BadBackup].
     */
    fun decrypt(input: InputStream, legacyKeys: Map<Int, ByteArray>, personal: ByteArray? = null): InputStream {
        val inp = DataInputStream(input)
        val p = parse(inp)
        if (p.v1) {
            val master = legacyKeys[p.mode] ?: throw BadBackup(
                when (p.mode) {
                    KEY_OFFICIAL -> "Sauvegarde officielle : à restaurer avec une version publiée de CarDeck"
                    KEY_TEST -> "Sauvegarde d'une version de développement : refusée par une version publiée de CarDeck"
                    else -> "Sauvegarde chiffrée avec une clé inconnue"
                },
            )
            return opened(inp, fileKey(master, p.salt), p.header) { BadBackup("Sauvegarde endommagée ou modifiée") }
        }
        return when (p.mode) {
            MODE_PLAIN -> inp
            MODE_APP, MODE_APP_TEST -> {
                val official = p.mode == MODE_APP
                val master = legacyKeys[if (official) KEY_OFFICIAL else KEY_TEST] ?: throw BadBackup(
                    if (official) "Sauvegarde chiffrée par une version publiée de CarDeck : à restaurer avec une version publiée"
                    else "Sauvegarde d'une version de développement : refusée par une version publiée de CarDeck",
                )
                verified(inp, p, fileKey(master, p.salt)) { BadBackup("Sauvegarde chiffrée par une autre édition de CarDeck") }
            }
            MODE_KEY -> {
                val master = personal ?: throw BadBackup("Sauvegarde chiffrée avec une clé personnelle : son fichier-clé est nécessaire")
                verified(inp, p, fileKey(master, p.salt)) { BadBackup("Ce fichier-clé n'est pas celui de cette sauvegarde") }
            }
            else -> throw BadBackup("Sauvegarde d'une version plus récente de CarDeck")
        }
    }

    /** Vérifie la clé avec l'empreinte de l'en-tête ([wrongKey] si elle ne correspond pas), puis ouvre le contenu. */
    private fun verified(inp: DataInputStream, p: Parsed, key: SecretKeySpec, wrongKey: () -> BadBackup): InputStream {
        if (!MessageDigest.isEqual(check(key), p.check)) throw wrongKey()
        return opened(inp, key, p.header) { BadBackup("Sauvegarde endommagée ou modifiée") }
    }

    /** [firstBlockFailure] : erreur si le tout premier bloc ne s'authentifie pas. */
    private fun opened(inp: DataInputStream, key: SecretKeySpec, header: ByteArray, firstBlockFailure: () -> BadBackup): InputStream = object : InputStream() {
        private var buf = ByteArray(0)
        private var pos = 0
        private var counter = 0L
        private var ended = false

        /** Charge le bloc suivant ; false à la fin authentifiée du fichier. */
        private fun next(): Boolean {
            while (pos >= buf.size) {
                if (ended) return false
                val len = try { inp.readInt() } catch (_: EOFException) { throw BadBackup("Sauvegarde incomplète") }
                if (len < TAG || len > CHUNK + TAG) throw BadBackup("Sauvegarde endommagée")
                val c = ByteArray(len)
                try { inp.readFully(c) } catch (_: EOFException) { throw BadBackup("Sauvegarde incomplète") }
                buf = try {
                    cipher(Cipher.DECRYPT_MODE, key, header, counter, false).doFinal(c)
                } catch (_: AEADBadTagException) {
                    try {
                        cipher(Cipher.DECRYPT_MODE, key, header, counter, true).doFinal(c).also { ended = true }
                    } catch (_: AEADBadTagException) {
                        throw if (counter == 0L) firstBlockFailure() else BadBackup("Sauvegarde endommagée ou modifiée")
                    }
                }
                counter++
                pos = 0
                if (ended && inp.read() != -1) throw BadBackup("Sauvegarde endommagée ou modifiée")
            }
            return true
        }

        override fun read(): Int = if (next()) buf[pos++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!next()) return -1
            val k = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, k)
            pos += k
            return k
        }

        override fun close() = inp.close()
    }

    // ------------------------------------------------------------------ clés

    private fun fileKey(master: ByteArray, salt: ByteArray): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(master, "HmacSHA256"))
        return SecretKeySpec(mac.doFinal(salt), "AES")
    }

    private fun cipher(mode: Int, key: SecretKeySpec, header: ByteArray, counter: Long, last: Boolean): Cipher {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(counter).array()
        return Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, key, GCMParameterSpec(TAG * 8, nonce))
            updateAAD(header)
            updateAAD(ByteBuffer.allocate(9).putLong(counter).put(if (last) 1 else 0).array())
        }
    }
}
