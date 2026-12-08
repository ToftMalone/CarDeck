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

class CarContentTest {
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
        CarContent.State(vehicle, connected, supported, v, status)

    @Test
    fun rubriquesDeLAccueil() {
        val tabs = CarContent.tabs()
        assertEquals(3, tabs.size)
        assertTrue(tabs.all { it.browsable && it.icon != null })
        tabs.forEach { assertTrue(it.id, !CarContent.children(it.id, state()).isNullOrEmpty()) }
    }

    @Test
    fun rienALireSansVehiculeNiBoitier() {
        assertEquals("Aucun véhicule", CarContent.blocked(state(vehicle = null))!!.first)
        assertEquals("Boîtier non connecté" to "Recherche de OBDII…", CarContent.blocked(state(connected = false, status = "Recherche de OBDII…")))
        assertEquals("Lecture des données disponibles…", CarContent.blocked(state(supported = null))!!.first)
        assertNull(CarContent.blocked(state()))
        for (s in listOf(state(vehicle = null), state(connected = false), state(supported = null))) {
            for (tab in CarContent.tabs()) assertNull(CarContent.children(tab.id, s))
            assertTrue(CarContent.status(s).contains(" · "))
        }
        assertEquals("Trajet en cours · 3,2 km", CarContent.status(state(status = "Trajet en cours · 3,2 km")))
    }

    @Test
    fun tableauxDeBord() {
        val dash = CarContent.children(CarContent.DASH, state())!!
        assertEquals(6, dash.size)
        assertEquals("Vitesse", dash[0].title)
        assertEquals("92 km/h", dash[0].text)
        assertTrue(dash.all { !it.browsable && it.icon != null })
        // Donnée déclarée mais pas encore lue : un tiret, jamais un zéro inventé.
        assertEquals(CarContent.NO_VALUE, dash.first { it.id == "std2F" }.text)
        // 5,52 L/h à 92 km/h : 6,0 L/100 km.
        assertEquals("6,0 L/100 km", dash.last().text)
        val sport = CarContent.children(CarContent.SPORT, state())!!
        assertTrue(sport.size >= 4)
        assertEquals("0,50 bar", sport.first { it.id == "dash_boost" }.text)
    }

    @Test
    fun titresStablesQuandLesValeursBougent() {
        // Règle d'Android Auto : un rafraîchissement ne doit changer ni le nombre d'éléments ni leurs titres. Les valeurs
        // bougent (y compris la consommation, qui change d'unité à l'arrêt), les titres et les identifiants non.
        val moving = state()
        val stopped = state(v = mapOf("std0D" to 0.0, "std0C" to 800.0, "std5E" to 0.9))
        val empty = state(v = emptyMap())
        val parents = listOf(CarContent.DASH, CarContent.SPORT, CarContent.DATA) + CarContent.children(CarContent.DATA, moving)!!.map { it.id }
        for (p in parents) {
            val a = CarContent.children(p, moving)!!
            for (other in listOf(stopped, empty)) {
                val b = CarContent.children(p, other)!!
                assertEquals(p, a.map { it.id to it.title }, b.map { it.id to it.title })
            }
        }
        assertNotEquals(CarContent.children(CarContent.DASH, moving)!!.last().text, CarContent.children(CarContent.DASH, stopped)!!.last().text)
        assertEquals("0,9 L/h", CarContent.children(CarContent.DASH, stopped)!!.last().text)
    }

    @Test
    fun donneesParRubrique() {
        val cats = CarContent.children(CarContent.DATA, state())!!
        assertTrue(cats.isNotEmpty() && cats.all { it.browsable })
        val ids = HashSet<String>()
        for (cat in cats) {
            val items = CarContent.children(cat.id, state())!!
            assertTrue(cat.title, items.isNotEmpty() && items.none { it.browsable })
            items.forEach { assertTrue(it.id, it.title.isNotBlank() && !it.text.isNullOrBlank()) }
            ids += items.map { it.id }
        }
        assertTrue(ids.containsAll(listOf("std0D", "std0C", "std05", "std04")))
        assertNull(CarContent.children("c:s:Inconnue", state()))
        assertNull(CarContent.children("ailleurs", state()))
    }

    @Test
    fun textesTraduits() {
        fun texts(): List<String> {
            val s = state()
            val nodes = CarContent.tabs() + CarContent.tabs().flatMap { CarContent.children(it.id, s)!! }
            val blocked = listOf(state(vehicle = null), state(connected = false), state(supported = null)).flatMap { CarContent.blocked(it)!!.toList() }
            return nodes.map { it.title } + blocked + CarContent.status(s)
        }
        I18n.lang = Lang.Fr
        val fr = texts()
        for (l in listOf(Lang.En, Lang.De, Lang.Ru, Lang.Es)) {
            I18n.lang = l
            fr.zip(texts()).forEach { (a, b) -> assertTrue("${l.code} : $a", a != b || a == "Sport") }
        }
        I18n.lang = Lang.Ru
        assertEquals("92 км/ч", CarContent.children(CarContent.DASH, state())!!.first().text)
    }

    @Test
    fun declareePourAndroidAuto() {
        // Ce qu'exige Android Auto d'une application à modèles : service exporté avec sa catégorie, capacité « template »,
        // niveau d'API minimal.
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertTrue(Regex("""android:name="\.car\.CarDeckCarService"\s+android:exported="true">\s*<intent-filter>\s*<action android:name="androidx\.car\.app\.CarAppService" />\s*<category android:name="androidx\.car\.app\.category\.IOT" />""").containsMatchIn(manifest))
        assertTrue(Regex("""<meta-data\s+android:name="com\.google\.android\.gms\.car\.application"\s+android:resource="@xml/automotive_app_desc" />""").containsMatchIn(manifest))
        assertTrue(Regex("""<meta-data\s+android:name="androidx\.car\.app\.minCarApiLevel"\s+android:value="1" />""").containsMatchIn(manifest))
        assertFalse(manifest.contains("MediaBrowserService"))
        val desc = File("src/main/res/xml/automotive_app_desc.xml").readText()
        assertTrue(Regex("""<automotiveApp>\s*<uses name="template" />\s*</automotiveApp>""").containsMatchIn(desc))
    }
}
