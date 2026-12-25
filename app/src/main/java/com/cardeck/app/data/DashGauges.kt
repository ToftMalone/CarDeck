package com.cardeck.app.data

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.LocalGasStation
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.ui.graphics.vector.ImageVector

/** Une donnée affichée par le tableau de bord. */
data class Gauge(val def: PidDef, val value: Double?, val note: String?)

/** Tableaux de bord Standard et Sport : données lues et valeurs calculées. */
object DashGauges {
    /** Données lues pour le tableau de bord Standard (identifiants des PIDs standard). */
    val STANDARD_IDS = listOf("std0D", "std0C", "std05", "std5C", "std2F", "std10", "std5E")

    const val MISSING = "Non fourni par le véhicule"
    const val PROVISIONAL = "Calibration provisoire"

    /** Diesel à faible charge : la sonde ne mesure plus un mélange aussi pauvre. */
    const val TOO_LOW = "Trop faible pour être mesurée"

    private const val BARO_DEFAULT_KPA = 101.3

    private fun pseudo(id: String, label: String, unit: String, icon: ImageVector, decimals: Int, min: Double, max: Double) =
        PidDef(id, label, unit, icon, "", decimals = decimals, min = min, max = max) { 0.0 }

    val MAP_BAR = pseudo("dash_map", "Pression collecteur (MAP)", "bar", Icons.Rounded.Air, 2, 0.0, 2.5)
    val BOOST_BAR = pseudo("dash_boost", "Pression de suralimentation", "bar", Icons.Rounded.Speed, 2, -1.0, 1.5)
    val CONSO_100 = pseudo("dash_conso", "Consommation", "L/100 km", Icons.Rounded.LocalGasStation, 1, 0.0, 20.0)
    val CONSO_H = pseudo("dash_conso_h", "Consommation", "L/h", Icons.Rounded.LocalGasStation, 1, 0.0, 5.0)

    /**
     * Jauges du tableau de bord à partir des dernières valeurs lues.
     * [sup] : PIDs déclarés par le véhicule (null = pas encore connus, aucune donnée n'est marquée absente).
     * [provided] : données lues autrement par le modèle (bloc constructeur…), sous l'identifiant du PID standard.
     * [provisional] : parmi elles, celles dont l'échelle n'est pas encore vérifiée (signalé sous la valeur).
     * [fuel] : carburant du véhicule, pour déduire la consommation du débit d'air comme dans les trajets (voir [TripFuel]).
     */
    fun gauges(
        sport: Boolean, values: Map<String, Double>, sup: Set<Int>?, provided: Set<String> = emptySet(), provisional: Set<String> = emptySet(),
        fuel: FuelType = FuelType.SP95,
    ): List<Gauge> {
        fun std(id: String) = StdPids.all.first { it.id == id }
        fun has(id: String) = sup == null || id in provided || StdPids.pidNumber(std(id)) in sup
        fun gauge(id: String) = Gauge(std(id), values[id], if (has(id)) null else MISSING)
        val list = if (!sport) {
            // Consommation : débit de carburant (PID 5E) ou calcul à partir du débit d'air (MAF), avec λ mesuré pour un diesel.
            val speed = values["std0D"]
            val lambda = TripFuel.LAMBDA.firstNotNullOfOrNull { values[it] }
            // SP95-E10 : compté comme du SP95 pur, comme depuis toujours sur ce tableau (écart de 3 à 4 % avec les trajets).
            val f = if (fuel == FuelType.E10) FuelType.SP95 else fuel
            val lph = values["std5E"] ?: values["std10"]?.let { TripFuel.fromAir(it, f, lambda) }?.times(3600)
            val tooLow = values["std5E"] == null && f == FuelType.Gazole && lambda != null && lambda >= TripFuel.MAX_LAMBDA
            val known = has("std5E") || (has("std10") && (f != FuelType.Gazole || TripFuel.LAMBDA.any { has(it) }))
            val conso = when {
                lph == null || tooLow -> Gauge(CONSO_100, null, if (!known) MISSING else TOO_LOW.takeIf { tooLow })
                speed != null && speed >= 5 -> Gauge(CONSO_100, lph / speed * 100, PROVISIONAL.takeIf { "std5E" in provisional })
                else -> Gauge(CONSO_H, lph, if ("std5E" in provisional) "À l'arrêt · calibration provisoire" else "À l'arrêt")
            }
            STANDARD_IDS.take(5).map { gauge(it) } + conso
        } else {
            val map = values["std0B"]
            val baro = values["std33"] ?: BARO_DEFAULT_KPA
            listOf(
                gauge("std0F"),
                Gauge(MAP_BAR, map?.let { it / 100 }, if (has("std0B")) "Absolue" else MISSING),
                Gauge(BOOST_BAR, map?.let { (it - baro) / 100 }, if (has("std0B")) "Relative (MAP − pression atmosphérique)" else MISSING),
                gauge("std0E"),
            )
        }
        return list.map { if (it.value?.isNaN() == true) it.copy(value = null) else it }
    }
}
