package com.cardeck.app.car

import com.cardeck.app.data.I18n
import com.cardeck.app.data.Lang
import com.cardeck.app.data.VehicleProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class CarMediaTest {
    companion object {
        @BeforeClass @JvmStatic
        fun load() = I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
    }

    @After
    fun reset() { I18n.lang = Lang.Fr }

    private val car = VehicleProfile(1, "suzuki-swift-sport-zc33s", "Ma Swift", "AB-123-CD", "2020", null, null)
    private val sup = setOf(0x0D, 0x0C, 0x05, 0x5C, 0x2F, 0x10, 0x5E, 0x0F, 0x0B, 0x33, 0x0E, 0x04)
    private val values = mapOf("std0D" to 92.0, "std0C" to 2450.0, "std05" to 90.0, "std5E" to 5.52, "std0B" to 150.0, "std33" to 100.0)

    private fun state(vehicle: VehicleProfile? = car, connected: Boolean = true, supported: Set<Int>? = sup, v: Map<String, Double> = values, status: String? = null) =
        CarMedia.State(vehicle, connected, supported, v, status)

    @Test
    fun ongletsDeLaRacine() {
        // Android Auto n'affiche que des rubriques à la racine, quatre au plus, chacune avec une icône.
        val tabs = CarMedia.children(CarMedia.ROOT, state(vehicle = null))!!
        assertTrue(tabs.size in 1..4)
        assertTrue(tabs.all { it.browsable && it.icon != 0 })
        assertEquals(tabs.size, tabs.map { it.id }.toSet().size)
        tabs.forEach { assertTrue(it.id, CarMedia.children(it.id, state()) != null) }
    }

    @Test
    fun rienALireSansVehiculeNiBoitier() {
        for (tab in listOf(CarMedia.DASH, CarMedia.SPORT, CarMedia.DATA)) {
            assertEquals("Aucun véhicule", CarMedia.children(tab, state(vehicle = null))!!.single().title)
            val off = CarMedia.children(tab, state(connected = false, status = "Recherche de OBDII…"))!!.single()
            assertEquals("Boîtier non connecté", off.title)
            assertEquals("Recherche de OBDII…", off.subtitle)
            assertFalse(off.browsable)
            assertEquals("Lecture des données disponibles…", CarMedia.children(tab, state(supported = null))!!.single().title)
        }
        val p = CarMedia.playing(state(connected = false), "g:std0D")
        assertFalse(p.live)
        assertEquals("Boîtier non connecté", p.title)
        assertNull(p.gauge)
        assertNull(CarMedia.next(state(connected = false), null, 1))
    }

    @Test
    fun tableauDeBord() {
        val dash = CarMedia.children(CarMedia.DASH, state())!!
        assertEquals(6, dash.size)
        assertEquals("92 km/h", dash[0].title)
        assertEquals("Vitesse", dash[0].subtitle)
        assertEquals("g:std0D", dash[0].id)
        assertEquals("2 450 tr/min", dash[1].title.replace(' ', ' ').replace(' ', ' '))
        // Donnée déclarée mais pas encore lue : un tiret, jamais un zéro inventé.
        assertEquals(CarMedia.NO_VALUE, dash.first { it.id == "g:std2F" }.title)
        // 5,52 L/h à 92 km/h : 6,0 L/100 km.
        assertEquals("6,0 L/100 km", dash.last().title)
        assertTrue(dash.none { it.browsable })
        assertEquals(dash.size, dash.map { it.id }.toSet().size)
        val sport = CarMedia.children(CarMedia.SPORT, state())!!
        assertTrue(sport.size >= 4)
        assertEquals("0,50 bar", sport.first { it.id == "g:dash_boost" }.title)
    }

    @Test
    fun ecranDeLecture() {
        // Sans choix : la vitesse. Puis la donnée choisie, y compris hors des tableaux de bord.
        val p = CarMedia.playing(state(), null)
        assertTrue(p.live)
        assertEquals("g:std0D", p.id)
        assertEquals("92 km/h", p.title)
        // Sous la valeur : son nom, puis les autres valeurs connues du tableau de bord (carte média d'Android Auto).
        val lines = p.subtitle.split(" · ")
        assertEquals("Vitesse", lines[0])
        assertEquals(listOf("90 °C", "6,0 L/100 km"), lines.drop(2))
        assertTrue(lines[1].endsWith("tr/min"))
        assertFalse(CarMedia.playing(state(), "g:std05").subtitle.contains("90 °C"))
        assertEquals(92.0, p.gauge!!.value!!, 0.0)
        assertEquals("90 °C", CarMedia.playing(state(), "g:std05").title)
        assertEquals("g:std04", CarMedia.playing(state(v = values + ("std04" to 37.0)), "g:std04").id)
        // Choix inconnu ou qui n'est pas une donnée : retour à la vitesse.
        assertEquals("g:std0D", CarMedia.playing(state(), "g:nimporte").id)
        assertEquals("g:std0D", CarMedia.playing(state(), CarMedia.DASH).id)
    }

    @Test
    fun consommationGardeSaPlaceALArret() {
        // À l'arrêt la consommation passe en L/h : même élément, l'écran de lecture ne décroche pas.
        val moving = CarMedia.playing(state(), "g:dash_conso")
        val stopped = CarMedia.playing(state(v = values + ("std0D" to 0.0)), "g:dash_conso")
        assertEquals("6,0 L/100 km", moving.title)
        assertEquals("5,5 L/h", stopped.title)
        assertEquals(moving.id, stopped.id)
    }

    @Test
    fun suivantEtPrecedentFontLeTour() {
        val s = state()
        val seen = ArrayList<String>()
        var id: String? = null
        repeat(40) {
            id = CarMedia.next(s, id, 1)
            if (id in seen) return@repeat
            seen += id!!
        }
        val all = (CarMedia.children(CarMedia.DASH, s)!! + CarMedia.children(CarMedia.SPORT, s)!!).map { it.id }.toSet()
        assertEquals(all, seen.toSet())
        // Suivant puis précédent : retour au point de départ.
        assertEquals("g:std05", CarMedia.next(s, CarMedia.next(s, "g:std05", 1), -1))
        assertNotEquals("g:std0D", CarMedia.next(s, null, 1))
    }

    @Test
    fun donneesParRubrique() {
        val cats = CarMedia.children(CarMedia.DATA, state())!!
        assertTrue(cats.isNotEmpty() && cats.all { it.browsable })
        val ids = HashSet<String>()
        for (cat in cats) {
            val items = CarMedia.children(cat.id, state())!!
            assertTrue(cat.title, items.isNotEmpty() && items.none { it.browsable })
            items.forEach { assertTrue(it.id, CarMedia.isGauge(it.id) && it.title.isNotBlank() && !it.subtitle.isNullOrBlank()) }
            ids += items.map { it.id }
        }
        // Toutes les données déclarées par le véhicule s'y trouvent, et chacune peut être affichée en grand.
        assertTrue(ids.containsAll(listOf("g:std0D", "g:std0C", "g:std05", "g:std04")))
        ids.forEach { assertEquals(it, CarMedia.playing(state(), it).id) }
        assertNull(CarMedia.children("c:s:Inconnue", state()))
        assertNull(CarMedia.children("ailleurs", state()))
    }

    @Test
    fun textesTraduits() {
        val states = listOf(state(), state(vehicle = null), state(connected = false), state(supported = null))
        for (l in listOf(Lang.En, Lang.De, Lang.Ru, Lang.Es)) {
            I18n.lang = Lang.Fr
            val fr = states.flatMap { s -> listOf(CarMedia.ROOT, CarMedia.DASH, CarMedia.SPORT, CarMedia.DATA).flatMap { CarMedia.children(it, s)!! } }
            I18n.lang = l
            val tr = states.flatMap { s -> listOf(CarMedia.ROOT, CarMedia.DASH, CarMedia.SPORT, CarMedia.DATA).flatMap { CarMedia.children(it, s)!! } }
            fr.zip(tr).forEach { (a, b) ->
                // Rubriques, états et libellés des données : aucun texte ne reste en français.
                val text = if (CarMedia.isGauge(a.id)) a.subtitle!! to b.subtitle!! else a.title to b.title
                assertTrue("${l.code} : ${text.first}", text.first != text.second || text.first == "Sport")
                if (!CarMedia.isGauge(a.id) && a.subtitle != null) assertNotEquals("${l.code} : ${a.subtitle}", a.subtitle, b.subtitle)
            }
        }
        I18n.lang = Lang.Ru
        assertEquals("92 км/ч", CarMedia.playing(state(), null).title)
    }

    @Test
    fun declareePourAndroidAuto() {
        // Ce qu'exige Android Auto d'une application média : service de navigation exporté, capacité « media » déclarée.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:name=\".car.CarMediaService\""))
        assertTrue(Regex("""CarMediaService"\s+android:exported="true">\s*<intent-filter>\s*<action android:name="android\.media\.browse\.MediaBrowserService" />""").containsMatchIn(manifest))
        assertTrue(Regex("""<meta-data\s+android:name="com\.google\.android\.gms\.car\.application"\s+android:resource="@xml/automotive_app_desc" />""").containsMatchIn(manifest))
        val desc = File("src/main/res/xml/automotive_app_desc.xml").readText()
        assertTrue(Regex("""<automotiveApp>\s*<uses name="media" />\s*</automotiveApp>""").containsMatchIn(desc))
        assertFalse(desc.contains("template"))
    }
}
