package com.cardeck.app.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableLongStateOf
import com.cardeck.app.data.tr
import com.cardeck.app.ui.Motion
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Construction
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.OutlinedTextField
import com.cardeck.app.ui.Text
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.cardeck.app.AppViewModel
import com.cardeck.app.data.CATALOG
import com.cardeck.app.data.CatalogBrand
import com.cardeck.app.data.CatalogGeneration
import com.cardeck.app.data.CatalogModel
import com.cardeck.app.data.OTHER
import com.cardeck.app.data.VehicleTemplate
import com.cardeck.app.data.Vin
import com.cardeck.app.data.searchCatalog
import com.cardeck.app.data.templateById
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.FilledBtn
import com.cardeck.app.ui.Field
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.IconBtn
import com.cardeck.app.ui.Spinner
import com.cardeck.app.ui.T
import com.cardeck.app.ui.TextBtn
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.readable

/** Niveau affiché dans le sélecteur : marques, modèles d'une marque, versions d'un modèle. */
private enum class Level { Brands, Models, Variants }

/**
 * Création d'un profil : choix du véhicule dans le catalogue (Marque › Modèle › Génération et motorisation, ou recherche),
 * puis nom, immatriculation et année.
 */
@Composable
fun AddVehicleScreen(vm: AppViewModel, changeFor: Long? = null) {
    var brandName by rememberSaveable { mutableStateOf<String?>(null) }
    var modelName by rememberSaveable { mutableStateOf<String?>(null) }
    var tplId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val tpl = tplId?.let { templateById(it) }
    val brand = CATALOG.find { it.name == brandName }
    val model = brand?.models?.find { it.name == modelName }

    // VIN lu : motorisation identifiée avec certitude → fiche directe ; sinon marque pré-sélectionnée.
    val vin = vm.vinResult
    // Une lecture ne choisit qu'une fois : à la rotation, le véhicule pris ensuite à la main est gardé.
    var appliedRead by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(vm.vinReadAt) {
        // (changement de modèle : un VIN lu pour une autre création ne doit rien choisir à la place de l'utilisateur)
        if (vin == null || changeFor != null || vm.vinReadAt == appliedRead) return@LaunchedEffect
        appliedRead = vm.vinReadAt
        if (vin.templateId != null) tplId = vin.templateId
        else vin.brand?.let { brandName = it; modelName = vin.model }
    }

    // Retour : on remonte d'un niveau avant de quitter l'écran.
    BackHandler(enabled = tpl != null || brand != null || query.isNotEmpty()) {
        when {
            tpl != null -> tplId = null
            query.isNotEmpty() -> query = ""
            model != null -> modelName = null
            else -> brandName = null
        }
    }

    if (tpl != null) {
        // Changement de modèle d'un véhicule existant : le choix suffit, pas de fiche de création.
        if (changeFor != null) {
            LaunchedEffect(tpl.id) { vm.changeModel(changeFor, tpl.id) }
            return
        }
        VehicleDetails(vm, tpl, onChange = { tplId = null }, onBack = { tplId = null })
        return
    }

    val c = Cd.c
    val level = when {
        model != null -> Level.Variants
        brand != null -> Level.Models
        else -> Level.Brands
    }
    val topBar: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Retour", {
                when {
                    query.isNotEmpty() -> query = ""
                    model != null -> modelName = null
                    brand != null -> brandName = null
                    else -> vm.back()
                }
            })
            if (!vm.onboarded) T("Étape 1 sur 2", 14, c.onv, 500)
        }
    }
    val header: @Composable () -> Unit = {
        T(if (changeFor != null) "Nouveau modèle" else "Votre véhicule", 28, lineHeight = 36, modifier = Modifier.padding(bottom = 8.dp))
        T("Choisissez la marque, le modèle puis la version et la motorisation, ou cherchez directement.", 14, c.onv, lineHeight = 20, modifier = Modifier.padding(bottom = 16.dp))
        SearchField(query) { query = it }
        // Lecture du VIN : seulement à la création (elle prépare aussi le boîtier du nouveau profil).
        if (query.isBlank() && changeFor == null) VinCard(vm, atRoot = brand == null)
        if (query.isBlank()) Breadcrumb(brand, model, onRoot = { brandName = null; modelName = null }, onBrand = { modelName = null })
    }
    // Profondeur : 0 marques, 1 modèles, 2 motorisations ; la recherche est à part (fondu sans glissement).
    val depth = if (query.isNotBlank()) -1 else level.ordinal
    val hits = remember(query) { if (query.isBlank()) emptyList() else searchCatalog(query) }
    // Résultats affichés par la page de recherche : gardés quand la recherche est effacée, le temps que la page s'efface.
    val shownHits = remember { arrayOf(hits) }
    if (query.isNotBlank()) shownHits[0] = hits
    val picker: @Composable (Modifier) -> Unit = { modifier ->
        AnimatedContent(
            targetState = if (query.isNotBlank()) PickerPage(-1, null, null) else PickerPage(depth, brand?.name, model?.name),
            transitionSpec = {
                val dir = when {
                    initialState.depth < 0 || targetState.depth < 0 -> 0
                    targetState.depth > initialState.depth -> 1
                    targetState.depth < initialState.depth -> -1
                    else -> 0
                }
                (slideInHorizontally(tween(260, easing = Motion.Emphasized)) { it / 6 * dir } + fadeIn(tween(220))) togetherWith
                    (fadeOut(tween(120)) + slideOutHorizontally(tween(260, easing = Motion.Emphasized)) { -it / 6 * dir })
            },
            modifier = modifier,
            label = "picker",
        ) { page ->
            // Chaque page affiche son propre niveau (celle qui s'en va garde le sien pendant la transition, au lieu de montrer
            // déjà la liste suivante).
            val pBrand = CATALOG.find { it.name == page.brand }
            val pModel = pBrand?.models?.find { it.name == page.model }
            val pVinYear = vin?.takeIf { it.brand != null && it.brand == pBrand?.name }?.year
            // Génération reconnue par le code du modèle (ex. Clio V) : mise en avant dans la liste des motorisations.
            val pVinGen = vin?.takeIf { it.brand == pBrand?.name && it.model == pModel?.name }?.generation
            // Liste paresseuse : seules les lignes visibles sont créées (jusqu'à plusieurs dizaines de modèles par marque).
            // Grille de lignes d'au moins 240 dp : une seule colonne sur un téléphone, plusieurs sur un écran large (deux dès
            // le téléphone couché), où les lignes gardent une largeur de téléphone au lieu de s'étirer.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 240.dp),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when {
                    page.depth < 0 -> searchResults(shownHits[0]) { tplId = it.id }
                    pBrand == null -> items(CATALOG) { b ->
                        PickRow(b.name, "${b.models.size} modèle${if (b.models.size > 1) "s" else ""}", initial = b.name.take(1)) {
                            brandName = b.name; modelName = null
                        }
                    }
                    pModel == null -> {
                        val matching = if (pVinYear != null) Vin.candidates(pBrand, pVinYear).map { it.first.name }.toSet() else emptySet()
                        items(pBrand.models.sortedByDescending { it.name in matching }) { m ->
                            val years = m.generations.mapNotNull { it.years.takeIf(String::isNotBlank) }
                            PickRow(m.name, generationsLabel(m), initial = null, sub2 = yearsRange(years), tag = if (m.name in matching) "Correspond à $pVinYear" else null) { modelName = m.name }
                        }
                    }
                    else -> {
                        fun hit(g: com.cardeck.app.data.CatalogGeneration) = if (pVinGen != null) g.name == pVinGen else pVinYear != null && Vin.matches(g, pVinYear)
                        pModel.generations.sortedByDescending { hit(it) }.forEach { g -> generationBlock(pBrand, pModel, g, highlight = hit(g)) { tplId = it.id } }
                    }
                }
            }
        }
    }
    if (isWide()) {
        // Paysage (autoradio, téléphone couché) : titre, recherche et VIN dans une colonne à gauche, la liste à droite sur
        // toute la hauteur (sinon, sur un autoradio, l'en-tête ne laisse place qu'à une ligne et demie).
        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(340.dp).fillMaxHeight().verticalScroll(rememberScrollState())) {
                topBar()
                Column(Modifier.padding(start = 24.dp, bottom = 16.dp)) { header() }
            }
            picker(Modifier.weight(1f).fillMaxHeight().padding(top = 8.dp))
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        topBar()
        // Tablette en portrait : en-tête limité à une largeur de téléphone (la liste, elle, passe sur plusieurs colonnes).
        Column(Modifier.padding(start = 24.dp, end = 24.dp).widthIn(max = 560.dp)) { header() }
        picker(Modifier.weight(1f))
    }
}

private fun generationsLabel(m: CatalogModel): String {
    val n = m.generations.size
    val v = m.generations.sumOf { it.variants.size }
    return "$n génération${if (n > 1) "s" else ""} · $v motorisation${if (v > 1) "s" else ""}"
}

private fun yearsRange(years: List<String>): String? {
    if (years.isEmpty()) return null
    val start = years.mapNotNull { it.substringBefore('–').trim().toIntOrNull() }.minOrNull() ?: return null
    val open = years.any { it.endsWith("–") }
    val end = years.mapNotNull { it.substringAfter('–', "").trim().toIntOrNull() }.maxOrNull()
    return if (open || end == null) "Depuis $start" else "$start – $end"
}

@Composable
private fun SearchField(value: String, onChange: (String) -> Unit) {
    val c = Cd.c
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true,
        placeholder = { Text("Rechercher : « Clio V 1.0 TCe », « Golf GTI »…") },
        leadingIcon = { Ico(Icons.Rounded.Search, 22, c.onv) },
        trailingIcon = { if (value.isNotEmpty()) IconBtn(Icons.Rounded.Close, "Effacer la recherche", { onChange("") }, tint = c.onv) },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(28.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = c.sf2, unfocusedContainerColor = c.sf2,
            focusedIndicatorColor = c.p, unfocusedIndicatorColor = Color.Transparent,
            focusedTextColor = c.on, unfocusedTextColor = c.on, cursorColor = c.p,
            focusedPlaceholderColor = c.onv, unfocusedPlaceholderColor = c.onv,
        ),
    )
}

/** Fil d'Ariane : Marques › Suzuki › Swift. */
@Composable
private fun Breadcrumb(brand: CatalogBrand?, model: CatalogModel?, onRoot: () -> Unit, onBrand: () -> Unit) {
    val c = Cd.c
    if (brand == null) return
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Crumb("Marques", true, onRoot)
        T("›", 16, c.onv, modifier = Modifier.padding(horizontal = 2.dp))
        Crumb(brand.name, model != null, onBrand)
        if (model != null) {
            T("›", 16, c.onv, modifier = Modifier.padding(horizontal = 2.dp))
            Crumb(model.name, false) {}
        }
    }
}

@Composable
private fun Crumb(label: String, link: Boolean, onClick: () -> Unit) {
    val c = Cd.c
    Box(Modifier.clip(RoundedCornerShape(12.dp)).then(if (link) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 8.dp, vertical = 6.dp)) {
        T(label, 14, if (link) c.p else c.on, if (link) 500 else 600, maxLines = 1)
    }
}

/** Ligne de liste (marque ou modèle). */
@Composable
private fun PickRow(title: String, sub: String, initial: String?, sub2: String? = null, tag: String? = null, onClick: () -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.sf1).clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(if (title == OTHER) c.sf4 else c.pc), contentAlignment = Alignment.Center) {
            if (initial != null && title != OTHER) T(initial, 18, c.opc, 600) else Ico(Icons.Rounded.DirectionsCar, 22, if (title == OTHER) c.onv else c.opc)
        }
        Column(Modifier.weight(1f)) {
            T(title, 16, weight = 500, lineHeight = 22, maxLines = 1)
            T(listOfNotNull(sub, sub2).joinToString(" · ") { tr(it) }, 12, c.onv, lineHeight = 16, maxLines = 1)
        }
        if (tag != null) Box(Modifier.widthIn(max = 120.dp).clip(RoundedCornerShape(14.dp)).background(c.p).padding(horizontal = 8.dp, vertical = 3.dp)) { T(tag, 11, c.op, 600, maxLines = 2) }
        Ico(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, c.onv)
    }
}

/** Page affichée par le sélecteur : profondeur (-1 recherche, 0 marques, 1 modèles, 2 motorisations), marque et modèle affichés. */
private data class PickerPage(val depth: Int, val brand: String?, val model: String?)

/** Une génération et ses motorisations. */
@OptIn(ExperimentalLayoutApi::class)
private fun LazyGridScope.generationBlock(brand: CatalogBrand, model: CatalogModel, g: CatalogGeneration, highlight: Boolean = false, onPick: (VehicleTemplate) -> Unit) {
    // Titre de génération sur toute la largeur de la grille, ses motorisations en dessous.
    item(key = "g:" + g.name, span = { GridItemSpan(maxLineSpan) }) {
        val c = Cd.c
        val title = if (brand.name == OTHER) g.name else "${model.name} ${g.name}"
        // Titre, années et pastille VIN passent à la ligne si la place manque (noms longs, textes traduits).
        FlowRow(
            Modifier.fillMaxWidth().padding(start = 4.dp, top = 12.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            T(title, 14, c.p, 600, modifier = Modifier.align(Alignment.Bottom))
            if (g.years.isNotBlank()) T(g.years, 12, c.onv, modifier = Modifier.align(Alignment.Bottom))
            if (highlight) Box(Modifier.align(Alignment.Bottom).clip(RoundedCornerShape(14.dp)).background(c.p).padding(horizontal = 8.dp, vertical = 2.dp)) { T("Correspond à votre VIN", 11, c.op, 600) }
        }
    }
    items(g.variants) { t -> VariantRow(t, null, onPick) }
}

@Composable
private fun VariantRow(t: VehicleTemplate, context: String?, onPick: (VehicleTemplate) -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(if (t.dedicated) c.sc else c.sf1).clickable { onPick(t) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            if (context != null) T(context, 12, c.onv, lineHeight = 16, maxLines = 1)
            T(listOf(t.engine, t.power).filter { it.isNotBlank() }.joinToString(" · "), 15, if (t.dedicated) c.osc else c.on, 500, lineHeight = 20)
            T(t.fuel, 12, if (t.dedicated) c.osc else c.onv, lineHeight = 16)
        }
        if (t.dedicated) DedicatedBadge(t)
        Ico(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 22, c.onv)
    }
}

/** Badge d'un modèle dédié : « Rétro-ingénié », ou « En cours de rétro-ingénierie » s'il manque encore des données. */
@Composable
internal fun DedicatedBadge(t: VehicleTemplate) {
    val c = Cd.c
    val bg = if (t.reverseInProgress) c.tc else c.p
    val fg = if (t.reverseInProgress) c.otc else c.op
    Row(Modifier.clip(RoundedCornerShape(14.dp)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Ico(if (t.reverseInProgress) Icons.Rounded.Construction else Icons.Rounded.Verified, 14, fg)
        T(if (t.reverseInProgress) "En cours de rétro-ingénierie" else "Rétro-ingénié", 11, fg, 600)
    }
}

private fun LazyGridScope.searchResults(hits: List<com.cardeck.app.data.CatalogHit>, onPick: (VehicleTemplate) -> Unit) {
    if (hits.isEmpty()) item("none", span = { GridItemSpan(maxLineSpan) }) {
        val c = Cd.c
        Column(Modifier.fillMaxWidth().padding(top = 16.dp).clip(RoundedCornerShape(24.dp)).background(c.sf1).padding(20.dp)) {
            T("Aucun véhicule trouvé", 16, weight = 500)
            T("Essayez la marque et le modèle seuls, ou choisissez « ${com.cardeck.app.data.tr(OTHER)} » : les données OBD2 standard fonctionnent sur toutes les voitures essence depuis 2001 et diesel depuis 2004.", 13, c.onv, lineHeight = 18, modifier = Modifier.padding(top = 4.dp))
        }
    }
    if (hits.isEmpty()) return
    item("count", span = { GridItemSpan(maxLineSpan) }) { T("${hits.size}${if (hits.size >= 60) "+" else ""} résultat${if (hits.size > 1) "s" else ""}", 13, Cd.c.onv, 500, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp)) }
    items(hits) { h ->
        val ctx = if (h.brand.name == OTHER) "$OTHER · ${h.generation.name}"
        else "${h.brand.name} ${h.model.name} ${h.generation.name}" + if (h.generation.years.isNotBlank()) " · ${h.generation.years}" else ""
        VariantRow(h.template, ctx, onPick)
    }
}

/** Véhicule choisi : récapitulatif, puis nom du profil, immatriculation et année. */
@Composable
private fun VehicleDetails(vm: AppViewModel, tpl: VehicleTemplate, onChange: () -> Unit, onBack: () -> Unit) {
    val c = Cd.c
    var nickname by rememberSaveable(tpl.id) { mutableStateOf(vm.defaultName(tpl)) }
    var plate by rememberSaveable { mutableStateOf("") }
    var year by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            IconBtn(Icons.AutoMirrored.Rounded.ArrowBack, "Retour", onBack)
            if (!vm.onboarded) T("Étape 1 sur 2", 14, c.onv, 500)
        }
        // Écran large : fiche centrée à une largeur de téléphone (carte du véhicule et champs non étirés).
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).readable(560.dp).padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 16.dp)) {
            T("Votre véhicule", 28, lineHeight = 36, modifier = Modifier.padding(bottom = 16.dp))
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(c.pc).padding(16.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Box(Modifier.size(48.dp).clip(CircleShape).background(c.p), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.DirectionsCar, 26, c.op) }
                Column(Modifier.weight(1f)) {
                    T(tpl.fullName, 17, c.opc, 600, lineHeight = 22)
                    T(tpl.specs, 13, c.opc)
                }
                IconBtn(Icons.Rounded.Edit, "Changer de véhicule", onChange, tint = c.opc)
            }
            val fromVin = vm.vinResult?.takeIf { it.templateId == tpl.id }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 24.dp).clip(RoundedCornerShape(20.dp)).background(c.sf1).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Ico(if (tpl.reverseInProgress) Icons.Rounded.Construction else if (tpl.dedicated) Icons.Rounded.Verified else Icons.Rounded.Info, 20, c.onv)
                // Deux phrases traduites séparément (assemblées, elles ne correspondraient à aucune ligne de la table).
                T(
                    (if (fromVin != null) com.cardeck.app.data.tr("Reconnue grâce au VIN ${fromVin.vin}. ") else "") + com.cardeck.app.data.tr(
                        if (tpl.reverseInProgress) "Rétro-ingénierie en cours : protocole et calculateurs relevés par CarDeck, données constructeur en cours de décodage. ${tpl.protocol}."
                        else if (tpl.dedicated) "Véhicule rétro-ingénié : données constructeur décodées par CarDeck, en plus des données OBD2 standard. ${tpl.protocol}."
                        else "Données OBD2 standard : régime, vitesse, températures, pressions, diagnostic… Le protocole est détecté automatiquement à la connexion.",
                    ),
                    13, c.onv, lineHeight = 18,
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Field("Nom du profil", nickname, { nickname = it })
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Field("Immatriculation", plate, { plate = it.uppercase() }, Modifier.weight(1.4f), mono = true)
                    Field("Année", year, { year = it.filter(Char::isDigit).take(4) }, Modifier.weight(1f), number = true)
                }
            }
            Box(Modifier.padding(top = 8.dp)) { TextBtn("Changer de véhicule", onChange, Icons.Rounded.Edit) }
        }
        Box(Modifier.padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 16.dp)) {
            FilledBtn("Continuer", { vm.createVehicle(tpl.id, nickname.trim(), plate.trim(), year.trim()) }, enabled = nickname.isNotBlank())
        }
    }
}

/**
 * Bouton bien visible « Je ne connais pas le modèle de ma voiture » (lecture du VIN avec le boîtier OBD2), puis résumé de la lecture.
 * Hors de la racine de la liste, seul le résultat est rappelé.
 */
@Composable
private fun VinCard(vm: AppViewModel, atRoot: Boolean) {
    val c = Cd.c
    val r = vm.vinResult
    when {
        vm.vinBusy -> Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp)).background(c.pc).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) { Spinner(24.dp, 3.dp, c.opc); T("Lecture du numéro de série (VIN)…", 14, c.opc, 500) }
        r != null -> {
            val existing = vm.vinExisting
            Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp)).background(c.pc).padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp)) {
                T("VIN lu : ${r.vin}", 13, c.opc, 600, mono = true)
                T(
                    when {
                        r.templateId != null -> "Modèle reconnu : ${templateById(r.templateId).fullName}."
                        r.model != null -> "Modèle reconnu : ${r.brand} ${r.model} ${r.generation}. Choisissez la motorisation."
                        r.brand != null && r.year != null -> "Constructeur : ${r.maker} · année modèle ≈ ${r.year}. Choisissez le modèle dans la liste (ceux de cette année sont en premier)."
                        r.brand != null -> "Constructeur : ${r.maker}. Choisissez le modèle dans la liste."
                        r.maker != null -> "Constructeur : ${r.maker}, absent de la liste. Choisissez « ${com.cardeck.app.data.tr(OTHER)} » : les données OBD2 standard fonctionneront."
                        else -> "Constructeur non reconnu (code ${r.wmi}). Choisissez dans la liste ou « ${com.cardeck.app.data.tr(OTHER)} »."
                    },
                    13, c.opc, lineHeight = 18, modifier = Modifier.padding(top = 2.dp),
                )
                if (existing != null) T("Déjà dans votre garage : ${existing.nickname}.", 13, c.opc, 600, modifier = Modifier.padding(top = 4.dp))
                TextBtn("Relire le VIN", { vm.detectVin() }, color = c.opc)
            }
        }
        vm.vinFailed -> Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp)).background(c.ec).padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 6.dp)) {
            T("VIN illisible", 14, c.oec, 600)
            T("La voiture n'a pas donné son numéro de série : mettez le contact (moteur tournant de préférence). Les voitures d'avant 2005 ne le fournissent pas toujours.", 13, c.oec, lineHeight = 18, modifier = Modifier.padding(top = 2.dp))
            TextBtn("Réessayer", { vm.detectVin() }, color = c.oec)
        }
        atRoot -> Row(
            Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp)).background(c.pc).clickable { vm.detectVin() }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(c.p), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.HelpOutline, 24, c.op) }
            Column(Modifier.weight(1f)) {
                T("Je ne connais pas le modèle de ma voiture", 15, c.opc, 600, lineHeight = 20)
                T("Le boîtier OBD2 lit le numéro de série (VIN) et trouve la marque et l'année.", 12, c.opc, lineHeight = 16, modifier = Modifier.padding(top = 2.dp))
            }
            Ico(Icons.AutoMirrored.Rounded.KeyboardArrowRight, 24, c.opc)
        }
    }
}
