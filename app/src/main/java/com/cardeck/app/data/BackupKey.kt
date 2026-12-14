package com.cardeck.app.data

import android.annotation.SuppressLint
import android.content.Context
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Clé personnelle des sauvegardes : 32 octets tirés au hasard une seule fois, propres à l'utilisateur. Elle n'est ni dans
 * l'application ni dans les sauvegardes : elle vit sur le téléphone (voir [BackupKeyStore]) et dans un petit fichier-clé
 * que l'utilisateur range ailleurs. Sans ce fichier, une sauvegarde chiffrée avec elle est illisible sur un autre appareil.
 */
object BackupKey {
    const val SIZE = 32
    private const val TITLE = "CarDeck clé de sauvegarde v1"

    /** Taille maximale lue d'un fichier-clé (un vrai fait moins de 200 octets). */
    const val MAX_FILE = 4096

    fun generate(): ByteArray = ByteArray(SIZE).also { SecureRandom().nextBytes(it) }

    private fun sha(label: String, key: ByteArray) = MessageDigest.getInstance("SHA-256").digest(label.toByteArray(Charsets.UTF_8) + key)

    /** Empreinte courte de la clé (« A1B2-C3D4 ») : reconnaît une clé sans rien révéler d'elle. */
    fun fingerprint(key: ByteArray): String =
        sha("CarDeck empreinte de clé\u0000", key).take(4).joinToString("") { "%02X".format(it) }.let { it.substring(0, 4) + "-" + it.substring(4) }

    /** Nom proposé pour le fichier-clé. */
    fun fileName(key: ByteArray): String = "CarDeck-cle-" + fingerprint(key) + ".cdkey"

    /** Contenu du fichier-clé : titre, clé en base64, contrôle (détecte un fichier abîmé), puis un rappel pour l'utilisateur. */
    fun toFile(key: ByteArray): String {
        require(key.size == SIZE) { "Clé invalide" }
        val control = sha("CarDeck contrôle de clé\u0000", key).take(4).joinToString("") { "%02x".format(it) }
        return "$TITLE\n" + Base64.getEncoder().encodeToString(key) + "\n$control\n" +
            "# Empreinte " + fingerprint(key) + ". Gardez ce fichier en lieu sûr, à part de vos sauvegardes : " +
            "sans lui, elles sont illisibles sur un autre appareil.\n"
    }

    /** Clé d'un fichier-clé, ou null si ce n'en est pas un (ou s'il est abîmé). */
    fun parse(text: String): ByteArray? {
        val lines = text.removePrefix("\uFEFF").lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        if (lines.size != 3 || lines[0] != TITLE) return null
        val key = runCatching { Base64.getDecoder().decode(lines[1]) }.getOrNull()?.takeIf { it.size == SIZE } ?: return null
        val control = sha("CarDeck contrôle de clé\u0000", key).take(4).joinToString("") { "%02x".format(it) }
        return key.takeIf { control.equals(lines[2], ignoreCase = true) }
    }
}

/**
 * Clé personnelle gardée sur le téléphone, chiffrée par l'Android Keystore ([KeystoreBox]). Fichier à part (« cardeck_cle ») :
 * elle n'est jamais écrite dans une sauvegarde, et une restauration ne la touche pas.
 */
class BackupKeyStore(ctx: Context, private val box: SecretBox = KeystoreBox("cardeck_cle")) {
    private val sp = ctx.getSharedPreferences("cardeck_cle", Context.MODE_PRIVATE)

    /** Clé du téléphone, ou null s'il n'en a pas (ou si elle n'est plus lisible : le fichier-clé permet de la remettre). */
    fun load(): ByteArray? = sp.getString("cle", null)?.let { box.open(it) }
        ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }?.takeIf { it.size == BackupKey.SIZE }

    @SuppressLint("UseKtx") // edit {} de core-ktx ne renvoie pas le résultat de commit().
    fun save(key: ByteArray) {
        require(key.size == BackupKey.SIZE) { "Clé invalide" }
        // commit() signale un échec d'écriture par false (sans exception) : il ne doit pas passer inaperçu.
        check(sp.edit().putString("cle", box.seal(Base64.getEncoder().encodeToString(key))).commit()) { "Enregistrement de la clé impossible" }
    }
}
