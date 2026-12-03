package com.cardeck.app.export

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class TripJsonEscapeTest {
    @Test fun caracteresDeControle() {
        val s = "Ma \"Swift\"\t\\ 2\r\n\u0001fin"
        val json = TripExport.json(s)
        assertEquals(s, JSONObject("{\"v\":$json}").getString("v"))
    }

    /** NaN et infini n'existent pas en JSON : ils deviennent null, et le résumé reste lisible. */
    @Test fun nombresNonFinis() {
        assertEquals("null", TripExport.jsonNum(Double.NaN))
        assertEquals("null", TripExport.jsonNum(Double.POSITIVE_INFINITY))
        assertEquals("12.5", TripExport.jsonNum(12.5))
        val trip = com.cardeck.app.data.Trip(1, 1, 0, 60_000, Double.NaN, Double.POSITIVE_INFINITY, 50.0, "A", "B")
        val json = TripExport.summaryJson(trip, null, 0, mapOf("std0C" to listOf(com.cardeck.app.data.Sample(0, Double.NaN))))
        val o = JSONObject(json)
        assertEquals(true, o.getJSONObject("trajet").isNull("distance_km"))
        assertEquals(50.0, o.getJSONObject("trajet").getDouble("vitesse_max_kmh"), 0.0)
    }

    /** Caractères interdits en XML retirés du GPX (nom de véhicule ou de rue venu d'une sauvegarde fabriquée). */
    @Test fun xmlSansCaracteresInterdits() {
        assertEquals("a&lt;b&amp;c d\té 😀", TripExport.xml("a<b&c\u0001\u0000 d\té\uFFFE 😀\uD800"))
    }
}
