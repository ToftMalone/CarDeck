package com.cardeck.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Version du schéma de la base (sauvegardes comprises). */
const val DB_VERSION = 9

/** Efface les mesures de données que CarDeck ne lit plus (celles absentes des catalogues actuels). */
fun purgeRemovedPids(db: SQLiteDatabase) {
    val known = (StdPids.ids + DEDICATED.flatMap { t -> t.pids.map { it.id } }).toTypedArray()
    db.delete("trip_samples", "pid NOT IN (${known.joinToString(",") { "?" }})", known)
}

private class DbHelper(ctx: Context) : SQLiteOpenHelper(ctx, "cardeck.db", null, DB_VERSION) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE vehicles(id INTEGER PRIMARY KEY AUTOINCREMENT, template TEXT NOT NULL, nickname TEXT NOT NULL,
               plate TEXT NOT NULL, year TEXT NOT NULL, vin TEXT, adapter_transport TEXT, adapter_address TEXT, adapter_name TEXT, created INTEGER NOT NULL)""",
        )
        db.execSQL(
            """CREATE TABLE trips(id INTEGER PRIMARY KEY AUTOINCREMENT, vehicle_id INTEGER NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE,
               start INTEGER NOT NULL, end_t INTEGER, distance_km REAL NOT NULL DEFAULT 0, avg_kmh REAL NOT NULL DEFAULT 0, max_kmh REAL NOT NULL DEFAULT 0,
               from_label TEXT NOT NULL DEFAULT '', to_label TEXT NOT NULL DEFAULT '')""",
        )
        db.execSQL("CREATE TABLE trip_points(trip_id INTEGER NOT NULL REFERENCES trips(id) ON DELETE CASCADE, t INTEGER NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, speed REAL NOT NULL)")
        db.execSQL("CREATE INDEX trip_points_trip ON trip_points(trip_id)")
        db.execSQL(
            """CREATE TABLE scans(id INTEGER PRIMARY KEY AUTOINCREMENT, vehicle_id INTEGER NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE,
               t INTEGER NOT NULL, ecus INTEGER NOT NULL, ff_code TEXT, ff_values TEXT)""",
        )
        createCodingTables(db)
        addCodingVin(db)
        createSampleTables(db)
        addFuelColumns(db)
        addWheelspins(db)
        createPerfTable(db)
        db.execSQL("CREATE TABLE scan_codes(scan_id INTEGER NOT NULL REFERENCES scans(id) ON DELETE CASCADE, code TEXT NOT NULL, status TEXT NOT NULL, ecu TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createCodingTables(db)
        if (oldVersion < 3) createSampleTables(db)
        if (oldVersion < 4) addFuelColumns(db)
        if (oldVersion < 6) purgeRemovedPids(db)
        if (oldVersion < 7) addCodingVin(db)
        if (oldVersion < 8) addWheelspins(db)
        if (oldVersion < 9) createPerfTable(db)
    }

    /** Chronos de la page Performances (0 à 100, 80 à 120, 400 m). */
    private fun createPerfTable(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE perf_runs(id INTEGER PRIMARY KEY AUTOINCREMENT, vehicle_id INTEGER NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE,
               kind TEXT NOT NULL, t INTEGER NOT NULL, time_ms INTEGER NOT NULL, trap_kmh REAL, hz REAL NOT NULL DEFAULT 0,
               dist_m REAL, ambient_c REAL, intake_c REAL, baro_kpa REAL, fuel TEXT)""",
        )
        db.execSQL("CREATE INDEX perf_runs_vehicle ON perf_runs(vehicle_id)")
    }

    /** Ancien compteur de patinages des roues (fonction retirée) : colonne gardée pour les bases existantes, plus utilisée. */
    private fun addWheelspins(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE trips ADD COLUMN wheelspins INTEGER NOT NULL DEFAULT 0")
    }

    /** VIN de la voiture sur laquelle le codage d'origine a été lu (restauration refusée sur une autre voiture). */
    private fun addCodingVin(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE coding_backups ADD COLUMN vin TEXT")
    }

    /** Carburant et prix au litre retenus pour le coût du trajet. */
    private fun addFuelColumns(db: SQLiteDatabase) {
        db.execSQL("ALTER TABLE trips ADD COLUMN fuel_type TEXT")
        db.execSQL("ALTER TABLE trips ADD COLUMN fuel_price REAL")
        db.execSQL("ALTER TABLE trips ADD COLUMN fuel_price_info TEXT")
    }

    private fun createSampleTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE trip_samples(trip_id INTEGER NOT NULL REFERENCES trips(id) ON DELETE CASCADE, t INTEGER NOT NULL, pid TEXT NOT NULL, value REAL NOT NULL)")
        db.execSQL("CREATE INDEX trip_samples_trip ON trip_samples(trip_id)")
    }

    private fun createCodingTables(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE coding_backups(vehicle_id INTEGER NOT NULL REFERENCES vehicles(id) ON DELETE CASCADE, tx TEXT NOT NULL, rx TEXT,
               did INTEGER NOT NULL, module TEXT NOT NULL, data TEXT NOT NULL, t INTEGER NOT NULL, PRIMARY KEY(vehicle_id, tx, did))""",
        )
    }
}

/** Accès aux données locales. Toutes les données sont rattachées à un profil de véhicule. */
class Repo(ctx: Context) {
    private val db = DbHelper(ctx).writableDatabase
    private val prefs = Prefs(ctx)

    init {
        prefs.purgeObsolete()
        // Ancienne voiture virtuelle (simulateur supprimé) : profil et données effacés.
        db.delete("vehicles", "template=?", arrayOf("cardeck-simulateur"))
    }

    private val _vehicles = MutableStateFlow(loadVehicles())
    val vehicles: StateFlow<List<VehicleProfile>> = _vehicles

    private val _activeId = MutableStateFlow(prefs.activeVehicleId)
    val activeId: StateFlow<Long> = _activeId

    /** Incrémenté à chaque modification des trajets / scans (pour rafraîchir l'interface). */
    val changes = MutableStateFlow(0L)

    val active: VehicleProfile?
        get() = _vehicles.value.find { it.id == _activeId.value } ?: _vehicles.value.firstOrNull()

    private fun bump() { changes.value = changes.value + 1 }

    /** Accès direct à la base, pour la sauvegarde et la restauration. */
    internal val sql: SQLiteDatabase get() = db

    /** Après une restauration : profils, véhicule actif et écrans rechargés. */
    fun afterRestore() {
        prefs.purgeObsolete()
        reloadVehicles()
        _activeId.value = prefs.activeVehicleId
        bump()
    }

    // ---- Véhicules ----

    private fun loadVehicles(): List<VehicleProfile> = db.rawQuery("SELECT * FROM vehicles ORDER BY created", null).use { c ->
        buildList {
            while (c.moveToNext()) {
                val tr = c.str("adapter_transport")
                // Type de boîtier inconnu (ancien boîtier simulé…) : aucun boîtier associé.
                val adapter = tr?.let { runCatching { Transport.valueOf(it) }.getOrNull() }?.let { t -> AdapterConfig(t, c.str("adapter_address") ?: "", c.str("adapter_name") ?: "") }
                add(VehicleProfile(c.long("id"), c.str("template")!!, c.str("nickname")!!, c.str("plate")!!, c.str("year")!!, c.str("vin"), adapter))
            }
        }
    }

    private fun reloadVehicles() { _vehicles.value = loadVehicles() }

    fun addVehicle(templateId: String, nickname: String, plate: String, year: String): Long {
        val id = db.insertOrThrow("vehicles", null, ContentValues().apply {
            put("template", templateId); put("nickname", nickname); put("plate", plate); put("year", year); put("created", System.currentTimeMillis())
        })
        reloadVehicles()
        return id
    }

    fun setAdapter(vehicleId: Long, adapter: AdapterConfig, vin: String?) {
        db.update("vehicles", ContentValues().apply {
            put("adapter_transport", adapter.transport.name); put("adapter_address", adapter.address); put("adapter_name", adapter.name)
            if (vin != null) put("vin", vin)
        }, "id=?", arrayOf(vehicleId.toString()))
        reloadVehicles()
    }

    /** Nom du profil, immatriculation et année d'un véhicule. */
    fun updateVehicle(id: Long, nickname: String, plate: String, year: String) {
        db.update("vehicles", ContentValues().apply { put("nickname", nickname); put("plate", plate); put("year", year) }, "id=?", arrayOf(id.toString()))
        reloadVehicles()
    }

    /** Modèle (profil du catalogue) d'un véhicule ; ses trajets, diagnostics et son boîtier restent. */
    fun setTemplate(id: Long, templateId: String) {
        db.update("vehicles", ContentValues().apply { put("template", templateId) }, "id=?", arrayOf(id.toString()))
        reloadVehicles()
        bump()
    }

    /** Plus aucun boîtier associé au véhicule. */
    fun clearAdapter(id: Long) {
        db.update("vehicles", ContentValues().apply {
            putNull("adapter_transport"); putNull("adapter_address"); putNull("adapter_name")
        }, "id=?", arrayOf(id.toString()))
        reloadVehicles()
    }

    // ---- Performances ----

    fun addPerfRun(
        vehicleId: Long, kind: PerfKind, at: Long, timeMs: Long, trapKmh: Double?, hz: Double,
        distanceM: Double? = null, conditions: PerfConditions = PerfConditions(),
    ): Long {
        val id = db.insertOrThrow("perf_runs", null, ContentValues().apply {
            put("vehicle_id", vehicleId); put("kind", kind.name); put("t", at); put("time_ms", timeMs); put("trap_kmh", trapKmh); put("hz", hz)
            put("dist_m", distanceM); put("ambient_c", conditions.ambientC); put("intake_c", conditions.intakeC)
            put("baro_kpa", conditions.baroKpa); put("fuel", conditions.fuel?.name)
        })
        bump()
        return id
    }

    /** Chronos d'un véhicule, les plus récents d'abord (épreuves inconnues ignorées). */
    fun perfRuns(vehicleId: Long): List<PerfRun> =
        db.rawQuery("SELECT * FROM perf_runs WHERE vehicle_id=? ORDER BY t DESC", arrayOf(vehicleId.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    val kind = PerfKind.of(c.str("kind")) ?: continue
                    fun opt(n: String) = c.getColumnIndexOrThrow(n).let { if (c.isNull(it)) null else c.getDouble(it) }
                    add(
                        PerfRun(
                            c.long("id"), c.long("vehicle_id"), kind, c.long("t"), c.long("time_ms"), opt("trap_kmh"), c.dbl("hz"), opt("dist_m"),
                            PerfConditions(opt("ambient_c"), opt("intake_c"), opt("baro_kpa"), FuelType.of(c.str("fuel"))),
                        ),
                    )
                }
            }
        }

    fun deletePerfRun(id: Long) {
        db.delete("perf_runs", "id=?", arrayOf(id.toString()))
        bump()
    }

    fun deleteVehicle(id: Long) {
        db.delete("vehicles", "id=?", arrayOf(id.toString()))
        reloadVehicles()
        if (_activeId.value == id) _vehicles.value.firstOrNull()?.let { select(it.id) }
        bump()
    }

    fun select(id: Long) {
        prefs.activeVehicleId = id
        _activeId.value = id
    }

    // ---- Trajets ----

    fun startTrip(vehicleId: Long, start: Long): Long =
        db.insertOrThrow("trips", null, ContentValues().apply { put("vehicle_id", vehicleId); put("start", start) })

    fun addPoints(tripId: Long, pts: List<TripPoint>) {
        db.beginTransaction()
        try {
            pts.forEach { p ->
                db.insert("trip_points", null, ContentValues().apply { put("trip_id", tripId); put("t", p.t); put("lat", p.lat); put("lon", p.lon); put("speed", p.speedKmh) })
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Enregistre en une seule écriture les valeurs moteur lues à plusieurs instants : (instant, valeurs). */
    fun addSamples(tripId: Long, rows: List<Pair<Long, List<Pair<String, Double>>>>) {
        if (rows.none { it.second.isNotEmpty() }) return
        db.beginTransaction()
        try {
            db.compileStatement("INSERT INTO trip_samples(trip_id, t, pid, value) VALUES (?, ?, ?, ?)").use { insert ->
                for ((t, values) in rows) for ((pid, v) in values) {
                    insert.bindLong(1, tripId); insert.bindLong(2, t); insert.bindString(3, pid); insert.bindDouble(4, v)
                    insert.executeInsert()
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Débits utiles au calcul de la consommation (carburant PID 5E, air PID 10) : bien plus léger que [samples]. */
    fun fuelSamples(tripId: Long): Map<String, List<Sample>> =
        db.rawQuery("SELECT pid, t, value FROM trip_samples WHERE trip_id=? AND pid IN ('std5E', 'std10') ORDER BY t", arrayOf(tripId.toString())).use { c ->
            val out = LinkedHashMap<String, MutableList<Sample>>()
            while (c.moveToNext()) out.getOrPut(c.getString(0)) { mutableListOf() }.add(Sample(c.getLong(1), c.getDouble(2)))
            out
        }

    /** Historique des données moteur d'un trajet, par donnée, trié dans le temps. */
    fun samples(tripId: Long): Map<String, List<Sample>> =
        db.rawQuery("SELECT pid, t, value FROM trip_samples WHERE trip_id=? ORDER BY t", arrayOf(tripId.toString())).use { c ->
            val out = LinkedHashMap<String, MutableList<Sample>>()
            while (c.moveToNext()) out.getOrPut(c.getString(0)) { mutableListOf() }.add(Sample(c.getLong(1), c.getDouble(2)))
            out
        }

    fun finishTrip(id: Long, end: Long, distanceKm: Double, avgKmh: Double, maxKmh: Double, from: String, to: String) {
        db.update("trips", ContentValues().apply {
            put("end_t", end); put("distance_km", distanceKm); put("avg_kmh", avgKmh); put("max_kmh", maxKmh); put("from_label", from); put("to_label", to)
        }, "id=?", arrayOf(id.toString()))
        bump()
    }

    fun deleteTrip(id: Long) {
        db.delete("trips", "id=?", arrayOf(id.toString()))
        bump()
    }

    /** Supprime plusieurs trajets (tracé et données compris) en une seule opération. */
    fun deleteTrips(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        db.beginTransaction()
        try {
            ids.forEach { db.delete("trips", "id=?", arrayOf(it.toString())) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
    }

    /**
     * Fusionne des trajets terminés d'un même véhicule en un seul (voir [TripMerge]) : tracé et données sont repris, mis bout à bout,
     * et les trajets d'origine disparaissent. Tout ou rien. Renvoie le nouveau trajet, ou null si la fusion est impossible.
     */
    fun mergeTrips(ids: Collection<Long>): Trip? {
        val plan = TripMerge.plan(ids.mapNotNull { trip(it) }.takeIf { it.size == ids.size }.orEmpty()) ?: return null
        val m = plan.merged
        var newId = 0L
        db.beginTransaction()
        try {
            newId = db.insertOrThrow("trips", null, ContentValues().apply {
                put("vehicle_id", m.vehicleId); put("start", m.start); put("end_t", m.end)
                put("distance_km", m.distanceKm); put("avg_kmh", m.avgKmh); put("max_kmh", m.maxKmh)
                put("from_label", m.from); put("to_label", m.to)
                put("fuel_type", m.fuelType?.name); put("fuel_price", m.fuelPrice); put("fuel_price_info", m.fuelPriceInfo)
            })
            plan.sources.forEachIndexed { i, t ->
                val args = arrayOf<Any>(newId, plan.shifts[i], t.id)
                db.execSQL("UPDATE trip_points SET trip_id=?, t=t+? WHERE trip_id=?", args)
                db.execSQL("UPDATE trip_samples SET trip_id=?, t=t+? WHERE trip_id=?", args)
            }
            plan.sources.forEach { db.delete("trips", "id=?", arrayOf(it.id.toString())) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        bump()
        return m.copy(id = newId)
    }

    fun points(tripId: Long): List<TripPoint> = db.rawQuery("SELECT * FROM trip_points WHERE trip_id=? ORDER BY t", arrayOf(tripId.toString())).use { c ->
        buildList { while (c.moveToNext()) add(TripPoint(c.long("t"), c.dbl("lat"), c.dbl("lon"), c.dbl("speed"))) }
    }

    private fun tripFrom(c: Cursor) = Trip(
        c.long("id"), c.long("vehicle_id"), c.long("start"), c.long("end_t"), c.dbl("distance_km"), c.dbl("avg_kmh"), c.dbl("max_kmh"),
        c.str("from_label") ?: "", c.str("to_label") ?: "",
        FuelType.of(c.str("fuel_type")), c.getColumnIndexOrThrow("fuel_price").let { if (c.isNull(it)) null else c.getDouble(it) }, c.str("fuel_price_info"),
    )

    /** Carburant du véhicule : choisi par l'utilisateur, sinon celui conseillé par le modèle. */
    fun fuelFor(vehicleId: Long): FuelType =
        prefs.fuel(vehicleId) ?: _vehicles.value.find { it.id == vehicleId }?.template?.defaultFuel ?: FuelType.E10

    fun setFuel(vehicleId: Long, f: FuelType) = prefs.setFuel(vehicleId, f)

    fun supportedPids(vehicleId: Long): Set<Int>? = prefs.supported(vehicleId)

    fun setSupportedPids(vehicleId: Long, pids: Set<Int>) = prefs.setSupported(vehicleId, pids)

    fun wake(vehicleId: Long): WakeConfig = prefs.wake(vehicleId)

    fun setWake(vehicleId: Long, w: WakeConfig) {
        prefs.setWake(vehicleId, w)
        bump()
    }

    /** Prix du carburant retenu pour un trajet. */
    fun setTripFuel(id: Long, fuel: FuelType, price: FuelPrice) {
        db.update("trips", ContentValues().apply {
            put("fuel_type", fuel.name); put("fuel_price", price.perLiter); put("fuel_price_info", price.source)
        }, "id=?", arrayOf(id.toString()))
        bump()
    }

    /** Trajets terminés du véhicule, du plus récent au plus ancien. */
    fun trips(vehicleId: Long): List<Trip> =
        db.rawQuery("SELECT * FROM trips WHERE vehicle_id=? AND end_t IS NOT NULL ORDER BY start DESC", arrayOf(vehicleId.toString())).use { c ->
            buildList { while (c.moveToNext()) add(tripFrom(c)) }
        }

    fun trip(id: Long): Trip? = db.rawQuery("SELECT * FROM trips WHERE id=? AND end_t IS NOT NULL", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) tripFrom(c) else null
    }

    /** Clôture les trajets restés ouverts (service arrêté brutalement). */
    fun recoverUnfinished() {
        val open = db.rawQuery("SELECT id, start FROM trips WHERE end_t IS NULL", null).use { c ->
            buildList { while (c.moveToNext()) add(c.long("id") to c.long("start")) }
        }
        open.forEach { (id, start) ->
            val pts = points(id)
            val dist = pathKm(pts)
            if (pts.size < 2 || dist < 0.2) { deleteTrip(id); return@forEach }
            val end = pts.last().t
            val hours = (end - start) / 3_600_000.0
            finishTrip(id, end, dist, if (hours > 0) dist / hours else 0.0, pts.maxOf { it.speedKmh }, "Position inconnue", "Position inconnue")
        }
    }

    // ---- Codage ----

    /** Enregistre le codage d'origine d'un bloc, uniquement s'il n'a pas déjà été sauvegardé. */
    fun saveCodingBackupIfAbsent(b: CodingBackup) {
        db.insertWithOnConflict("coding_backups", null, ContentValues().apply {
            put("vehicle_id", b.vehicleId); put("tx", b.txHeader.uppercase()); put("rx", b.rxHeader); put("did", b.did)
            put("module", b.module); put("data", b.data.toHex()); put("t", b.t); put("vin", b.vin)
        }, SQLiteDatabase.CONFLICT_IGNORE)
        bump()
    }

    fun codingBackups(vehicleId: Long): List<CodingBackup> =
        db.rawQuery("SELECT * FROM coding_backups WHERE vehicle_id=? ORDER BY t", arrayOf(vehicleId.toString())).use { c ->
            buildList {
                while (c.moveToNext()) add(CodingBackup(vehicleId, c.str("tx")!!, c.str("rx"), c.getInt(c.getColumnIndexOrThrow("did")), c.str("module")!!, hexToInts(c.str("data")!!), c.long("t"), c.str("vin")))
            }
        }

    fun deleteCodingBackups(vehicleId: Long) {
        db.delete("coding_backups", "vehicle_id=?", arrayOf(vehicleId.toString()))
        bump()
    }

    // ---- Diagnostics ----

    fun saveScan(vehicleId: Long, t: Long, ecus: Int, codes: List<FoundCode>, ffCode: String?, ff: List<String>?): Long {
        db.beginTransaction()
        try {
            val id = db.insertOrThrow("scans", null, ContentValues().apply {
                put("vehicle_id", vehicleId); put("t", t); put("ecus", ecus); put("ff_code", ffCode); put("ff_values", ff?.joinToString("|"))
            })
            codes.forEach { fc ->
                db.insert("scan_codes", null, ContentValues().apply { put("scan_id", id); put("code", fc.code); put("status", fc.status.name); put("ecu", fc.ecu) })
            }
            db.setTransactionSuccessful()
            return id
        } finally {
            db.endTransaction()
            bump()
        }
    }

    fun lastScan(vehicleId: Long): DtcScan? = db.rawQuery("SELECT * FROM scans WHERE vehicle_id=? ORDER BY t DESC LIMIT 1", arrayOf(vehicleId.toString())).use { c ->
        if (!c.moveToFirst()) return null
        val id = c.long("id")
        val codes = db.rawQuery("SELECT * FROM scan_codes WHERE scan_id=?", arrayOf(id.toString())).use { k ->
            buildList {
                while (k.moveToNext()) {
                    // Statut inconnu (sauvegarde abîmée, fabriquée ou d'une autre version) : code ignoré, jamais de plantage.
                    val status = DtcStatus.of(k.str("status")) ?: continue
                    add(FoundCode(k.str("code") ?: continue, status, k.str("ecu").orEmpty()))
                }
            }
        }
        DtcScan(id, vehicleId, c.long("t"), c.getInt(c.getColumnIndexOrThrow("ecus")), codes, c.str("ff_code"), c.str("ff_values")?.split("|"))
    }
}

private fun Cursor.str(n: String): String? = getColumnIndexOrThrow(n).let { if (isNull(it)) null else getString(it) }
private fun Cursor.long(n: String): Long = getLong(getColumnIndexOrThrow(n))
private fun Cursor.dbl(n: String): Double = getDouble(getColumnIndexOrThrow(n))

/** Distance (km) entre deux points GPS. */
fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
    val r = 6371.0
    val dLat = Math.toRadians(lat2 - lat1)
    val dLon = Math.toRadians(lon2 - lon1)
    val a = sin(dLat / 2).pow(2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
    return 2 * r * asin(sqrt(a))
}

fun pathKm(pts: List<TripPoint>): Double = pts.zipWithNext { a, b -> haversineKm(a.lat, a.lon, b.lat, b.lon) }.sum()

