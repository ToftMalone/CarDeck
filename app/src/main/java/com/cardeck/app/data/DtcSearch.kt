package com.cardeck.app.data

import java.text.Normalizer

/** Texte comparable sans tenir compte des accents ni des majuscules : « Échappement » et « echappement » sont égaux. */
internal fun plain(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase().replace("œ", "oe").replace('’', '\'')

private val MARKS = Regex("\\p{M}+")

/** Recherche dans la base des codes défaut : code, titre et système, en français et dans la langue affichée. */
object DtcSearch {
    private var ready: Pair<Lang, String?>? = null
    private var index: List<Pair<DtcInfo, String>> = emptyList()

    /** Texte de recherche de chaque code, préparé une seule fois par langue et par marque (plus de 9 000 codes). */
    @Synchronized
    fun prepare(brand: String?): List<Pair<DtcInfo, String>> {
        val key = I18n.lang to brand
        if (ready != key) {
            index = DtcCatalog.all(brand).map { it to plain(it.code + " " + it.title + " " + it.sys.label + " " + tr(it.title) + " " + tr(it.sys.label)) }
            ready = key
        }
        return index
    }

    /** Codes dont le texte contient [query], accents ou non. */
    fun find(query: String, brand: String?): List<DtcInfo> {
        val q = plain(query)
        return prepare(brand).filter { it.second.contains(q) }.map { it.first }
    }
}
