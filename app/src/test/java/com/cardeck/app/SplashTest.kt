package com.cardeck.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * L'écran de démarrage animé (Android 12 et plus), inspiré du logo : l'icône animée part du fond vert seul
 * et finit sur l'icône de l'application, à l'identique. Au lancement, Android pose d'un coup la valeur de
 * départ de chaque animation, délai compris, et montre le dessin tel quel avant de démarrer : aucune valeur
 * ne doit sauter. La durée tient dans le plafond du système, et les thèmes d'Android 12 gardent tout le
 * thème de base.
 */
class SplashTest {
    private val ns = "http://schemas.android.com/apk/res/android"
    private val aapt = "http://schemas.android.com/aapt"

    private fun xml(path: String): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(File("src/main/res/$path")).documentElement

    private fun Element.kids(): List<Element> = (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()
    private fun Element.a(name: String): String? = getAttributeNS(ns, name).takeIf { it.isNotEmpty() }
    private fun Element.inline(name: String): Element? =
        kids().firstOrNull { it.namespaceURI == aapt && it.localName == "attr" && it.getAttribute("name") == name }?.kids()?.firstOrNull()

    /** L'élément et tout ce qu'il contient, dans l'ordre du document. */
    private fun Element.all(): List<Element> = listOf(this) + kids().flatMap { it.all() }

    private val avd = xml("drawable/splash_icon_animated.xml")
    private val vector = avd.inline("android:drawable")!!

    private class Anim(val target: String, val prop: String, val from: String, val to: String, val start: Int, val end: Int)

    private val anims: List<Anim> = avd.kids().filter { it.localName == "target" }.flatMap { t ->
        val name = t.a("name")!!
        fun collect(e: Element): List<Anim> = when (e.localName) {
            "set" -> {
                assertEquals("animations ensemble, chacune avec son délai", "together", e.a("ordering") ?: "together")
                e.kids().filter { it.namespaceURI != aapt }.flatMap { collect(it) }
            }
            "objectAnimator" -> {
                val start = e.a("startOffset")?.toInt() ?: 0
                listOf(Anim(name, e.a("propertyName")!!, e.a("valueFrom")!!, e.a("valueTo")!!, start, start + (e.a("duration")?.toInt() ?: 300)))
            }
            else -> emptyList()
        }
        collect(t.inline("android:animation")!!)
    }

    /** Transformations d'un groupe, et leur valeur neutre. */
    private val identity = mapOf("scaleX" to "1", "scaleY" to "1", "translateX" to "0", "translateY" to "0", "rotation" to "0")

    private fun named(name: String) = vector.all().single { it.a("name") == name }
    private fun static(e: Element, prop: String) = e.a(prop) ?: identity[prop]
    private fun same(a: String?, b: String?) =
        a?.toDoubleOrNull()?.let { it == b?.toDoubleOrNull() } ?: (a?.replace(Regex("\\s+"), " ")?.trim() == b?.replace(Regex("\\s+"), " ")?.trim())

    /** Valeur d'une propriété à la fin : celle de sa dernière animation, ou celle du dessin. */
    private fun end(e: Element, prop: String) = anims.filter { it.target == e.a("name") && it.prop == prop }.maxByOrNull { it.end }?.to ?: static(e, prop)

    /** Un tracé ou un dégradé : attributs triés (sauf le nom), avec ce qu'il contient. */
    private fun describe(e: Element): String {
        val attrs = (0 until e.attributes.length).map { e.attributes.item(it) }
            .filter { it.namespaceURI == ns && it.localName != "name" }
            .map { "${it.localName}=${it.nodeValue}" }.sorted()
        return e.localName + attrs + e.kids().joinToString("") { k ->
            "{" + (if (k.namespaceURI == aapt) k.getAttribute("name") + ":" + k.kids().joinToString { describe(it) } else describe(k)) + "}"
        }
    }

    private fun drawn(root: Element) = root.all().filter { it.localName == "path" }.map { describe(it) }

    private fun polygon(d: String): List<Pair<Double, Double>> {
        assertTrue("masque en segments droits : $d", d.replace(Regex("[-0-9.,\\s]"), "").all { it in "MLZ" })
        return Regex("-?\\d+(?:\\.\\d+)?").findAll(d).map { it.value.toDouble() }.chunked(2).map { it[0] to it[1] }.toList()
    }

    /** Le point est dans le polygone (règle pair-impair). */
    private fun inside(poly: List<Pair<Double, Double>>, p: Pair<Double, Double>): Boolean {
        var c = false
        for (i in poly.indices) {
            val (x1, y1) = poly[i]
            val (x2, y2) = poly[(i + 1) % poly.size]
            if ((y1 > p.second) != (y2 > p.second) && p.first < x1 + (p.second - y1) * (x2 - x1) / (y2 - y1)) c = !c
        }
        return c
    }

    /**
     * Points de la zone visible d'une icône adaptative (de 18 à 90), quelle que soit la forme des icônes du
     * téléphone, tous les quarts d'unité (décalés pour ne jamais tomber pile sur un bord).
     */
    private val visible = (0 until 288).flatMap { i -> (0 until 288).map { j -> 18.0137 + i * 0.25 to 18.0137 + j * 0.25 } }

    /** Tracés soumis au masque [m] : ceux qui le suivent dans son groupe. */
    private fun clipped(m: Element): List<Element> {
        val siblings = (m.parentNode as Element).kids()
        return siblings.drop(siblings.indexOf(m) + 1).flatMap { it.all() }.filter { it.localName == "path" }
    }

    private class Style(val parent: String, val items: Map<String, String>)

    private fun style(path: String): Style {
        val s = xml(path).kids().single { it.localName == "style" && it.getAttribute("name") == "Theme.CarDeck" }
        return Style(s.getAttribute("parent"), s.kids().filter { it.localName == "item" }.associate { it.getAttribute("name") to it.textContent.trim() })
    }

    @Test
    fun memesTracesQueLIcone() {
        val background = xml("drawable/ic_launcher_background.xml")
        val foreground = xml("drawable/ic_launcher_foreground.xml")
        assertEquals("mêmes tracés que l'icône, dans le même ordre", drawn(background) + drawn(foreground), drawn(vector))
        for (v in listOf(background, foreground)) {
            assertEquals(v.a("viewportWidth"), vector.a("viewportWidth"))
            assertEquals(v.a("viewportHeight"), vector.a("viewportHeight"))
        }
        // Posé sur 240 dp par le système (icône avec fond) : 108 unités, comme une icône adaptative.
        assertEquals("240dp", vector.a("width"))
        assertEquals("240dp", vector.a("height"))
    }

    @Test
    fun aucuneValeurNeSauteAuLancement() {
        assertTrue(anims.isNotEmpty())
        for ((key, list) in anims.groupBy { it.target to it.prop }) {
            val (target, prop) = key
            val e = named(target)
            val seq = list.sortedBy { it.start }
            assertTrue("$target.$prop : départ = dessin tel quel", same(static(e, prop), seq.first().from))
            seq.zipWithNext { p, n ->
                assertTrue("$target.$prop : enchaînement sans chevauchement", n.start >= p.end)
                assertTrue("$target.$prop : enchaînement sans saut", same(p.to, n.from))
            }
            when (e.localName) {
                "group" -> assertTrue("$target.$prop : transformation de groupe", prop in identity)
                "clip-path" -> assertEquals("pathData", prop)
                // Un tracé animé ne serait plus celui de l'icône dans le dessin de départ (memesTracesQueLIcone).
                else -> fail("$target.$prop : seuls les groupes et les masques s'animent")
            }
        }
    }

    @Test
    fun derniereImageEgaleIcone() {
        // Chaque groupe finit sans transformation…
        for (g in vector.all().filter { it.localName == "group" }) for (prop in identity.keys) {
            assertTrue("${g.a("name")}.$prop : neutre à la fin", same(end(g, prop), identity[prop]))
        }
        // … et chaque masque laisse voir tout ce qui, de ses tracés, est dans la zone visible de l'icône.
        val masks = vector.all().filter { it.localName == "clip-path" }
        assertTrue(masks.isNotEmpty())
        for (m in masks) {
            val clip = polygon(end(m, "pathData")!!)
            for (p in clipped(m)) {
                val shape = polygon(p.a("pathData")!!)
                assertEquals("${m.a("name")} : rien de caché à la fin", 0, visible.count { inside(shape, it) && !inside(clip, it) })
            }
        }
    }

    @Test
    fun premiereImageLeFondSeul() {
        val paths = vector.all().filter { it.localName == "path" }
        for (p in paths.drop(1)) {
            var e = p.parentNode as? Element
            var hidden = false
            while (e != null && e !== vector) {
                if (e.localName == "group" && listOf("scaleX", "scaleY").any { static(e!!, it)!!.toDouble() == 0.0 }) hidden = true
                e = e.parentNode as? Element
            }
            assertTrue("au départ, seul le fond vert est dessiné", hidden)
        }
    }

    @Test
    fun ombreCacheeJusquASonTour() {
        // La voiture arrive avant son ombre : chaque masque, tel que dessiné (et donc jusqu'à son animation), cache tout.
        for (m in vector.all().filter { it.localName == "clip-path" }) {
            val clip = polygon(static(m, "pathData")!!)
            for (p in clipped(m)) {
                val shape = polygon(p.a("pathData")!!)
                assertTrue("${m.a("name")} : rien de visible avant son tour", visible.none { inside(shape, it) && inside(clip, it) })
            }
            assertTrue("${m.a("name")} : animé après l'arrivée de la voiture",
                anims.filter { it.target == m.a("name") }.minOf { it.start } >= anims.filter { it.target == "approche" }.maxOf { it.end })
        }
    }

    @Test
    fun dureeDansLePlafondDuSysteme() {
        val total = anims.maxOf { it.end }
        assertTrue("1 000 ms au plus : $total", total <= 1000)
        for (theme in listOf("values-v31/themes.xml", "values-night-v31/themes.xml")) {
            val items = style(theme).items
            assertEquals(theme, total.toString(), items["android:windowSplashScreenAnimationDuration"])
            assertEquals(theme, "@drawable/splash_icon_animated", items["android:windowSplashScreenAnimatedIcon"])
            assertEquals(theme, "@color/cd_window_bg", items["android:windowSplashScreenBackground"])
            assertEquals(theme, "@color/cd_splash_icon_bg", items["android:windowSplashScreenIconBackgroundColor"])
        }
    }

    @Test
    fun themesAndroid12GardentLeThemeDeBase() {
        for ((base, v31) in listOf("values/themes.xml" to "values-v31/themes.xml", "values-night/themes.xml" to "values-night-v31/themes.xml")) {
            val b = style(base)
            val n = style(v31)
            assertEquals(v31, b.parent, n.parent)
            for ((k, v) in b.items) assertEquals("$v31 : $k", v, n.items[k])
        }
    }

    @Test
    fun sortieAttendLaFinDeLIcone() {
        assertEquals(600L, splashWaitMs(1_000L, 1_000L, 1_400L))
        assertEquals(0L, splashWaitMs(1_000L, 1_000L, 2_500L))
        // Horloge décalée : jamais plus que le plafond.
        assertEquals(SPLASH_MAX_WAIT_MS, splashWaitMs(10_000L, 1_000L, 1_000L))
        assertEquals(0L, splashWaitMs(null, 1_000L, 0L))
        assertEquals(0L, splashWaitMs(1_000L, null, 0L))
    }
}
