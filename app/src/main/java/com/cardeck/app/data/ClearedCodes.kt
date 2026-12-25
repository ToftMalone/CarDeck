package com.cardeck.app.data

/** Codes qui restent dans la liste de l'appli après un effacement. */
object ClearedCodes {
    /** Nom d'un calculateur lu en OBD classique (diffusion) : moteur, boîte, 7E0 à 7E7, réponses 29 bits 18DAF1xx. */
    fun looksObd(ecu: String) = ecu == "Moteur" || ecu == "Boîte de vitesses" || Regex("Calculateur (7E[0-7]|18DAF1..)").matches(ecu)

    /**
     * [obdNames] : calculateurs lus en OBD classique au dernier scan (vide après un redémarrage de l'appli : on les devine).
     * [obdOk] : l'effacement OBD (service 04) a été accepté. [done] : calculateurs qui ont confirmé leur effacement.
     * Les codes « permanents » OBD restent : ils ne s'effacent pas par le service 04 mais seuls, après quelques trajets sans défaut.
     */
    fun remaining(codes: List<FoundCode>, obdNames: Set<String>, obdOk: Boolean, done: Set<String>): List<FoundCode> {
        val names = obdNames.ifEmpty { codes.map { it.ecu }.filter(::looksObd).toSet() }
        return codes.filter { c ->
            val byObd = obdOk && c.ecu in names && c.status != DtcStatus.Permanent
            !byObd && c.ecu !in done
        }
    }

    /**
     * Bilan d'un effacement, dans la langue affichée : calculateurs effacés, puis ceux qui ont refusé avec leur code de refus.
     * Chaque morceau est traduit avant l'assemblage (la phrase entière ne correspondrait à aucune ligne de la table).
     */
    fun summary(cleared: List<String>, refused: List<Pair<String, Int?>>): String {
        if (cleared.isEmpty() && refused.isEmpty()) return tr("Effacement refusé : mettez le contact, moteur arrêté")
        val parts = mutableListOf<String>()
        if (cleared.isNotEmpty()) parts += tr("Codes effacés : ") + cleared.joinToString(", ") { tr(it) }
        if (refused.isNotEmpty()) parts += tr("Refusé par ") + refused.joinToString(", ") { (n, nrc) -> tr(n) + (nrc?.let { " (${tr(nrcLabel(it))})" } ?: "") }
        if (cleared.isEmpty()) parts += tr("contact mis, moteur arrêté")
        return parts.joinToString(" · ")
    }
}

/** Libellé des codes de réponse négative UDS (ISO 14229). */
fun nrcLabel(nrc: Int): String = when (nrc) {
    0x10 -> "refus général"
    0x11 -> "service non supporté par le module"
    0x12 -> "sous-fonction non supportée"
    0x13 -> "longueur de message incorrecte"
    0x21 -> "module occupé, réessayez"
    0x22 -> "conditions non remplies (contact mis, moteur arrêté ?)"
    0x24 -> "séquence de requêtes incorrecte"
    0x31 -> "identifiant ou valeur hors plage"
    0x33 -> "accès sécurisé refusé"
    0x35 -> "clé de sécurité invalide"
    0x36 -> "trop de tentatives de sécurité"
    0x37 -> "délai de sécurité non écoulé"
    0x72 -> "échec de l'écriture en mémoire"
    0x7E -> "sous-fonction non supportée dans cette session"
    0x7F -> "service non supporté dans cette session"
    else -> "refus du module (code 0x%02X)".format(nrc)
}
