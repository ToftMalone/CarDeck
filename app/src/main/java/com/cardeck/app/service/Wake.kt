package com.cardeck.app.service

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import androidx.core.content.IntentCompat
import com.cardeck.app.cardeck

/** Réveil de CarDeck (sortie de veille) à la connexion Bluetooth choisie pour un véhicule. */
object Wake {
    /** Sans optimisation de batterie, Android autorise le réveil du suivi depuis l'arrière-plan. */
    fun batteryOk(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

    /** Réveils récents sans trajet, gardés à part des réglages (jamais dans une sauvegarde). */
    private fun store(ctx: Context) = ctx.getSharedPreferences("cardeck_reveil", Context.MODE_PRIVATE)

    /**
     * Attente imposée avant un nouveau réveil, selon le nombre de réveils d'affilée sans trajet : aucune pour les trois
     * premiers (arrêts courts, contact remis), puis 5, 10, 20… minutes, au plus une heure. Une connexion Bluetooth répétée
     * (appareil qui se reconnecte sans cesse, ou adresse usurpée à portée radio) ne relance donc pas le suivi en boucle.
     */
    internal fun quietMs(misses: Int): Long = if (misses < 3) 0L else minOf(60L, 5L shl minOf(misses - 3, 4)) * 60_000L

    /** Un trajet a démarré : les réveils suivants sont de nouveau acceptés aussitôt. */
    fun tripStarted(ctx: Context) = store(ctx).edit().clear().apply()

    /** Un trajet s'enregistre, ou l'utilisateur se sert du boîtier (diagnostic, exploration, appairage…) : ne pas changer de voiture. */
    internal fun busy(ctx: Context) = TripService.recording || ctx.cardeck.obd.run { pairing || users.value.isNotEmpty() }

    /**
     * Sort le véhicule de veille : il devient le véhicule actif et le suivi démarre. Suivi déjà lancé, sans trajet (CarDeck
     * attend encore une autre voiture, ou va s'endormir) : il passe à ce véhicule et son délai de veille repart de zéro.
     */
    fun wake(ctx: Context, vehicleId: Long) {
        if (busy(ctx)) return
        val sp = store(ctx)
        val now = System.currentTimeMillis()
        val misses = sp.getInt("misses", 0)
        if (now - sp.getLong("last", 0L) in 0 until quietMs(misses)) return
        sp.edit().putLong("last", now).putInt("misses", misses + 1).apply()
        ctx.cardeck.repo.select(vehicleId)
        TripService.start(ctx)
    }
}

/** Connexion Bluetooth du téléphone : réveil si c'est l'appareil choisi pour un véhicule. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED || Wake.busy(ctx)) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
        val repo = ctx.cardeck.repo
        repo.vehicles.value.firstOrNull { repo.wake(it.id).let { w -> w.btReady && w.btAddress.equals(device.address, ignoreCase = true) } }
            ?.let { Wake.wake(ctx, it.id) }
    }
}
