package com.cardeck.app.data

import android.content.Context
import android.database.Cursor
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction
import com.cardeck.app.BuildConfig
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Sauvegarde complète de l'application (véhicules, trajets, diagnostics, préférences), protégée au choix de l'utilisateur
 * ([BackupLock]) : en clair ou chiffrée avec sa clé personnelle.
 */
object Backup {
    private const val FORMAT = 1

    /** Tables sauvegardées, dans l'ordre de restauration (parents avant enfants). */
    private val TABLES = listOf("vehicles", "trips", "trip_points", "trip_samples", "scans", "scan_codes", "perf_runs")

    class Summary(val vehicles: Int, val trips: Int)

    /** En-tête de la sauvegarde (mode de protection), sans rien déchiffrer. */
    fun header(input: InputStream): BackupHeader = input.use { BackupCrypto.header(it) }

    fun write(ctx: Context, repo: Repo, out: OutputStream, lock: BackupLock): Summary {
        val d = DataOutputStream(GZIPOutputStream(BackupCrypto.encrypt(lock, out), 64 * 1024).buffered(64 * 1024))
        d.use {
            d.writeUTF("CarDeck"); d.writeInt(FORMAT); d.writeInt(DB_VERSION); d.writeLong(System.currentTimeMillis()); d.writeUTF(BuildConfig.VERSION_NAME)
            val prefs = Prefs(ctx).raw.all.filterValues { it != null }
            d.writeInt(prefs.size)
            prefs.forEach { (k, v) -> d.writeUTF(k); writeValue(d, v) }
            val db = repo.sql
            d.writeInt(TABLES.size)
            for (t in TABLES) {
                d.writeUTF(t)
                db.rawQuery("SELECT * FROM $t", null).use { c ->
                    d.writeInt(c.columnCount)
                    c.columnNames.forEach { d.writeUTF(it) }
                    while (c.moveToNext()) {
                        d.writeBoolean(true)
                        for (i in 0 until c.columnCount) writeValue(d, cell(c, i))
                    }
                    d.writeBoolean(false)
                }
            }
        }
        return Summary(repo.vehicles.value.size, count(repo, "trips"))
    }

    /**
     * Remplace toutes les données par celles de la sauvegarde ; rien n'est modifié si elle est invalide ou endommagée.
     * [mode] : protection montrée à l'utilisateur ([BackupCrypto.MODE_KEY] ou [BackupCrypto.MODE_PLAIN]), exigée du fichier.
     *
     * Une sauvegarde peut venir de n'importe où : chaque réglage est vérifié (nom connu, type attendu) et chaque valeur de la
     * base doit avoir le type de sa colonne, sinon rien n'est écrit. Une sauvegarde en clair n'est pas authentifiée : elle ne
     * peut pas désigner de boîtier OBD2 ni d'appareil de réveil Bluetooth (à réassocier après la restauration).
     */
    fun read(ctx: Context, repo: Repo, input: InputStream, personal: ByteArray?, mode: Int): Summary {
        val trusted = mode == BackupCrypto.MODE_KEY
        val plain = BackupCrypto.decrypt(input, personal, expectMode = mode)
        // Octets compressés lus : la décompression est bornée par rapport à eux (voir [Limited]).
        val packed = Counted(plain)
        // Un fichier en clair n'a pas d'authentification : un fichier qui n'est pas du gzip est signalé simplement.
        val gz = try { GZIPInputStream(packed, 64 * 1024) } catch (_: java.util.zip.ZipException) { throw BackupCrypto.BadBackup("Sauvegarde illisible") }
        val d = DataInputStream(Limited(gz, packed).buffered(64 * 1024))
        val prefs = d.use {
            if (d.readUTF() != "CarDeck" || d.readInt() != FORMAT) throw BackupCrypto.BadBackup("Sauvegarde illisible")
            if (d.readInt() > DB_VERSION) throw BackupCrypto.BadBackup("Sauvegarde d'une version plus récente de CarDeck : mettez l'application à jour")
            d.readLong(); d.readUTF()
            // Réglages inconnus ou retirés : ignorés. Type inattendu : sauvegarde refusée (il ferait planter l'application).
            val prefs = buildMap {
                repeat(count(d, MAX_PREFS)) {
                    val k = d.readUTF()
                    val v = readValue(d)
                    when (prefOk(k, v, trusted)) {
                        true -> put(k, v!!)
                        false -> throw BackupCrypto.BadBackup("Sauvegarde illisible")
                        null -> Unit
                    }
                }
            }
            val db = repo.sql
            db.transaction {
                TABLES.asReversed().forEach { db.delete(it, null, null) }
                repeat(count(d, 64)) {
                    val table = d.readUTF()
                    val cols = (0 until count(d, 256)).map { d.readUTF() }
                    // Colonnes et tables inconnues de ce schéma (sauvegarde plus ancienne, table retirée) : ignorées.
                    val types = if (table in TABLES) db.rawQuery("PRAGMA table_info($table)", null).use { c ->
                        buildMap { while (c.moveToNext()) put(c.getString(1), c.getString(2).uppercase(java.util.Locale.ROOT)) }
                    } else emptyMap()
                    val keep = cols.indices.filter { cols[it] in types && !(table == "vehicles" && !trusted && cols[it] in ADAPTER_COLS) }
                    val stmt = if (keep.isEmpty()) null else db.compileStatement(
                        "INSERT INTO $table(${keep.joinToString(",") { cols[it] }}) VALUES(${keep.joinToString(",") { "?" }})",
                    )
                    while (d.readBoolean()) {
                        val row = cols.map { readValue(d) }
                        if (stmt == null) continue
                        stmt.clearBindings()
                        keep.forEachIndexed { j, i ->
                            when (val v = cellFor(types.getValue(cols[i]), row[i])) {
                                null -> stmt.bindNull(j + 1)
                                is Long -> stmt.bindLong(j + 1, v)
                                is Double -> stmt.bindDouble(j + 1, v)
                                else -> stmt.bindString(j + 1, v as String)
                            }
                        }
                        stmt.executeInsert()
                    }
                    stmt?.close()
                }
                purgeRemovedPids(db)
                // Fin du fichier lue et authentifiée (dernier bloc chiffré, contrôle gzip) avant de valider quoi que ce soit.
                if (d.read() != -1) throw BackupCrypto.BadBackup("Sauvegarde illisible")
            }
            prefs
        }
        Prefs(ctx).raw.edit(commit = true) {
            clear()
            prefs.forEach { (k, v) ->
                when (v) {
                    is Boolean -> putBoolean(k, v)
                    is Int -> putInt(k, v)
                    is Long -> putLong(k, v)
                    is String -> putString(k, v)
                }
            }
        }
        repo.afterRestore()
        return Summary(repo.vehicles.value.size, count(repo, "trips"))
    }

    /** Colonnes du boîtier OBD2 d'un véhicule, non reprises d'une sauvegarde en clair. */
    private val ADAPTER_COLS = setOf("adapter_transport", "adapter_address", "adapter_name")

    /** Réglages restaurés, avec leur type : tous ceux de [Prefs], aucun autre. */
    private val PREF_TYPES: Map<String, Class<*>> = mapOf(
        "onboarded" to Boolean::class.javaObjectType, "themeMode" to String::class.java, "palette" to String::class.java,
        "diagFull" to Boolean::class.javaObjectType, "dashMode" to String::class.java, "lastGreeting" to Int::class.javaObjectType,
        "activeVehicle" to Long::class.javaObjectType,
    )

    /** Réglages par véhicule (« fuel_12 »…), avec leur type. Le réveil Bluetooth n'est repris que d'une sauvegarde chiffrée. */
    private val PREF_PREFIXES: Map<String, Class<*>> = mapOf(
        "fuel_" to String::class.java, "supported_" to String::class.java,
        "wakeBt_" to Boolean::class.javaObjectType, "wakeBtDevice_" to String::class.java,
    )
    private val WAKE_PREFIXES = setOf("wakeBt_", "wakeBtDevice_")

    /** true : réglage repris ; null : réglage ignoré (inconnu, retiré, ou réveil d'une sauvegarde en clair) ; false : type inattendu. */
    internal fun prefOk(k: String, v: Any?, trusted: Boolean): Boolean? {
        val exact = PREF_TYPES[k]
        val prefix = PREF_PREFIXES.entries.firstOrNull { (p, _) -> k.startsWith(p) && k.length > p.length && k.length <= p.length + 19 && k.substring(p.length).all { it in '0'..'9' } }
        val type = exact ?: prefix?.value ?: return null
        if (v == null || !type.isInstance(v)) return false
        if (v is String && v.length > MAX_PREF_TEXT) return false
        if (prefix != null && !trusted && prefix.key in WAKE_PREFIXES) return null
        return true
    }

    /** Valeur d'une cellule convertie pour le type déclaré de sa colonne ; type inattendu (octets, texte dans un nombre…) : refusée. */
    internal fun cellFor(type: String, v: Any?): Any? = when {
        v == null -> null
        type.contains("INT") -> v as? Long ?: throw BackupCrypto.BadBackup("Sauvegarde illisible")
        type.contains("REAL") || type.contains("FLOA") || type.contains("DOUB") -> when (v) {
            is Double -> v
            is Long -> v.toDouble()
            else -> throw BackupCrypto.BadBackup("Sauvegarde illisible")
        }
        type.contains("TEXT") || type.contains("CHAR") -> (v as? String)?.takeIf { it.length <= MAX_TEXT } ?: throw BackupCrypto.BadBackup("Sauvegarde illisible")
        else -> throw BackupCrypto.BadBackup("Sauvegarde illisible")
    }

    private fun count(repo: Repo, table: String) = repo.sql.rawQuery("SELECT COUNT(*) FROM $table", null).use { it.moveToFirst(); it.getInt(0) }

    private fun cell(c: Cursor, i: Int): Any? = when (c.getType(i)) {
        Cursor.FIELD_TYPE_NULL -> null
        Cursor.FIELD_TYPE_INTEGER -> c.getLong(i)
        Cursor.FIELD_TYPE_FLOAT -> c.getDouble(i)
        Cursor.FIELD_TYPE_BLOB -> c.getBlob(i)
        else -> c.getString(i)
    }

    // Valeurs typées : 0 nul, 1 entier long, 2 réel, 3 texte, 4 octets, 5 booléen, 6 entier, 7 flottant, 8 ensemble de textes.
    private fun writeValue(d: DataOutputStream, v: Any?) {
        when (v) {
            null -> d.writeByte(0)
            is Long -> { d.writeByte(1); d.writeLong(v) }
            is Double -> { d.writeByte(2); d.writeDouble(v) }
            is String -> { d.writeByte(3); bytes(d, v.toByteArray(Charsets.UTF_8)) }
            is ByteArray -> { d.writeByte(4); bytes(d, v) }
            is Boolean -> { d.writeByte(5); d.writeBoolean(v) }
            is Int -> { d.writeByte(6); d.writeInt(v) }
            is Float -> { d.writeByte(7); d.writeFloat(v) }
            is Set<*> -> { d.writeByte(8); d.writeInt(v.size); v.forEach { bytes(d, it.toString().toByteArray(Charsets.UTF_8)) } }
            else -> { d.writeByte(3); bytes(d, v.toString().toByteArray(Charsets.UTF_8)) }
        }
    }

    /**
     * Limites de lecture : une sauvegarde peut venir de n'importe où (en clair, ou chiffrée avec la clé de l'utilisateur).
     * Sans elles, un petit fichier compressé fabriqué exprès ferait allouer des centaines de Mo, ou remplirait le stockage.
     * Une vraie sauvegarde n'a que de petites valeurs (textes, nombres) et se compresse au plus d'une dizaine de fois : le contenu
     * décompressé est limité à [MAX_RATIO] fois le fichier, plus [MAX_FREE] ; des années de trajets restent bien en dessous.
     */
    private const val MAX_VALUE = 64 * 1024
    private const val MAX_TEXT = 64 * 1024
    private const val MAX_PREF_TEXT = 4 * 1024
    private const val MAX_PREFS = 5_000
    private const val MAX_SET = 1_000
    private const val MAX_RATIO = 40L
    private const val MAX_FREE = 32L * 1024 * 1024
    private const val MAX_CONTENT = 2L * 1024 * 1024 * 1024

    /** Nombre d'éléments annoncé par le fichier, refusé s'il est négatif ou dépasse [max]. */
    private fun count(d: DataInputStream, max: Int): Int =
        d.readInt().also { if (it < 0 || it > max) throw BackupCrypto.BadBackup("Sauvegarde illisible") }

    /** Compte les octets lus (contenu compressé). */
    private class Counted(input: InputStream) : java.io.FilterInputStream(input) {
        var n = 0L
            private set
        override fun read(): Int = super.read().also { if (it >= 0) n++ }
        override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) n += it }
    }

    /** Contenu décompressé limité à [MAX_RATIO] fois les octets compressés lus ([packed]) plus [MAX_FREE], et à [MAX_CONTENT]. */
    private class Limited(input: InputStream, private val packed: Counted) : java.io.FilterInputStream(input) {
        private var n = 0L
        private fun add(k: Int): Int {
            if (k > 0) {
                n += k
                if (n > MAX_CONTENT || n > packed.n * MAX_RATIO + MAX_FREE) throw BackupCrypto.BadBackup("Sauvegarde anormalement volumineuse : restauration refusée")
            }
            return k
        }
        override fun read(): Int = super.read().also { if (it >= 0) add(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = add(super.read(b, off, len))
    }

    private fun bytes(d: DataOutputStream, b: ByteArray) { d.writeInt(b.size); d.write(b) }

    private fun readBytes(d: DataInputStream): ByteArray {
        val n = d.readInt()
        if (n < 0 || n > MAX_VALUE) throw BackupCrypto.BadBackup("Sauvegarde illisible")
        return ByteArray(n).also { d.readFully(it) }
    }

    private fun readValue(d: DataInputStream): Any? = when (d.readByte().toInt()) {
        0 -> null
        1 -> d.readLong()
        2 -> d.readDouble()
        3 -> String(readBytes(d), Charsets.UTF_8)
        4 -> readBytes(d)
        5 -> d.readBoolean()
        6 -> d.readInt()
        7 -> d.readFloat()
        8 -> (0 until count(d, MAX_SET)).map { String(readBytes(d), Charsets.UTF_8) }.toSet()
        else -> throw BackupCrypto.BadBackup("Sauvegarde illisible")
    }
}
