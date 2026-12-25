package com.cardeck.app.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cardeck.app.AppViewModel
import com.cardeck.app.data.Redact
import com.cardeck.app.data.tr
import com.cardeck.app.obd.TerminalEntry
import com.cardeck.app.ui.CdChip
import com.cardeck.app.ui.BackBar
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.IconBtn
import com.cardeck.app.ui.Spinner
import com.cardeck.app.ui.T
import com.cardeck.app.ui.isShort
import com.cardeck.app.ui.readable

/** Commandes proposées en un geste : intitulé et commande. */
private val SHORTCUTS = listOf(
    "CAL ID" to "0904", "CVN" to "0906", "VIN" to "0902", "Nom du calculateur" to "090A", "Codes défaut" to "03",
    "Données disponibles" to "0100", "Protocole" to "ATDP", "Tension" to "ATRV",
)

/**
 * Journal horodaté : commandes, réponses brutes et traductions. Le numéro de série du VIN y est masqué, comme dans tout ce
 * qui quitte le téléphone.
 */
internal fun terminalText(entries: List<TerminalEntry>, vin: String?): String {
    val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", java.util.Locale.US)
    return Redact.text(
        entries.joinToString("\n\n") { e ->
            (listOf("[${time.format(e.at)}] > ${e.cmd}") + e.raw.lines().filter { it.isNotBlank() } +
                e.infos.map { i -> "# " + listOf(i.ecu, i.label).filter { it.isNotEmpty() }.joinToString(" · ") { tr(it) } + " = " + tr(i.value) } +
                listOfNotNull(e.note?.let { "# " + tr(it) })).joinToString("\n")
        },
        listOfNotNull(vin),
    )
}

/** Terminal OBD : envoie une commande au boîtier, montre la réponse brute et sa traduction. Lecture seule. */
@Composable
fun TerminalScreen(vm: AppViewModel) {
    val c = Cd.c
    val v = rememberActiveVehicle(vm) ?: return
    val term = vm.terminal
    val ctx = LocalContext.current
    val (_, connKind) = connStatus(vm, v)
    val connected = connKind == ConnKind.Ok
    var input by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    DisposableEffect(Unit) { onDispose { term.close() } }
    LaunchedEffect(term.entries.lastOrNull(), term.busy) {
        val n = list.layoutInfo.totalItemsCount
        if (n > 0) list.animateScrollToItem(n - 1)
    }
    val ready = connected && !term.busy
    val short = isShort()
    fun send() {
        if (!ready || input.isBlank()) return
        term.send(input)
        input = ""
    }

    Column(Modifier.fillMaxSize()) {
        BackBar("Terminal OBD", list.canScrollBackward, { vm.back() }) {
            if (term.entries.isNotEmpty()) {
                IconBtn(Icons.Rounded.ContentCopy, "Copier le journal", {
                    ctx.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("CarDeck", terminalText(term.entries.toList(), v.vin)))
                    vm.showSnack("Journal copié")
                }, tint = c.onv)
                IconBtn(Icons.Rounded.Share, "Partager le journal", {
                    val f = java.io.File(java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }, "CarDeck_terminal_${java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", java.util.Locale.US).format(java.util.Date())}.txt")
                    f.writeText(terminalText(term.entries.toList(), v.vin))
                    shareFile(ctx, f, "text/plain", "Terminal OBD")
                }, tint = c.onv)
                IconBtn(Icons.Rounded.DeleteOutline, "Vider le journal", { term.entries.clear() }, tint = c.onv)
            }
        }
        Column(Modifier.weight(1f).readable().padding(horizontal = 16.dp)) {
            SelectionContainer(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), list, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!short || term.entries.isEmpty()) item {
                        T(
                            "Tapez une commande OBD (0904 pour le CAL ID, 0906 pour le CVN) ou une commande AT du boîtier. " +
                                "Lecture seule : rien ne peut être effacé ni modifié dans la voiture. " +
                                "Pendant l'utilisation du terminal, les autres lectures de CarDeck sont en pause.",
                            13, c.onv, lineHeight = 18,
                        )
                    }
                    items(term.entries) { Entry(it) }
                    if (term.busy) item { Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) { Spinner() } }
                }
            }
            if (!connected) T("Connectez d'abord le boîtier OBD2.", 12, c.onv, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SHORTCUTS.forEach { (label, cmd) -> CdChip(label, false) { if (ready) term.send(cmd) } }
            }
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp).heightIn(min = 56.dp).clip(RoundedCornerShape(28.dp)).background(c.sf3).padding(start = 20.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) {
                    if (input.isEmpty()) T("Ex. 0904", 16, c.onv, mono = true)
                    BasicTextField(
                        value = input, onValueChange = { input = it.take(60) }, singleLine = true,
                        textStyle = TextStyle(fontSize = 16.sp, color = c.on, fontFamily = FontFamily.Monospace), cursorBrush = SolidColor(c.p),
                        // Clavier sans suggestions : une commande n'est pas un mot.
                        keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                IconBtn(Icons.AutoMirrored.Rounded.Send, "Envoyer la commande", { send() }, tint = if (ready && input.isNotBlank()) Cd.acc.accent else c.ol)
            }
        }
    }
}

@Composable
private fun Entry(e: TerminalEntry) {
    val c = Cd.c
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(c.sf1).padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            T("> ${e.cmd}", 14, Cd.acc.accent, 600, mono = true, modifier = Modifier.weight(1f))
            T(remember(e.at) { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(e.at) }, 11, c.onv, mono = true)
        }
        // Réponse telle quelle : jamais traduite.
        if (e.raw.isNotBlank()) androidx.compose.material3.Text(e.raw, color = c.onv, fontSize = 12.sp, lineHeight = 17.sp, fontFamily = FontFamily.Monospace)
        e.infos.forEach { i ->
            Column {
                T(listOf(i.ecu, i.label).filter { it.isNotEmpty() }.joinToString(" · "), 12, c.onv)
                T(i.value, 16, weight = 600)
            }
        }
        e.note?.let { T(it, 13, c.onv, lineHeight = 18) }
    }
}
