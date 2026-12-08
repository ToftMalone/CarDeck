package com.cardeck.app.car

import com.cardeck.app.data.DtcScan
import com.cardeck.app.data.DtcStatus
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.I18n
import com.cardeck.app.data.Lang
import com.cardeck.app.data.PerfKind
import com.cardeck.app.data.PerfRun
import com.cardeck.app.data.PerfTimer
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

    private val boards = listOf(CarContent.DASH, CarContent.SPORT, CarContent.DATA)

    @Test
    fun cartesDeLAccueil() {
        // Les cartes du téléphone, sans les trajets, plus le choix du véhicule.
        val home = CarContent.home(state(), 2)
        assertEquals(listOf("Tableau de bord", "Données OBD2", "Diagnostic", "Performances", "Explorateur", "Véhicule"), home.map { it.title })
        assertTrue(home.all { it.browsable && it.icon != null })
        assertEquals("2 défaut(s)", home[2].text)
        assertEquals("Ma Swift", home.last().text)
        assertEquals("Aucun défaut", CarContent.home(state(), 0)[2].text)
        assertNull(CarContent.home(state(), null)[2].text)
        // Mêmes cartes, mêmes titres, quel que soit l'état : seuls les textes bougent.
        for (s in listOf(state(vehicle = null), state(connected = false), state(supported = null))) {
            assertEquals(home.map { it.id to it.title }, CarContent.home(s, null).map { it.id to it.title })
        }
        assertEquals("Boîtier non connecté", CarContent.home(state(connected = false), null)[0].text)
        boards.forEach { assertTrue(it, !CarContent.children(it, state()).isNullOrEmpty()) }
        assertTrue(CarContent.needsData(CarContent.DASH) && !CarContent.needsData(CarContent.DIAG) && !CarContent.needsData(CarContent.VEHICLES))
    }

    @Test
    fun diagnostic() {
        val steps = listOf("Préparation du boîtier", "Codes mémorisés", "Codes en attente")
        assertEquals("Aucun diagnostic pour l'instant", CarContent.diagLast(null))
        val codes = listOf(FoundCode("P0300", DtcStatus.Stored, "Moteur"), FoundCode("P0171", DtcStatus.Pending, "Moteur"))
        val scan = DtcScan(1, 1, System.currentTimeMillis(), 1, codes, null, null)
        assertTrue(CarContent.diagLast(scan), CarContent.diagLast(scan).startsWith("2 défaut(s) · aujourd'hui à "))
        assertTrue(CarContent.diagLast(scan.copy(codes = emptyList())).startsWith("Aucun défaut · "))
        assertEquals("2/3 · Codes mémorisés", CarContent.diagRun(true, 1, steps, connected = true, moving = false))
        assertEquals("3/3 · Codes en attente", CarContent.diagRun(true, 7, steps, connected = true, moving = false))
        assertEquals("Boîtier non connecté", CarContent.diagRun(false, 0, steps, connected = false, moving = false))
        assertEquals("Disponible uniquement à l'arrêt", CarContent.diagRun(false, 0, steps, connected = true, moving = true))
        assertNull(CarContent.diagRun(false, 0, steps, connected = true, moving = false))
        assertTrue(CarContent.codeTitle(codes[0], "Suzuki").startsWith("P0300 · "))
        assertTrue(CarContent.codeText(codes[1], "Suzuki").startsWith("En attente · "))
        val detail = CarContent.codeDetail(codes[0], "Suzuki")
        assertTrue(detail, detail.contains("Mémorisé") && detail.contains("\n\n"))
        I18n.lang = Lang.En
        assertTrue(CarContent.diagLast(scan), CarContent.diagLast(scan).startsWith("2 fault(s) · today at "))
        assertFalse(CarContent.codeDetail(codes[0], "Suzuki") == detail)
    }

    @Test
    fun performances() {
        val k = PerfKind.ZeroTo100
        assertEquals(CarContent.NO_VALUE, CarContent.perfBest(k, emptyList()))
        val runs = listOf(PerfRun(1, 1, k, 0, 8420, 101.0, 10.0), PerfRun(2, 1, k, 0, 7950, 101.0, 10.0), PerfRun(3, 1, PerfKind.Brake100To0, 0, 3100, null, 10.0, 38.44))
        assertEquals("7,95 s", CarContent.perfBest(k, runs))
        assertEquals("38,4 m · 3,10 s", CarContent.perfBest(PerfKind.Brake100To0, runs))
        assertEquals(CarContent.NO_VALUE, CarContent.perfBest(PerfKind.Quarter400, runs))
        assertEquals("Arrêtez-vous complètement pour lancer un essai", CarContent.perfState(k, PerfTimer.State(), 0))
        assertEquals("Prêt : accélérez à fond, le chrono part à 80 km/h", CarContent.perfState(PerfKind.From80To120, PerfTimer.State(PerfTimer.Phase.Ready), 0))
        assertEquals("Dépassez 100 km/h pour lancer un essai", CarContent.perfState(PerfKind.Brake100To0, PerfTimer.State(), 0))
        assertEquals("Chrono en cours… 3,25 s", CarContent.perfState(k, PerfTimer.State(PerfTimer.Phase.Running), 3250))
        assertEquals(CarContent.NO_VALUE, CarContent.perfLast(k, null))
        assertEquals("8,42 s", CarContent.perfLast(k, PerfTimer.Outcome.Done(8420, 101.0, 10.0)))
        assertTrue(CarContent.perfLast(k, PerfTimer.Outcome.Failed("vitesse retombée")).startsWith("Essai abandonné : "))
        I18n.lang = Lang.En
        assertEquals("Slow down below 50 km/h to start a run", CarContent.perfState(PerfKind.From50To90, PerfTimer.State(), 0))
        assertEquals("Timing… 3.25 s", CarContent.perfState(k, PerfTimer.State(PerfTimer.Phase.Running), 3250))
    }

    @Test
    fun explorateur() {
        assertEquals("Aucune exploration en cours", CarContent.explorerState(false, null, 0, 0, "", null))
        assertEquals("Balayage à l'arrêt · 3/12 · Préparation du boîtier", CarContent.explorerState(true, "Balayage à l'arrêt", 3, 12, "Préparation du boîtier", null))
        assertEquals("Exploration en cours…", CarContent.explorerState(true, null, 0, 0, "", null))
        assertEquals("Exploration terminée", CarContent.explorerState(false, "Balayage à l'arrêt", 12, 12, "x", "Exploration terminée"))
        I18n.lang = Lang.De
        assertNotEquals("Aucune exploration en cours", CarContent.explorerState(false, null, 0, 0, "", null))
        assertNotEquals("Exploration terminée", CarContent.explorerState(false, null, 0, 0, "", "Exploration terminée"))
    }

    @Test
    fun rienALireSansVehiculeNiBoitier() {
        assertEquals("Aucun véhicule", CarContent.blocked(state(vehicle = null))!!.first)
        assertEquals("Boîtier non connecté" to "Recherche de OBDII…", CarContent.blocked(state(connected = false, status = "Recherche de OBDII…")))
        assertEquals("Lecture des données disponibles…", CarContent.blocked(state(supported = null))!!.first)
        assertNull(CarContent.blocked(state()))
        for (s in listOf(state(vehicle = null), state(connected = false), state(supported = null))) {
            for (b in boards) assertNull(CarContent.children(b, s))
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
            val nodes = CarContent.home(s, 2) + boards.flatMap { CarContent.children(it, s)!! }
            val blocked = listOf(state(vehicle = null), state(connected = false), state(supported = null)).flatMap { CarContent.blocked(it)!!.toList() }
            return nodes.map { it.title } + blocked + CarContent.status(s) + CarContent.faults(0) + CarContent.faults(3) + CarContent.diagLast(null)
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
