package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripFuelTest {
    /** Mesures toutes les [stepMs] pendant [seconds] s, valeur constante. */
    private fun steady(v: Double, seconds: Int, stepMs: Long = 500) = (0..seconds * 1000 / stepMs.toInt()).map { Sample(it * stepMs, v) }

    @Test fun debitAirConstant() {
        // 10 g/s d'air pendant 1 h, SP98 : 10 / 14,7 / 745 × 3600 = 3,287 L.
        val l = TripFuel.liters(mapOf("std10" to steady(10.0, 3600)), FuelType.SP98)!!
        assertEquals(3.287, l, 0.001)
    }

    @Test fun debitCarburantPrioritaire() {
        // PID 5E (6 L/h pendant 30 min) préféré au débit d'air.
        val l = TripFuel.liters(mapOf("std5E" to steady(6.0, 1800), "std10" to steady(50.0, 1800)), FuelType.SP98)!!
        assertEquals(3.0, l, 0.001)
    }

    @Test fun trouComble() {
        // 10 min de mesures, puis 2 min sans liaison, puis 10 min : le trou est compté au débit moyen.
        val a = steady(5.0, 600)
        val b = steady(5.0, 600).map { Sample(it.t + 720_000, it.v) }
        val l = TripFuel.liters(mapOf("std5E" to a + b), FuelType.E10)!!
        assertEquals(5.0 * 1320 / 3600, l, 0.001)
    }

    @Test fun sansDonnees() {
        assertNull(TripFuel.liters(emptyMap(), FuelType.SP98))
        assertNull(TripFuel.liters(mapOf("std10" to listOf(Sample(0, 10.0))), FuelType.SP98))
    }

    @Test fun dieselSansDebitDeCarburant() {
        // 40 g/s d'air pendant 1 h : compté comme une essence, 11,9 L, le double de la réalité. Mieux vaut ne rien donner.
        val air = "std10" to steady(40.0, 3600)
        assertNull(TripFuel.liters(mapOf(air), FuelType.Gazole))
        // Le λ demandé (PID 44) n'est pas une mesure ; une sonde froide (0) non plus.
        assertNull(TripFuel.liters(mapOf(air, "std44" to steady(1.6, 3600)), FuelType.Gazole))
        assertNull(TripFuel.liters(mapOf(air, "std24" to steady(0.0, 3600)), FuelType.Gazole))
        assertEquals("Cette voiture diesel ne donne pas sa consommation", TripFuel.missing(FuelType.Gazole))
        assertEquals("Débit d'air non enregistré", TripFuel.missing(FuelType.E10))
        // Une essence n'a pas besoin de λ, et n'en tient pas compte.
        val sp = TripFuel.liters(mapOf(air), FuelType.SP98)!!
        assertEquals(sp, TripFuel.liters(mapOf(air, "std24" to steady(1.6, 3600)), FuelType.SP98)!!, 0.0)
    }

    @Test fun dieselAvecDebitDeCarburantOuLambda() {
        val air = "std10" to steady(40.0, 3600)
        assertEquals(6.0, TripFuel.liters(mapOf(air, "std5E" to steady(6.0, 3600)), FuelType.Gazole)!!, 0.001)
        // λ = 1,6 lu toutes les 4 s : 40 / 1,6 / 14,5 / 832 × 3600 = 7,46 L.
        assertEquals(7.460, TripFuel.liters(mapOf(air, "std24" to steady(1.6, 3600, 4_000)), FuelType.Gazole)!!, 0.01)
        // λ qui monte de 1 à 1,8 : interpolé entre deux lectures (consommation au milieu : λ = 1,4).
        val ramp = TripFuel.flow(mapOf("std10" to listOf(Sample(0, 14.0), Sample(5_000, 14.0)), "std34" to listOf(Sample(0, 1.0), Sample(10_000, 1.8))), FuelType.Gazole)
        assertEquals(10.0 / 14.5 / 832, ramp[1].perSecond, 1e-9)
    }

    @Test fun dieselLambdaHorsDePortee() {
        // Au ralenti, un diesel dépasse λ = 2, que la sonde ne sait pas écrire : le débit calculé n'est qu'un maximum.
        val high = 1.99997
        fun trip(idle: Int, road: Int) = mapOf(
            "std10" to steady(8.0, idle) + steady(40.0, road).map { Sample(it.t + idle * 1000L + 500, it.v) },
            "std24" to steady(high, idle, 2_000) + steady(1.5, road, 2_000).map { Sample(it.t + idle * 1000L + 500, it.v) },
        )
        // Une minute de ralenti pour une demi-heure de route : négligeable.
        assertEquals(1800 * 40 / 1.5 / 14.5 / 832, TripFuel.liters(trip(60, 1800), FuelType.Gazole)!!, 0.05)
        // Une demi-heure de ralenti pour deux minutes de route : le total serait faux.
        assertNull(TripFuel.liters(trip(1800, 120), FuelType.Gazole))
    }

    @Test fun historiqueLitToutesLesDonneesDuCalcul() {
        assertEquals(listOf("std5E", "std10", "std24", "std34", "std25"), TripFuel.PIDS.take(5))
        assertEquals(18, TripFuel.PIDS.size)
        assertEquals(emptyList<String>(), TripFuel.PIDS.filter { StdPids.byId(it) == null })
    }
}

class DashFuelTest {
    private val sup = setOf(0x0C, 0x0D, 0x05, 0x10)

    /** Consommation du tableau de bord à 100 km/h : le débit en L/h est aussi la consommation aux 100 km. */
    private fun conso(fuel: FuelType, vararg more: Pair<String, Double>, pids: Set<Int> = sup) =
        DashGauges.gauges(false, mapOf("std0D" to 100.0, "std10" to 20.0) + more, pids, fuel = fuel).last()

    @Test fun carburantDuVehicule() {
        // Essence : inchangée, SP95-E10 compris.
        for (f in listOf(FuelType.SP95, FuelType.SP98, FuelType.E10)) assertEquals(20 / 14.7 * 3600 / 745, conso(f).value!!, 1e-9)
        // E85 : même débit que dans le détail du trajet, 42 % de plus qu'une essence pour le même air.
        assertEquals(20 / 9.8 * 3600 / 785, conso(FuelType.E85).value!!, 1e-9)
    }

    @Test fun diesel() {
        val seul = conso(FuelType.Gazole)
        assertNull(seul.value)
        assertEquals(DashGauges.MISSING, seul.note)
        assertEquals(6.2, conso(FuelType.Gazole, "std5E" to 6.2, pids = sup + 0x5E).value!!, 1e-9)
        val lambda = sup + 0x34
        assertEquals(20 / 1.6 / 14.5 * 3600 / 832, conso(FuelType.Gazole, "std34" to 1.6, pids = lambda).value!!, 1e-9)
        // λ pas encore lu : pas de valeur, mais la donnée existe ; λ à fond d'échelle : dit à l'utilisateur.
        assertNull(conso(FuelType.Gazole, pids = lambda).note)
        val bas = conso(FuelType.Gazole, "std34" to 1.99997, pids = lambda)
        assertNull(bas.value)
        assertEquals(DashGauges.TOO_LOW, bas.note)
    }
}

class TripMergeTest {
    private fun trip(id: Long, start: Long, minutes: Int, km: Double, max: Double, from: String, to: String, price: Double? = null, vehicle: Long = 1) =
        Trip(id, vehicle, start, start + minutes * 60_000L, km, km / (minutes / 60.0), max, from, to, if (price != null) FuelType.SP98 else null, price, if (price != null) "station" else null)

    @Test fun fusionBoutABout() {
        val a = trip(1, 1_000_000, 60, 60.0, 130.0, "Reims", "Charleville", price = 2.0)
        val b = trip(2, 1_000_000 + 5 * 3_600_000L, 30, 40.0, 150.0, "Charleville", "Sedan", price = 2.4)
        val p = TripMerge.plan(listOf(b, a))!!
        val m = p.merged
        assertEquals(listOf(a, b), p.sources)
        assertEquals(1_000_000L, m.start)
        assertEquals(90 * 60_000L, m.end - m.start)
        assertEquals(100.0, m.distanceKm, 0.001)
        assertEquals(100.0 / 1.5, m.avgKmh, 0.001)
        assertEquals(150.0, m.maxKmh, 0.001)
        assertEquals("Reims", m.from)
        assertEquals("Sedan", m.to)
        // Prix moyen pondéré par la distance : (2,0 × 60 + 2,4 × 40) / 100.
        assertEquals(2.16, m.fuelPrice!!, 0.0001)
        assertEquals("moyenne des prix des trajets fusionnés", m.fuelPriceInfo)
        // Le second trajet est ramené juste après le premier : plus de pause entre les deux.
        assertEquals(listOf(0L, -(5 * 3_600_000L - 60 * 60_000L)), p.shifts)
    }

    @Test fun refusSiImpossible() {
        val a = trip(1, 0, 10, 5.0, 50.0, "A", "B")
        assertNull(TripMerge.plan(listOf(a)))
        assertNull(TripMerge.plan(listOf(a, trip(2, 100_000_000, 10, 5.0, 50.0, "B", "C", vehicle = 2))))
    }

    @Test fun memePrixGarde() {
        val p = TripMerge.plan(listOf(trip(1, 0, 10, 5.0, 50.0, "A", "B", price = 2.1), trip(2, 10_000_000, 10, 5.0, 60.0, "B", "C", price = 2.1)))!!
        assertEquals("station", p.merged.fuelPriceInfo)
        assertNull(TripMerge.plan(listOf(trip(1, 0, 10, 5.0, 50.0, "A", "B"), trip(2, 10_000_000, 10, 5.0, 60.0, "B", "C")))!!.merged.fuelPrice)
    }
}
