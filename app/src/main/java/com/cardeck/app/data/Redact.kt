package com.cardeck.app.data

import java.io.File

/**
 * Masquage du VIN dans ce qui quitte le téléphone (journal du diagnostic, résultats de l'explorateur, export d'un trajet).
 *
 * Les 11 premiers caractères (constructeur, modèle, année, usine) restent lisibles, utiles pour comprendre un journal ; les
 * 6 derniers, le numéro de série qui désigne une voiture précise, sont remplacés par « * ». Rien d'autre n'est touché. Le VIN est cherché en texte
 * (« VF1RJA00012345678 ») et en octets hexadécimaux, collés (« 3132333435 ») ou séparés (« 31 32 33 »), même coupés par
 * les en-têtes et numéros de trame d'une réponse en plusieurs trames (« 0: 49 02 01 … », « 7E8 21 … »).
 */
object Redact {
    private const val KEEP = 11
    private const val SERIAL = 17 - KEEP

    /** Octets ignorés au plus entre deux octets du numéro de série (en-tête CAN, numéro de trame, début de ligne). */
    private const val GAP = 5

    /** Caractères d'un VIN : chiffres et lettres sauf I, O et Q (ISO 3779). */
    private val VIN_CHARS = Regex("[A-HJ-NPR-Z0-9]{17}")
    private val VIN_TEXT = Regex("(?<![A-Za-z0-9])[A-HJ-NPR-Z0-9]{17}(?![A-Za-z0-9])")
    private val HEX_RUN = Regex("[0-9A-Fa-f]+")

    /**
     * Ressemble à un VIN : 17 caractères permis, dont au moins une lettre qui n'est pas un chiffre hexadécimal (sinon une
     * suite d'octets « 0123456789ABCDEF0 » passerait pour un VIN) et au moins un chiffre.
     */
    fun looksLikeVin(s: String): Boolean =
        VIN_CHARS.matches(s) && s.any { it in 'G'..'Z' } && s.any { it.isDigit() }

    /** VIN masqué pour l'affichage dans un fichier partagé : « VF1RJA00012****** ». */
    fun mask(vin: String): String = if (vin.length == 17) vin.take(KEEP) + "*".repeat(SERIAL) else vin

    /** Octets d'un texte : position de début et valeur, dans l'ordre (suites hexadécimales de longueur paire seulement). */
    private class Bytes(val at: IntArray, val value: IntArray)

    private fun bytes(text: String): Bytes {
        val at = ArrayList<Int>()
        val value = ArrayList<Int>()
        for (m in HEX_RUN.findAll(text)) {
            val start = m.range.first
            val end = m.range.last + 1
            // Suite collée à des lettres ou chiffres (un mot, « 0x7E8 ») : pas des octets.
            if (start > 0 && text[start - 1].isLetterOrDigit()) continue
            if (end < text.length && text[end].isLetterOrDigit()) continue
            if ((end - start) % 2 != 0) continue
            var i = start
            while (i < end) {
                at += i
                value += text.substring(i, i + 2).toInt(16)
                i += 2
            }
        }
        return Bytes(at.toIntArray(), value.toIntArray())
    }

    /** Octets [i - 1] et [i] voisins dans le texte : collés (« 3132 ») ou séparés d'un seul espace (« 31 32 »). */
    private fun adjacent(b: Bytes, text: CharSequence, i: Int): Boolean {
        val end = b.at[i - 1] + 2
        return b.at[i] == end || (b.at[i] == end + 1 && text[end] == ' ')
    }

    /**
     * VIN trouvés dans [text] : en clair, et en octets (réponse déjà rassemblée, « 62F190… »). En octets, seule une suite de
     * exactement 17 caractères de VIN, voisins et entourés d'autre chose, compte : un long identifiant (numéro de pièce, version
     * de logiciel) ou des nombres décimaux d'un tableau ne passent pas pour un VIN.
     */
    fun findVins(text: String): Set<String> {
        val out = HashSet<String>()
        VIN_TEXT.findAll(text).map { it.value }.filterTo(out) { looksLikeVin(it) }
        val b = bytes(text)
        fun vinChar(i: Int) = b.value[i].toChar().let { it in '0'..'9' || it in 'A'..'Z' }
        var start = 0
        for (i in 0..b.value.size) {
            val goesOn = i < b.value.size && i > start && adjacent(b, text, i) && vinChar(i) && vinChar(i - 1)
            if (goesOn) continue
            // Fin d'une suite [start, i) de caractères de VIN voisins.
            if (i - start == 17 && vinChar(start)) {
                val s = (start until i).map { b.value[it].toChar() }.joinToString("")
                if (looksLikeVin(s)) out += s
            }
            start = i
        }
        return out
    }

    /**
     * [text] avec le numéro de série de chaque VIN de [vins] masqué, et ceux de tout autre VIN trouvé dans le texte.
     * La longueur des octets est gardée (« 31 » → « ** ») : les colonnes et positions d'un journal ne bougent pas.
     */
    fun text(text: String, vins: Collection<String> = emptyList()): String {
        val all = (vins.map { it.trim().uppercase() }.filter { it.length == 17 } + findVins(text)).toSet()
        if (all.isEmpty()) return text
        val sb = StringBuilder(text)
        // En clair, sans tenir compte de la casse.
        for (vin in all) {
            var from = 0
            while (true) {
                val i = sb.indexOf(vin, from, ignoreCase = true)
                if (i < 0) break
                for (k in KEEP until 17) sb.setCharAt(i + k, '*')
                from = i + 17
            }
        }
        // En octets : les 17 octets du VIN dans l'ordre, en sautant au plus GAP octets entre deux (en-têtes et numéros de trame) ;
        // seuls les 6 derniers sont masqués. Le VIN entier est exigé : 6 chiffres seuls se retrouveraient dans n'importe quelles
        // données (nombres d'un tableau, horodatages).
        val b = bytes(sb.toString())
        for (vin in all) {
            val target = vin.map { it.code }
            var i = 0
            while (i < b.value.size) {
                val hit = matchFrom(b.value, i, target)
                if (hit == null) { i++; continue }
                for (k in hit.drop(KEEP)) { sb.setCharAt(b.at[k], '*'); sb.setCharAt(b.at[k] + 1, '*') }
                i = hit.last() + 1
            }
        }
        return sb.toString()
    }

    private fun StringBuilder.indexOf(s: String, from: Int, ignoreCase: Boolean): Int =
        toString().indexOf(s, from, ignoreCase)

    /** Positions des octets de [target] trouvés à partir de [start] (le premier exactement là), ou null. */
    private fun matchFrom(v: IntArray, start: Int, target: List<Int>): IntArray? {
        if (v[start] != target[0]) return null
        val hit = IntArray(target.size)
        hit[0] = start
        var pos = start
        for (t in 1 until target.size) {
            var next = -1
            for (j in pos + 1..minOf(pos + 1 + GAP, v.size - 1)) if (v[j] == target[t]) { next = j; break }
            if (next < 0) return null
            hit[t] = next
            pos = next
        }
        return hit
    }

    /**
     * Copie [src] vers [dst] avec les VIN masqués, par morceaux de lignes (un fichier d'enregistrement peut peser des
     * dizaines de Mo). Les dernières lignes de chaque morceau sont reprises avec le suivant : un VIN coupé entre deux
     * morceaux est quand même trouvé.
     */
    fun file(src: File, dst: File, vins: Collection<String>) {
        val known = vins.map { it.uppercase() }.toMutableSet()
        val tail = 12
        dst.bufferedWriter().use { w ->
            val buf = ArrayList<String>()
            fun flush(last: Boolean) {
                val done = text(buf.joinToString("\n"), known).split('\n')
                val keep = if (last) 0 else minOf(tail, done.size)
                for (k in 0 until done.size - keep) { w.write(done[k]); w.write("\n") }
                buf.clear()
                buf.addAll(done.subList(done.size - keep, done.size))
            }
            src.useLines { lines ->
                for (line in lines) {
                    buf += line
                    if (buf.size >= 2000) flush(false)
                }
            }
            flush(true)
        }
    }
}
