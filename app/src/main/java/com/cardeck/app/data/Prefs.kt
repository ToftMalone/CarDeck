package com.cardeck.app.data

import android.content.Context
import com.cardeck.app.ui.Palette
import com.cardeck.app.ui.ThemeMode

/** Préférences locales (SharedPreferences). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("cardeck", Context.MODE_PRIVATE)

    /** Toutes les préférences, pour la sauvegarde et la restauration. */
    internal val raw get() = sp

    var onboarded: Boolean
        get() = sp.getBoolean("onboarded", false)
        set(v) = sp.edit().putBoolean("onboarded", v).apply()

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(sp.getString("themeMode", null)!!) }.getOrDefault(ThemeMode.System)
        set(v) = sp.edit().putString("themeMode", v.name).apply()

    var palette: Palette
        get() = runCatching { Palette.valueOf(sp.getString("palette", null)!!) }.getOrDefault(Palette.Dynamique)
        set(v) = sp.edit().putString("palette", v.name).apply()

    /** Niveau du diagnostic : complet (tous les calculateurs) ou simple (codes OBD classiques). */
    var diagFull: Boolean
        get() = sp.getBoolean("diagFull", true)
        set(v) = sp.edit().putBoolean("diagFull", v).apply()

    /** Tableau de bord affiché : « standard » ou « sport ». */
    var dashMode: String
        get() = sp.getString("dashMode", "standard") ?: "standard"
        set(v) = sp.edit().putString("dashMode", v).apply()

    /** Mesure qui colore le tracé des trajets (clé de [TrackMetric]), « none » = couleur unie. */
    var trackMetric: String
        get() = sp.getString("trackMetric", TrackMetric.Conso.key) ?: TrackMetric.Conso.key
        set(v) = sp.edit().putString("trackMetric", v).apply()

    /** Évènements de conduite affichés sur le tracé des trajets. */
    var trackEvents: Boolean
        get() = sp.getBoolean("trackEvents", true)
        set(v) = sp.edit().putBoolean("trackEvents", v).apply()

    /** Index du dernier message d'accueil affiché (pour ne pas répéter le même). */
    var lastGreeting: Int
        get() = sp.getInt("lastGreeting", -1)
        set(v) = sp.edit().putInt("lastGreeting", v).apply()

    /** Carburant utilisé par un véhicule (coût des trajets), null = celui conseillé par le modèle. */
    fun fuel(vehicleId: Long): FuelType? = FuelType.of(sp.getString("fuel_$vehicleId", null))

    fun setFuel(vehicleId: Long, f: FuelType) = sp.edit().putString("fuel_$vehicleId", f.name).apply()

    /** Efface les anciens réglages qui n'existent plus (au lancement et après une restauration). */
    fun purgeObsolete() {
        val old = sp.all.keys.filter { it == "carSpeedAsked" || it.startsWith("wakeAa_") }
        if (old.isNotEmpty()) sp.edit().also { e -> old.forEach { e.remove(it) } }.apply()
    }

    /** Réveil d'un véhicule (Bluetooth coché + appareil « adresse|nom »). */
    fun wake(vehicleId: Long): WakeConfig {
        val dev = sp.getString("wakeBtDevice_$vehicleId", null)?.split('|', limit = 2)
        return WakeConfig(
            bluetooth = sp.getBoolean("wakeBt_$vehicleId", false),
            btAddress = dev?.getOrNull(0), btName = dev?.getOrNull(1),
        )
    }

    fun setWake(vehicleId: Long, w: WakeConfig) = sp.edit()
        .putBoolean("wakeBt_$vehicleId", w.bluetooth)
        .putString("wakeBtDevice_$vehicleId", w.btAddress?.let { "$it|${w.btName ?: it}" })
        .apply()

    /** Derniers PIDs déclarés par un véhicule (affichage des données hors connexion), null s'il n'a jamais été interrogé. */
    fun supported(vehicleId: Long): Set<Int>? =
        sp.getString("supported_$vehicleId", null)?.split(',')?.mapNotNull { it.toIntOrNull(16) }?.toSet()

    fun setSupported(vehicleId: Long, pids: Set<Int>) =
        sp.edit().putString("supported_$vehicleId", pids.sorted().joinToString(",") { "%02X".format(it) }).apply()

    var activeVehicleId: Long
        get() = sp.getLong("activeVehicle", -1L)
        set(v) = sp.edit().putLong("activeVehicle", v).apply()
}
