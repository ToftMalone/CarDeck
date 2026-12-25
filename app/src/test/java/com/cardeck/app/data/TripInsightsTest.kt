package com.cardeck.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class TripInsightsTest {
    private val lat0 = 48.85
    private val lon0 = 2.35
    private val mPerDegLat = PI / 180 * 6_371_000.0
    private val mPerDegLon = mPerDegLat * cos(lat0 * PI / 180)
    private val t0 = 1_700_000_000_000L

    /**
     * Trajet simulé, un point par seconde : [speeds] = vitesse (m/s) à chaque seconde, [yaw] = rotation (°/s, positive vers
     * la gauche) pendant la seconde qui suit. Départ vers l'est ; intégration fine entre deux points.
     */
    private fun track(speeds: List<Double>, yaw: List<Double> = speeds.map { 0.0 }): List<TripPoint> {
        var x = 0.0
        var y = 0.0
        var h = 0.0
        val out = ArrayList<TripPoint>()
        for (i in speeds.indices) {
            if (i > 0) {
                val steps = 50
                for (k in 0 until steps) {
                    val f = (k + 0.5) / steps
                    val v = speeds[i - 1] + (speeds[i] - speeds[i - 1]) * f
                    val hh = h + yaw[i - 1] * PI / 180 * f
                    x += v * cos(hh) / steps
                    y += v * sin(hh) / steps
                }
                h += yaw[i - 1] * PI / 180
            }
            out += TripPoint(t0 + i * 1000L, lat0 + y / mPerDegLat, lon0 + x / mPerDegLon, speeds[i] * 3.6)
        }
        return out
    }

    private fun hold(v: Double, s: Int) = List(s) { v }

    private fun ramp(from: Double, rate: Double, s: Int) = List(s) { from + rate * (it + 1) }

    @Test
    fun allureReguliereSansEvenement() {
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(track(hold(15.0, 120))))
    }

    @Test
    fun accelerationForteReperee() {
        val speeds = hold(0.0, 10) + ramp(0.0, 3.5, 5) + hold(17.5, 10)
        val e = DriveEvents.detect(track(speeds)).single()
        assertEquals(DriveEventType.Acceleration, e.type)
        assertEquals(3.5 / 9.80665, e.g, 0.02)
        assertEquals(0.0, e.fromKmh, 1.0)
        assertEquals(63.0, e.toKmh, 1.0)
        assertTrue(e.t in t0 + 10_000..t0 + 15_000)
    }

    @Test
    fun accelerationDouceIgnoree() {
        val speeds = hold(0.0, 10) + ramp(0.0, 1.5, 12) + hold(18.0, 10)
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(track(speeds)))
    }

    @Test
    fun freinageFortRepere() {
        val speeds = hold(22.0, 11) + listOf(17.0, 12.0, 7.0, 2.0, 0.0) + hold(0.0, 10)
        val e = DriveEvents.detect(track(speeds)).single()
        assertEquals(DriveEventType.Freinage, e.type)
        assertEquals(5.0 / 9.80665, e.g, 0.02)
        assertEquals(79.2, e.fromKmh, 1.0)
        assertEquals(0.0, e.toKmh, 1.0)
    }

    @Test
    fun freinageNormalIgnore() {
        val speeds = hold(22.0, 11) + ramp(22.0, -2.0, 11) + hold(0.0, 10)
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(track(speeds)))
    }

    @Test
    fun viragesFortsAGaucheEtADroite() {
        val speeds = hold(12.0, 40)
        val yaw = hold(0.0, 10) + hold(25.0, 4) + hold(0.0, 12) + hold(-25.0, 4) + hold(0.0, 10)
        val ev = DriveEvents.detect(track(speeds, yaw))
        assertEquals(listOf(DriveEventType.VirageGauche, DriveEventType.VirageDroite), ev.map { it.type })
        ev.forEach {
            assertEquals(12.0 * 25 * PI / 180 / 9.80665, it.g, 0.03)
            assertEquals(43.2, it.kmh, 1.0)
        }
    }

    @Test
    fun grandeCourbeIgnoree() {
        // Courbe d'autoroute : 108 km/h, 3 °/s pendant 20 s (1,6 m/s²).
        val yaw = hold(0.0, 10) + hold(3.0, 20) + hold(0.0, 10)
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(track(hold(30.0, 40), yaw)))
    }

    @Test
    fun virageLentIgnore() {
        // Demi-tour au pas : sous 20 km/h, le cap GPS n'est pas fiable.
        val yaw = hold(0.0, 10) + hold(45.0, 4) + hold(0.0, 10)
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(track(hold(4.0, 24), yaw)))
    }

    @Test
    fun pointGpsAberrantIgnore() {
        for (offset in listOf(6.0, 12.0, 30.0)) {
            val pts = track(hold(15.0, 60)).toMutableList()
            pts[30] = pts[30].copy(lat = pts[30].lat + offset / mPerDegLat)
            assertEquals("décalage de $offset m", emptyList<DriveEvent>(), DriveEvents.detect(pts))
        }
    }

    @Test
    fun vitesseGpsAberranteIgnoree() {
        for (bad in listOf(0.0, 40.0)) {
            val pts = track(hold(15.0, 60)).toMutableList()
            pts[30] = pts[30].copy(speedKmh = bad * 3.6)
            assertEquals("vitesse de $bad m/s", emptyList<DriveEvent>(), DriveEvents.detect(pts))
        }
    }

    @Test
    fun rienNEstCalculeAuTraversDUnTrou() {
        // Perte du signal (tunnel) : 20 m/s avant, arrêté après 30 s sans point. Pas de freinage inventé.
        val before = track(hold(20.0, 20))
        val after = track(hold(0.0, 20)).map { it.copy(t = it.t + 50_000, lat = before.last().lat + 0.01) }
        assertEquals(emptyList<DriveEvent>(), DriveEvents.detect(before + after))
    }

    @Test
    fun evenementsProchesFusionnes() {
        // Freinage en deux temps, à peine relâché : un seul évènement, du début à la fin.
        val speeds = hold(30.0, 10) + listOf(25.0, 20.0, 15.0, 15.0, 10.0, 5.0, 0.0) + hold(0.0, 10)
        val e = DriveEvents.detect(track(speeds)).single()
        assertEquals(DriveEventType.Freinage, e.type)
        assertEquals(108.0, e.fromKmh, 1.0)
        assertEquals(0.0, e.toKmh, 1.0)
    }

    // ------------------------------------------------------------ Couleurs du tracé

    @Test
    fun couleursAuxBornesDeLaPlage() {
        val heat = TrackPalettes.HEAT
        assertEquals(heat.first(), TrackColors.color(TrackColors.MIN))
        assertEquals(heat.last(), TrackColors.color(TrackColors.MAX))
        assertEquals(heat.last(), TrackColors.color(40.0))
        assertEquals(heat.first(), TrackColors.color(0.5))
        assertEquals(TrackPalettes.NONE, TrackColors.color(null))
        assertEquals(TrackPalettes.NONE, TrackColors.color(Double.NaN))
        // Milieu de la plage (9 L/100 km) : entre le jaune et l'orange, à mi-chemin.
        val mid = TrackColors.color(9.0)
        for (shift in listOf(16, 8, 0)) {
            val expected = ((heat[1] ushr shift and 0xFF) + (heat[2] ushr shift and 0xFF)) / 2.0
            assertEquals(expected, (mid ushr shift and 0xFF).toDouble(), 1.0)
        }
        assertEquals(0xFF, mid ushr 24)
    }

    @Test
    fun consommationAuxCentKilometres() {
        // 60 km/h, 6 L/h : 10 L/100 km, par le débit de carburant (PID 5E) comme par le débit d'air.
        val pts = track(hold(60 / 3.6, 120))
        val fuel = FuelType.entries.first()
        val direct = mapOf("std5E" to pts.map { Sample(it.t + 300, 6.0) })
        val maf = mapOf("std10" to pts.map { Sample(it.t + 300, 6.0 / 3600 * fuel.density * fuel.afr) })
        for (samples in listOf(direct, maf)) {
            val v = TrackColors.consumption(pts, samples, fuel)
            for (i in 5 until 115) assertEquals(10.0, v[i]!!, 0.2)
        }
    }

    @Test
    fun consommationInconnueALArret() {
        val pts = track(hold(0.0, 60))
        val samples = mapOf("std5E" to pts.map { Sample(it.t, 0.8) })
        assertTrue(TrackColors.consumption(pts, samples, FuelType.entries.first()).all { it == null })
    }

    @Test
    fun consommationInconnueSansMesures() {
        // Mesures perdues au milieu du trajet (plus de la moitié de la fenêtre) : pas de valeur inventée.
        val pts = track(hold(15.0, 120))
        val samples = mapOf("std5E" to pts.filter { it.t < t0 + 30_000 || it.t > t0 + 90_000 }.map { Sample(it.t, 6.0) })
        val v = TrackColors.consumption(pts, samples, FuelType.entries.first())
        assertNull(v[60])
        assertTrue(v[10] != null && v[110] != null)
    }

    @Test
    fun couleurDuTraceSelonLaConsommation() {
        // Une minute à l'arrêt, puis 60 km/h à 6 L/h (10 L/100 km) : gris à l'arrêt, couleur de 10 L/100 km en roulant.
        val pts = track(hold(0.0, 60) + hold(60 / 3.6, 120))
        val samples = mapOf("std5E" to pts.mapIndexed { i, p -> Sample(p.t + 300, if (i < 60) 0.8 else 6.0) })
        val colors = TrackColors.colors(pts, samples, FuelType.entries.first())
        assertEquals(pts.size, colors.size)
        assertEquals(TrackPalettes.NONE, colors[20])
        val expected = TrackColors.color(10.0)
        for (shift in listOf(24, 16, 8, 0)) {
            assertEquals((expected ushr shift and 0xFF).toDouble(), (colors[150] ushr shift and 0xFF).toDouble(), 4.0)
        }
    }

    @Test
    fun consommationCalculableSelonLesDonnees() {
        val pts = track(hold(15.0, 30))
        val flow = pts.map { Sample(it.t, 6.0) }
        val air = pts.map { Sample(it.t, 12.0) }
        assertTrue(TrackColors.available(pts, mapOf("std5E" to flow), FuelType.E10))
        assertTrue(TrackColors.available(pts, mapOf("std10" to air), FuelType.E10))
        // Ni débit de carburant ni débit d'air (le régime ne suffit pas), une seule mesure ou un seul point : rien à colorer.
        assertFalse(TrackColors.available(pts, emptyMap(), FuelType.E10))
        assertFalse(TrackColors.available(pts, mapOf("std0C" to pts.map { Sample(it.t, 2000.0) }), FuelType.E10))
        assertFalse(TrackColors.available(pts, mapOf("std5E" to flow.take(1)), FuelType.E10))
        assertFalse(TrackColors.available(pts.take(1), mapOf("std5E" to flow), FuelType.E10))
        // Diesel : le débit d'air ne suffit pas sans λ mesuré.
        assertTrue(TrackColors.available(pts, mapOf("std5E" to flow), FuelType.Gazole))
        assertFalse(TrackColors.available(pts, mapOf("std10" to air), FuelType.Gazole))
        assertTrue(TrackColors.available(pts, mapOf("std10" to air, "std24" to pts.map { Sample(it.t, 1.5) }), FuelType.Gazole))
    }

    @Test
    fun consommationDUnDiesel() {
        // 60 km/h, 40 g/s d'air : sans λ, rien ; avec λ = 1,6, 40 / 1,6 / 14,5 / 832 × 3600 = 7,46 L/h, soit 12,4 L/100 km.
        val pts = track(hold(60 / 3.6, 120))
        val air = "std10" to pts.map { Sample(it.t + 300, 40.0) }
        assertTrue(TrackColors.consumption(pts, mapOf(air), FuelType.Gazole).all { it == null })
        val v = TrackColors.consumption(pts, mapOf(air, "std34" to pts.map { Sample(it.t, 1.6) }), FuelType.Gazole)
        for (i in 5 until 115) assertEquals(12.43, v[i]!!, 0.2)
        // λ à fond d'échelle : consommation inconnue, pas surestimée.
        assertTrue(TrackColors.consumption(pts, mapOf(air, "std34" to pts.map { Sample(it.t, 1.99997) }), FuelType.Gazole).all { it == null })
    }
}
