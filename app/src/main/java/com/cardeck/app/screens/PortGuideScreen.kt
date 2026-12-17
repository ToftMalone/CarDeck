package com.cardeck.app.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lightbulb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardeck.app.AppViewModel
import com.cardeck.app.data.tr
import com.cardeck.app.ui.BackBar
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.ScreenTitle
import com.cardeck.app.ui.SectionLabel
import com.cardeck.app.ui.T
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.readable
import com.cardeck.app.ui.scrolledPast

/** Emplacement où chercher la prise, numéroté comme sur le dessin de l'habitacle. */
internal data class PortSpot(val title: String, val text: String)

/** Du plus courant au plus rare. La norme (SAE J1962) veut la prise dans l'habitacle, à portée du conducteur. */
internal val PORT_SPOTS = listOf(
    PortSpot(
        "Sous le volant",
        "Sous le tableau de bord, au-dessus des pédales, près de la colonne de direction. C'est l'emplacement le plus courant : regardez d'en bas, la tête près du plancher.",
    ),
    PortSpot(
        "Derrière un cache, côté portière",
        "En bas du tableau de bord ou sur le côté, près de la boîte à fusibles : un petit cache qui se déclipse, parfois marqué « OBD » ou « DIAG ».",
    ),
    PortSpot(
        "Console centrale",
        "Sous l'autoradio ou les commandes de chauffage, près du levier de vitesses, ou au fond d'un vide-poche ou du cendrier.",
    ),
    PortSpot(
        "Côté passager",
        "Plus rare : sous la boîte à gants ou derrière un cache côté passager.",
    ),
)

/**
 * Où trouver la prise OBD2 de la voiture, et comment brancher le boîtier : dessin de la prise et de l'habitacle (emplacements
 * numérotés, du plus courant au plus rare). Toucher un emplacement le montre sur le dessin. En paysage (tablette, autoradio),
 * dessins à gauche et explications à droite.
 */
@Composable
fun PortGuideScreen(vm: AppViewModel) {
    val c = Cd.c
    val scroll = rememberScrollState()
    var spot by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        BackBar("Où est la prise OBD2 ?", scroll.scrolledPast(), { vm.back() })
        if (isWide()) {
            Row(Modifier.weight(1f).fillMaxWidth().padding(start = 16.dp, end = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(0.9f, fill = false).widthIn(max = 480.dp).verticalScroll(rememberScrollState()).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Drawings(spot)
                }
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Explanations(spot) { spot = it }
                }
            }
        } else {
            Column(Modifier.weight(1f).verticalScroll(scroll).readable().padding(start = 16.dp, end = 16.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                ScreenTitle("Où est la prise OBD2 ?", tr("Prise trapézoïdale à 16 broches, à portée du conducteur"))
                Drawings(spot)
                Explanations(spot, title = false) { spot = it }
            }
        }
    }
}

@Composable
private fun Drawings(spot: Int) {
    val c = Cd.c
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(12.dp)) {
        CabinSketch(spot, Modifier.fillMaxWidth().aspectRatio(1.6f))
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PlugSketch(Modifier.size(width = 112.dp, height = 64.dp))
        T("La prise : un trapèze à 16 broches sur deux rangées. Le boîtier n'entre que dans un sens.", 14, c.onv, lineHeight = 20, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Explanations(spot: Int, title: Boolean = true, onSpot: (Int) -> Unit) {
    val c = Cd.c
    if (title) ScreenTitle("Où est la prise OBD2 ?", tr("Prise trapézoïdale à 16 broches, à portée du conducteur"))
    T(
        "La norme impose une prise dans l'habitacle, à portée du conducteur : elle est presque toujours sous le tableau de bord, côté conducteur. Cherchez dans cet ordre :",
        14, c.onv, lineHeight = 20,
    )
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        PORT_SPOTS.forEachIndexed { i, s ->
            val on = i == spot
            Row(
                Modifier.fillMaxWidth().background(if (on) c.sf3 else c.sf1).clickable { onSpot(i) }.padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(if (on) Cd.acc.accent else c.sf4), contentAlignment = Alignment.Center) {
                    T("${i + 1}", 14, if (on) Cd.acc.onAccent else c.onv, 700)
                }
                Column(Modifier.weight(1f)) {
                    T(s.title, 16, weight = 600)
                    T(s.text, 14, c.onv, lineHeight = 20, modifier = Modifier.padding(top = 2.dp))
                }
            }
        }
    }
    SectionLabel("Brancher le boîtier")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(
            "Contact coupé, branchez le boîtier à fond dans la prise.",
            "Mettez le contact (ou démarrez le moteur) : le voyant du boîtier s'allume.",
            "Associez le boîtier dans CarDeck : ensuite, CarDeck s'y reconnecte tout seul.",
        ).forEachIndexed { i, s ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                T("${i + 1}.", 14, Cd.acc.accent, 700)
                T(s, 14, c.onv, lineHeight = 20, modifier = Modifier.weight(1f))
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ico(Icons.Rounded.Lightbulb, 20, Cd.acc.accent)
        T(
            "Toujours pas trouvée ? La notice de la voiture indique son emplacement (cherchez « prise diagnostic »). Si le boîtier gêne les jambes ou les pédales, une rallonge OBD2 le déplace.",
            13, c.onv, lineHeight = 18, modifier = Modifier.weight(1f),
        )
    }
}

/**
 * Habitacle vu depuis la banquette arrière (volant à gauche) : tableau de bord, volant, pédales, console centrale et boîte
 * à gants, avec les emplacements numérotés de [PORT_SPOTS] ; [spot] est mis en avant.
 */
@Composable
private fun CabinSketch(spot: Int, modifier: Modifier) {
    val c = Cd.c
    val accent = Cd.acc.accent
    val onAccent = Cd.acc.onAccent
    val measurer = rememberTextMeasurer()
    val label = tr("Habitacle : volant à gauche, emplacements possibles de la prise numérotés de 1 à 4")
    Canvas(modifier.semantics { contentDescription = label }) {
        val w = size.width
        val h = size.height
        val line = c.olv
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
        // Tableau de bord : bandeau arrondi en haut, bas incurvé.
        val dash = Path().apply {
            moveTo(0.02f * w, 0.10f * h)
            quadraticTo(0.5f * w, -0.02f * h, 0.98f * w, 0.10f * h)
            lineTo(0.98f * w, 0.42f * h)
            quadraticTo(0.5f * w, 0.50f * h, 0.02f * w, 0.42f * h)
            close()
        }
        drawPath(dash, c.sf3)
        drawPath(dash, line, style = stroke)
        // Console centrale, jusqu'au plancher, et levier de vitesses.
        val console = Size(0.18f * w, 0.56f * h)
        drawRoundRect(c.sf3, Offset(0.41f * w, 0.40f * h), console, CornerRadius(12.dp.toPx()))
        drawRoundRect(line, Offset(0.41f * w, 0.40f * h), console, CornerRadius(12.dp.toPx()), style = stroke)
        drawRoundRect(c.sf4, Offset(0.445f * w, 0.18f * h), Size(0.11f * w, 0.14f * h), CornerRadius(6.dp.toPx())) // autoradio
        drawCircle(line, 0.025f * w, Offset(0.5f * w, 0.78f * h), style = stroke) // levier
        drawLine(line, Offset(0.5f * w, 0.805f * h + 0.01f * w), Offset(0.5f * w, 0.90f * h), 2.dp.toPx(), StrokeCap.Round)
        // Boîte à gants.
        drawRoundRect(line, Offset(0.70f * w, 0.24f * h), Size(0.20f * w, 0.13f * h), CornerRadius(8.dp.toPx()), style = stroke)
        // Volant et colonne de direction.
        val wheel = Offset(0.24f * w, 0.30f * h)
        val r = 0.13f * w
        drawCircle(c.sf, r, wheel)
        drawCircle(line, r, wheel, style = Stroke(5.dp.toPx()))
        drawCircle(line, r * 0.28f, wheel, style = stroke)
        drawLine(line, Offset(wheel.x - r, wheel.y), Offset(wheel.x - r * 0.28f, wheel.y), 3.dp.toPx())
        drawLine(line, Offset(wheel.x + r * 0.28f, wheel.y), Offset(wheel.x + r, wheel.y), 3.dp.toPx())
        drawLine(line, Offset(wheel.x, wheel.y + r * 0.28f), Offset(wheel.x, wheel.y + r), 3.dp.toPx())
        // Pédales.
        for (x in listOf(0.16f, 0.24f, 0.32f)) drawRoundRect(line, Offset(x * w - 0.025f * w, 0.74f * h), Size(0.05f * w, 0.09f * h), CornerRadius(4.dp.toPx()), style = stroke)
        // Emplacements, numérotés.
        val spots = listOf(Offset(0.30f * w, 0.56f * h), Offset(0.06f * w, 0.52f * h), Offset(0.50f * w, 0.62f * h), Offset(0.80f * w, 0.52f * h))
        spots.forEachIndexed { i, p ->
            val on = i == spot
            val rr = (if (on) 15 else 12).dp.toPx()
            if (on) drawCircle(accent.copy(alpha = .25f), rr * 1.7f, p)
            drawCircle(if (on) accent else c.sf4, rr, p)
            marker(measurer, "${i + 1}", p, if (on) onAccent else c.onv, if (on) 14 else 12)
        }
    }
}

private fun DrawScope.marker(measurer: androidx.compose.ui.text.TextMeasurer, text: String, at: Offset, color: Color, sp: Int) {
    val layout = measurer.measure(text, TextStyle(color = color, fontSize = sp.sp, fontWeight = FontWeight.Bold))
    drawText(layout, topLeft = Offset(at.x - layout.size.width / 2f, at.y - layout.size.height / 2f))
}

/** Prise OBD2 vue de face : trapèze, deux rangées de 8 broches. */
@Composable
private fun PlugSketch(modifier: Modifier) {
    val c = Cd.c
    val accent = Cd.acc.accent
    val label = tr("Prise OBD2 : trapèze à 16 broches sur deux rangées")
    Canvas(modifier.semantics { contentDescription = label }) {
        val w = size.width
        val h = size.height
        val body = Path().apply {
            moveTo(0.02f * w, 0.06f * h)
            lineTo(0.98f * w, 0.06f * h)
            lineTo(0.88f * w, 0.94f * h)
            lineTo(0.12f * w, 0.94f * h)
            close()
        }
        drawPath(body, c.sf3)
        drawPath(body, c.olv, style = Stroke(2.dp.toPx()))
        for (row in 0..1) {
            val y = if (row == 0) 0.32f * h else 0.68f * h
            val x0 = if (row == 0) 0.15f * w else 0.21f * w
            val x1 = if (row == 0) 0.85f * w else 0.79f * w
            for (i in 0 until 8) {
                val x = x0 + (x1 - x0) * i / 7f
                drawRoundRect(accent, Offset(x - 0.018f * w, y - 0.09f * h), Size(0.036f * w, 0.18f * h), CornerRadius(2.dp.toPx()))
            }
        }
    }
}
