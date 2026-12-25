package com.cardeck.app.data

import android.content.Context
import androidx.core.content.edit
import com.cardeck.app.ui.Palette
import com.cardeck.app.ui.ThemeMode

/** Préférences locales (SharedPreferences). */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("cardeck", Context.MODE_PRIVATE)

    /** Toutes les préférences, pour la sauvegarde et la restauration. */
    internal val raw get() = sp

    var onboarded: Boolean
        get() = safe(false) { sp.getBoolean("onboarded", false) }
        set(v) = sp.edit { putBoolean("onboarded", v) }

    var themeMode: ThemeMode
        get() = runCatching { ThemeMode.valueOf(sp.getString("themeMode", null)!!) }.getOrDefault(ThemeMode.System)
        set(v) = sp.edit { putString("themeMode", v.name) }

    var palette: Palette
        get() = runCatching { Palette.valueOf(sp.getString("palette", null)!!) }.getOrDefault(Palette.Dynamique)
        set(v) = sp.edit { putString("palette", v.name) }

    /** Niveau du diagnostic : complet (tous les calculateurs) ou simple (codes OBD classiques). */
    var diagFull: Boolean
        get() = safe(true) { sp.getBoolean("diagFull", true) }
        set(v) = sp.edit { putBoolean("diagFull", v) }

    /** Tableau de bord affiché : « standard » ou « sport ». */
    var dashMode: String
        get() = safe("standard") { sp.getString("dashMode", "standard") ?: "standard" }
        set(v) = sp.edit { putString("dashMode", v) }

    /** Index du dernier message d'accueil affiché (pour ne pas répéter le même). */
    var lastGreeting: Int
        get() = safe(-1) { sp.getInt("lastGreeting", -1) }
        set(v) = sp.edit { putInt("lastGreeting", v) }

    /** Carburant utilisé par un véhicule (coût des trajets), null = celui conseillé par le modèle. */
    fun fuel(vehicleId: Long): FuelType? = safe(null) { FuelType.of(sp.getString("fuel_$vehicleId", null)) }

    fun setFuel(vehicleId: Long, f: FuelType) = sp.edit { putString("fuel_$vehicleId", f.name) }

    /** Efface les anciens réglages qui n'existent plus (au lancement et après une restauration). */
    fun purgeObsolete() {
        val old = sp.all.keys.filter { it == "carSpeedAsked" || it.startsWith("wakeAa_") }
        if (old.isNotEmpty()) sp.edit { old.forEach { remove(it) } }
    }

    /** Réveil d'un véhicule (Bluetooth coché + appareil « adresse|nom »). */
    fun wake(vehicleId: Long): WakeConfig = safe(WakeConfig()) {
        val dev = sp.getString("wakeBtDevice_$vehicleId", null)?.split('|', limit = 2)
        WakeConfig(
            bluetooth = sp.getBoolean("wakeBt_$vehicleId", false),
            btAddress = dev?.getOrNull(0), btName = dev?.getOrNull(1),
        )
    }

    fun setWake(vehicleId: Long, w: WakeConfig) = sp.edit {
        putBoolean("wakeBt_$vehicleId", w.bluetooth)
        putString("wakeBtDevice_$vehicleId", w.btAddress?.let { "$it|${w.btName ?: it}" })
    }

    /** Derniers PIDs déclarés par un véhicule (affichage des données hors connexion), null s'il n'a jamais été interrogé. */
    fun supported(vehicleId: Long): Set<Int>? =
        safe(null) { sp.getString("supported_$vehicleId", null)?.split(',')?.mapNotNull { it.toIntOrNull(16) }?.toSet() }

    fun setSupported(vehicleId: Long, pids: Set<Int>) =
        sp.edit { putString("supported_$vehicleId", pids.sorted().joinToString(",") { "%02X".format(it) }) }

    /** Efface les réglages propres à un véhicule supprimé. */
    fun forget(vehicleId: Long) = sp.edit { listOf("fuel_", "wakeBt_", "wakeBtDevice_", "supported_").forEach { remove(it + vehicleId) } }

    var activeVehicleId: Long
        get() = safe(-1L) { sp.getLong("activeVehicle", -1L) }
        set(v) = sp.edit { putLong("activeVehicle", v) }

    /** Valeur d'un réglage, ou [default] si elle est d'un type inattendu : un réglage abîmé ne fait jamais planter l'application. */
    private inline fun <T> safe(default: T, read: () -> T): T = try { read() } catch (_: ClassCastException) { default }
}
