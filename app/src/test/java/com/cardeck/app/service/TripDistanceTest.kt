package com.cardeck.app.service

import com.cardeck.app.data.Sample
import com.cardeck.app.data.TripPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class TripDistanceTest {
    /**
     * Trajet simulé, seconde par seconde : la voiture lit sa vitesse deux fois par seconde, le GPS donne une position.
     * [gps] = distance GPS telle qu'elle était comptée avant (somme des écarts entre relevés), [road] = vraie distance.
     */
    private class Drive(t0: Long = 0) {
        val dist = TripDistance(t0)
        val points = ArrayList<TripPoint>()
        val speeds = ArrayList<Sample>()
        var t = t0
        var road = 0.0
        var gps = 0.0
        private var x = 0.0
        private var y = 0.0
        private var ref: Pair<Double, Double>? = null
        private var v = 0.0

        /**
         * [seconds] s jusqu'à la vitesse [kmh] (atteinte en 5 s) ; [fix] : le GPS donne sa position ; [read] : la vitesse est
         * lue ; [north] : la route tourne d'un quart de tour (la ligne droite est alors plus courte que la route).
         */
        fun go(seconds: Int, kmh: Double, fix: Boolean = true, read: Boolean = true, north: Boolean = false) = apply {
            val v0 = v
            for (i in 1..seconds * 2) {
                t += 500
                val before = v
                v = v0 + (kmh / 3.6 - v0) * minOf(1.0, i / 10.0)
                val m = (before + v) / 2 * 0.5
                road += m
                if (north) y += m else x += m
                if (read) speed(v * 3.6)
                if (fix && i % 2 == 0) fix()
            }
        }

        fun speed(kmh: Double) {
            dist.onSpeed(t, kmh)
            speeds += Sample(t, kmh)
        }

        fun fix(at: Long = t) {
            val d = ref?.let { hypot(x - it.first, y - it.second) }
            val moved = d != null && GpsDistance.counts(d.toFloat(), v.toFloat(), 5f)
            if (d != null && moved) gps += d
            if (dist.onFix(at, d, moved)) ref = x to y
            points += point(at, v * 3.6)
        }

        /** Feu rouge : arrêt, GPS coupé après 20 s, rallumé au départ (point d'arrêt répété sur le tracé). */
        fun light(seconds: Int, fix: Boolean = true) = apply {
            go(5, 0.0, fix)
            go(20, 0.0, fix)
            go(seconds, 0.0, fix = false)
            speed(3.0)
            dist.onResume(t)
            points += points.last().copy(t = t, speedKmh = 0.0)
        }

        private fun point(t: Long, kmh: Double) = TripPoint(t, 45.0 + y / M, x / M / 0.7071068, kmh)

        val km get() = dist.km(t) * 1000
        private companion object { const val M = 6_371_000.0 * Math.PI / 180 }
    }

    @Test fun trajetCouvertParLeGpsInchange() {
        // Route, feu avec GPS en pause, bouchon : exactement la somme des écarts GPS, quoi que dise la vitesse de la voiture.
        val d = Drive().go(60, 90.0).light(40).go(30, 50.0).go(20, 4.0).go(40, 0.0).go(60, 110.0).light(15).go(10, 30.0)
        assertEquals(d.gps, d.km, 0.001)
        assertTrue(d.km > 3_000)
        // Trajet terminé GPS en pause (moteur coupé après un arrêt) : pareil.
        d.light(60)
        assertEquals(d.gps, d.km, 0.001)
        // Aucune vitesse lue : le GPS suffit.
        val sans = Drive().go(60, 90.0, read = false).go(20, 0.0, read = false)
        assertEquals(sans.gps, sans.km, 0.001)
    }

    @Test fun signalTrouveEnRetardAuDepart() {
        // 45 s dans un parking couvert puis dans la rue avant la première position : ce début n'était pas compté.
        val d = Drive().go(45, 40.0, fix = false)
        assertEquals("compté sans attendre le GPS", d.road, d.km, 1.0)
        d.go(60, 50.0)
        assertEquals(d.road, d.km, 5.0)
        assertTrue(d.road - d.gps > 400)
    }

    @Test fun tunnel() {
        // Tunnel en virage : 750 m vers l'est puis 750 m vers le nord, 1 060 m en ligne droite.
        val d = Drive().go(60, 90.0)
        val before = d.km
        d.go(30, 90.0, fix = false)
        assertEquals("la distance avance dans le tunnel", before + 750, d.km, 30.0)
        d.go(30, 90.0, fix = false, north = true)
        d.go(60, 90.0, north = true)
        assertEquals("compté une seule fois", d.road, d.km, 5.0)
        assertTrue(d.road - d.gps > 400)
    }

    @Test fun tunnelSansVitesseLue() {
        // Liaison perdue au même moment : il reste la ligne droite.
        val d = Drive().go(60, 90.0).go(20, 90.0, fix = false, read = false).go(60, 90.0)
        assertEquals(d.gps, d.km, 30.0)
        assertEquals(d.road, d.km, 30.0)
    }

    @Test fun feuDansUnTunnel() {
        // Le GPS se met en pause au feu, dans un tunnel en virage : la partie déjà faite sous terre n'est ni oubliée (ramenée
        // à une ligne droite), ni comptée deux fois.
        val d = Drive().go(60, 50.0).go(40, 50.0, fix = false).go(40, 50.0, fix = false, north = true).light(30, fix = false)
        d.go(4, 20.0, fix = false, north = true).go(60, 50.0, north = true)
        assertEquals(d.road, d.km, 8.0)
    }

    @Test fun gpsAbsentToutDuLong() {
        val d = Drive().go(300, 90.0, fix = false).go(30, 0.0, fix = false)
        assertEquals(d.road, d.km, 1.0)
        assertTrue(d.km > 7_000)
        // Ni position ni vitesse : rien n'est inventé.
        assertEquals(0.0, Drive().go(60, 90.0, fix = false, read = false).km, 0.0)
    }

    @Test fun relevesLivresEnRetard() {
        // Téléphone occupé : dix relevés arrivent d'un coup, avec leur instant d'origine. Ce n'est pas un trou.
        val d = Drive().go(60, 90.0)
        val attendu = Drive().go(60, 90.0)
        val x = d.t
        for (i in 1..10) {
            attendu.go(1, 90.0)
            d.go(1, 90.0, fix = false)
        }
        for (i in 1..10) d.dist.onFix(x + i * 1000L, 25.0, true)
        assertEquals(attendu.km, d.km, 1.0)
    }

    @Test fun trouDeLectureALaMoyenneDesDeuxVitesses() {
        // À l'arrêt, 3 min de terminal, puis 90 km/h à la première lecture : pas 4,5 km à 90 km/h.
        val a = TripDistance(0).apply { onSpeed(0, 0.0); onSpeed(180_000, 90.0) }
        assertEquals(2.25, a.km(180_000), 0.001)
        // Trou en roulant qui finit au feu rouge : pas 0 km.
        val b = TripDistance(0).apply { onSpeed(0, 90.0); onSpeed(60_000, 0.0) }
        assertEquals(0.75, b.km(60_000), 0.001)
        // Horloge remise à l'heure (un an de plus) : pas un an de route.
        val c = TripDistance(0).apply { onSpeed(0, 90.0); onSpeed(40_000, 90.0); onSpeed(31_536_000_000, 90.0) }
        assertEquals(1.0, c.km(31_536_000_000), 0.001)
    }

    @Test fun vitesseRetrouveeApresLeGps() {
        // Vitesse non lue pendant 40 s, GPS perdu les 20 premières : la lecture suivante couvre aussi un tronçon déjà
        // compté par le GPS, qui ne doit pas revenir dans le tunnel d'après.
        val d = Drive().go(60, 90.0).go(20, 90.0, fix = false, read = false).go(20, 90.0, read = false).go(3, 90.0)
        d.go(20, 90.0, fix = false).go(30, 90.0)
        assertEquals(d.road, d.km, 30.0)
    }

    @Test fun finReelleAvantLaCloture() {
        // Liaison perdue à l'arrivée ; le trajet est clos plus d'une minute après, le conducteur s'est éloigné à pied.
        val d = Drive().go(120, 60.0).go(10, 0.0)
        val end = d.t
        val km = d.km
        repeat(70) { d.go(1, 5.0, read = false) }
        assertTrue(d.km > km + 80)
        assertEquals(km, d.dist.km(end) * 1000, 0.001)
        // Fin en plein trou : la distance d'après la vitesse jusque-là.
        val t = Drive().go(60, 90.0, fix = false)
        val stop = t.t
        val before = t.km
        t.go(60, 90.0)
        assertEquals(before, t.dist.km(stop) * 1000, 1.0)
    }

    @Test fun delaiDeCloture() {
        // Garé, liaison perdue une minute avant la clôture : le dernier relevé en roulant est plus ancien.
        assertEquals(65_000, closingDelay(late = 65_000, sinceDrive = 90_000))
        assertEquals(65_000, closingDelay(late = 65_000, sinceDrive = 500_000_000)) // aucun relevé GPS
        assertEquals(0, closingDelay(late = 0, sinceDrive = 90_000))
        // Liaison perdue à 110 km/h, la voiture a continué : cette route est gardée.
        assertEquals(1_000, closingDelay(late = 65_000, sinceDrive = 1_000))
        assertEquals(20_000, closingDelay(late = 65_000, sinceDrive = 20_000))
    }

    // ------------------------------------------------------------ Trajet interrompu

    private val t0 = 1_760_000_000_000L

    private fun recover(d: Drive, points: List<TripPoint> = d.points, speeds: List<Sample> = d.speeds) = TripDistance.recover(t0, points, speeds)

    @Test fun trajetInterrompuSansGps() {
        val d = Drive(t0).go(600, 90.0, fix = false)
        val r = recover(d)!!
        assertEquals(d.road / 1000, r.km, 0.01)
        assertEquals(d.t, r.end)
        assertEquals(90.0, r.maxKmh, 0.01)
        // Moins de 200 m, ou rien d'enregistré : pas un trajet.
        assertNull(recover(Drive(t0).go(20, 20.0, fix = false)))
        assertNull(TripDistance.recover(t0, emptyList(), emptyList()))
    }

    @Test fun trajetInterrompuCommeEnDirect() {
        val d = Drive(t0).go(40, 40.0, fix = false).go(60, 90.0).light(40).go(60, 90.0).go(30, 70.0, fix = false, north = true).go(60, 90.0)
        val r = recover(d)!!
        assertEquals(d.km / 1000, r.km, 0.02)
        assertEquals(d.t, r.end)
        // Aucune vitesse enregistrée (véhicule qui ne la donne pas) : le tracé seul.
        val gps = Drive(t0).go(120, 90.0, read = false)
        assertEquals(gps.gps / 1000, recover(gps)!!.km, 0.01)
    }

    @Test fun trajetInterrompuHorlogesDifferentes() {
        // Autoradio en retard de 5 min sur l'heure du GPS : les 5 min d'écart ne sont pas un trou à combler.
        val d = Drive(t0).go(600, 90.0)
        val r = recover(d, d.points.map { it.copy(t = it.t + 300_000) })!!
        assertTrue("${r.km}", abs(r.km - d.road / 1000) < 0.1)
    }

    // ------------------------------------------------------------ Relevés GPS

    @Test fun evenementsGpsTousImplementes() {
        // Avant Android 11, une méthode absente fait planter CarDeck à la perte du signal ou localisation coupée.
        val own = GpsListener::class.java.declaredMethods.map { it.name }
        for (m in listOf("onLocationChanged", "onStatusChanged", "onProviderEnabled", "onProviderDisabled")) assertTrue(m, m in own)
    }
}
