package com.cardeck.app.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Langues de l'application. Le français est la langue de référence : les textes du code sont en français. */
enum class Lang(val code: String, val label: String, val locale: Locale) {
    Fr("fr", "Français", Locale.FRANCE),
    En("en", "English", Locale.UK),
    De("de", "Deutsch", Locale.GERMANY),
    Ru("ru", "Русский", Locale("ru", "RU")),
    Es("es", "Español", Locale("es", "ES"));

    companion object {
        fun of(code: String?): Lang? = entries.firstOrNull { it.code == code }

        /** Langue du téléphone si elle est proposée, l'anglais sinon. */
        fun system(): Lang = of(Locale.getDefault().language) ?: En
    }
}

/**
 * Traductions, chargées depuis assets/i18n/strings.tsv : une ligne par texte français, puis sa traduction dans chaque
 * langue (colonnes en, de, ru, es). Une clé peut contenir {} : la partie variable (nombre, nom, autre texte) est reprise
 * telle quelle, elle-même traduite si elle figure dans la table. Collé à une lettre (« trajet{} »), {} n'accepte qu'une
 * terminaison de pluriel. Un texte absent de la table reste en français.
 */
object I18n {
    /** Langue affichée (lue par l'interface : la changer redessine tout). */
    var lang by mutableStateOf(Lang.Fr)

    val locale: Locale get() = lang.locale

    private class Pattern(val parts: List<String>, val values: Array<String?>) {
        /** Commence par du texte fixe (« Étape {}… ») : plus précis qu'un gabarit qui commence par {}. */
        val anchored get() = parts.first().isNotEmpty()
        val fixed = parts.sumOf { it.length }
        /** Parties variables collées à une lettre : terminaisons du pluriel (sauf après « 0x », suivi d'un nombre). */
        val plural = parts.dropLast(1).map { it.lastOrNull()?.isLetter() == true && !it.endsWith("0x") }
        private val regex = Regex(
            parts.indices.joinToString("") { i -> Regex.escape(parts[i]) + (plural.getOrNull(i)?.let { if (it) PLURAL else "(.*?)" } ?: "") },
            RegexOption.DOT_MATCHES_ALL,
        )

        /** Parties variables de [s], ou null si [s] ne suit pas ce gabarit. */
        fun match(s: String): List<String>? {
            // Vérification rapide avant l'expression régulière : les textes fixes sont présents, dans l'ordre.
            if (s.length < fixed || !s.startsWith(parts.first()) || !s.endsWith(parts.last())) return null
            var at = parts.first().length
            for (i in 1 until parts.size - 1) at = s.indexOf(parts[i], at).also { if (it < 0) return null } + parts[i].length
            return regex.matchEntire(s)?.groupValues?.drop(1)
        }
    }

    /** Terminaisons possibles derrière un mot variable, la plus longue d'abord. */
    private const val PLURAL = "(s|x|)"

    /** Texte trouvé, et nombre de lettres restées en français ([left]) : 0 si tout est traduit. */
    private class Found(val text: String, val left: Int)

    /** {1}, {2}… dans une traduction. Accolade fermante échappée : le moteur d'expressions d'Android l'exige. */
    private val INDEX = Regex("\\{(\\d)\\}")

    private val exact = HashMap<String, Array<String?>>()
    /** Traductions fournies par le code (titres des codes défaut génériques) : [load] ne les efface pas. */
    private val extra = HashMap<String, Array<String?>>()
    private val patterns = ArrayList<Pattern>()
    private val cache = object : LinkedHashMap<String, String>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 4000
    }

    private const val COLUMNS = 4 // en, de, ru, es

    private fun unescape(s: String) = s.replace("\\n", "\n").replace("\\t", "\t")

    /** Charge la table (texte du fichier strings.tsv). */
    fun load(tsv: String) {
        exact.clear(); patterns.clear(); synchronized(cache) { cache.clear() }
        for (raw in tsv.lineSequence()) {
            if (raw.isBlank() || raw.startsWith("#")) continue
            val cols = raw.split('\t')
            val key = unescape(cols[0])
            val values = Array(COLUMNS) { i -> cols.getOrNull(i + 1)?.takeIf { it.isNotBlank() }?.let(::unescape) }
            if ("{}" in key) {
                patterns += Pattern(key.split("{}"), values)
            } else exact[key] = values
        }
        // Les gabarits les plus précis d'abord : ceux qui commencent par du texte fixe, puis le plus de texte fixe.
        patterns.sortWith(compareByDescending<Pattern> { it.anchored }.thenByDescending { it.fixed })
    }

    /** Ajoute des traductions : texte français -> en, de, ru, es. Celles de strings.tsv restent prioritaires. */
    fun register(entries: Map<String, Array<String?>>) {
        synchronized(extra) { extra.putAll(entries) }
        synchronized(cache) { cache.clear() }
    }

    private fun column(l: Lang) = l.ordinal - 1

    /** Traduction de [s] dans la langue affichée. */
    fun tr(s: String): String {
        val l = lang
        if (l == Lang.Fr || s.isEmpty() || s.none { it.isLetter() }) return s
        val key = "${l.ordinal}\u0000$s"
        synchronized(cache) { cache[key] }?.let { return it }
        val r = lookup(s, column(l), 0)?.text ?: s
        synchronized(cache) { cache[key] = r }
        return r
    }

    /**
     * Meilleure traduction de [s] : la ligne exacte, sinon le gabarit ou le découpage en morceaux qui laisse le moins de
     * lettres en français. Une phrase entière qui contient un nom de véhicule passe ainsi avant ses morceaux.
     */
    private fun lookup(s: String, col: Int, depth: Int): Found? {
        exact[s]?.let { v -> v[col]?.let { return Found(it, 0) } }
        synchronized(extra) { extra[s] }?.let { v -> v[col]?.let { return Found(it, 0) } }
        if (s.none { it.isLetter() }) return Found(s, 0)
        // Espaces ou ponctuation autour d'un texte connu (« Moteur : », « (vide) »…).
        val trimmed = s.trim()
        if (trimmed.length != s.length && trimmed.isNotEmpty()) {
            exact[trimmed]?.get(col)?.let { return Found(s.substring(0, s.indexOf(trimmed)) + it + s.substring(s.indexOf(trimmed) + trimmed.length), 0) }
        }
        if (depth >= 3) return null
        var best: Found? = null
        for (p in patterns) {
            val v = p.values[col] ?: continue
            val raw = p.match(s) ?: continue
            best = filled(p, v, raw, col, depth, best?.left ?: Int.MAX_VALUE) ?: continue
            if (best.left == 0) return best
        }
        for (sep in SEPARATORS) {
            if (sep !in s) continue
            val pieces = s.split(sep)
            val out = pieces.map { lookup(it, col, depth + 1) }
            if (out.all { it == null }) continue
            val left = pieces.indices.sumOf { out[it]?.left ?: letters(pieces[it]) }
            if (best != null && left >= best.left) continue
            // « : » sans espace avant hors du français.
            best = Found(pieces.indices.joinToString(if (sep == " : ") ": " else sep) { out[it]?.text ?: pieces[it] }, left)
            if (left == 0) return best
        }
        return best
    }

    /** Traduction [v] du gabarit [p] remplie avec les parties [raw], ou null si elle laisse au moins [max] lettres en français. */
    private fun filled(p: Pattern, v: String, raw: List<String>, col: Int, depth: Int, max: Int): Found? {
        var left = 0
        val values = raw.mapIndexed { i, g ->
            val f = if (p.plural[i]) Found(g, 0) else lookup(g, col, depth + 1)
            // Une ou deux lettres (« A », « B1 ») : un repère, pas un mot.
            left += f?.left ?: if (g.length <= 2) 0 else letters(g)
            if (left >= max) return null
            f?.text ?: g
        }
        return Found(fill(v, values), left)
    }

    private val SEPARATORS = listOf("\n", " · ", " — ", " : ", ", ")

    private fun letters(s: String) = s.count { it.isLetter() }

    /** Remplace les {} de la traduction par les valeurs, dans l'ordre (ou {1}, {2}… pour changer l'ordre). */
    private fun fill(template: String, values: List<String>): String {
        if (INDEX.containsMatchIn(template)) return INDEX.replace(template) { values.getOrElse(it.groupValues[1].toInt() - 1) { "" } }
        val sb = StringBuilder()
        var i = 0
        var k = 0
        while (i < template.length) {
            if (template.startsWith("{}", i)) { sb.append(values.getOrElse(k++) { "" }); i += 2 } else { sb.append(template[i]); i++ }
        }
        return sb.toString()
    }
}

/** Raccourci : texte traduit dans la langue affichée. */
fun tr(s: String): String = I18n.tr(s)
