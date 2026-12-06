package com.cardeck.app.explorer

import java.util.Locale

/**
 * Ce que l'on sait déjà des Hyundai et des Kia (Picanto TA, i10…), utilisé par l'explorateur quand le profil du véhicule
 * est de l'une de ces marques. Uniquement des lectures :
 *  - adresses de diagnostic CAN 11 bits de la marque (réponse à +8). Ces calculateurs se taisent souvent sur les demandes
 *    de présence (3E 00) et d'ouverture de session de la recherche générale, mais répondent à leurs blocs 21 xx ;
 *  - blocs 21 xx et identifiants 22 xxxx déjà vus sur des Hyundai et des Kia ;
 *  - mesures déjà décodées sur des relevés réels de Picanto TA (blocs 21 01 du moteur et de l'ABS) ;
 *  - trames principales du bus moteur (matrice CAN commune aux Hyundai et Kia), à confirmer sur chaque voiture.
 */
object HyundaiKia {
    /** Profil Hyundai ou Kia (même électronique). */
    fun concerns(brand: String?) = brand != null && (brand.equals("Kia", ignoreCase = true) || brand.equals("Hyundai", ignoreCase = true))

    /** Adresses de diagnostic connues (demande ; réponse à +8), avec le calculateur qu'on y trouve d'habitude. */
    val ADDRESSES: List<Pair<Int, String?>> = listOf(
        0x7E0 to "Moteur", 0x7D1 to "ABS / ESP", 0x7E1 to "Boîte de vitesses", 0x7D2 to "Airbags", 0x7D4 to "Direction assistée",
        0x7C6 to "Combiné d'instruments", 0x770 to "Habitacle", 0x7A0 to "Habitacle", 0x7B3 to "Climatisation",
        0x7D6 to null, 0x730 to null, 0x740 to null, 0x744 to null,
    ) + (0x7E2..0x7E7).map { it to null }

    /** Calculateur qu'on trouve d'habitude à l'adresse [tx], s'il est connu. */
    fun ecuName(tx: Int): String? = ADDRESSES.firstOrNull { it.first == tx }?.second

    /**
     * Demandes de présence aux adresses connues : bloc 21 01 (moteur, ABS, direction), 21 A0 (boîte automatique),
     * identification KWP, puis VIN et 22 01 01 pour les calculateurs UDS.
     */
    val PROBES = listOf("2101", "21A0", "1A80", "22F190", "220101")

    /** Blocs 21 xx déjà vus sur des Hyundai et des Kia. */
    val BLOCKS: List<Int> = (0x00..0x08) + listOf(0x0A, 0x0B, 0x0D, 0x0E) + (0x13..0x1D) + (0x20..0x23) +
        listOf(0x27, 0x80, 0xA0, 0xA1, 0xA4, 0xB3, 0xC0)

    /** Identifiants 22 xxxx déjà vus sur des Hyundai et des Kia. */
    val DIDS: List<Int> = ((0x0100..0x0106) + (0x010A..0x010C) + listOf(0x0111, 0x0114, 0x01A0, 0x01A1, 0x01A3, 0x01A4, 0x01A5, 0x0201, 0x0204, 0x0205, 0x21A0, 0x4000) +
        listOf(0xB002, 0xB008, 0xB009, 0xB00C) + (0xBC03..0xBC10) + listOf(0xC002) + (0xC00B..0xC00F) + listOf(0xC101, 0xC104) +
        (0xE001..0xE00A) + listOf(0xE00D, 0xE00E, 0xE010, 0xE011, 0xE013, 0xE014, 0xE019, 0xE01D, 0xE020, 0xE021, 0xE023, 0xE0F1, 0xE0F2, 0xE101) +
        (0xED01..0xED08) + listOf(0xED13, 0xED1D, 0xED27, 0xED29, 0xED94, 0xF010)).distinct().sorted()

    /**
     * Mesure d'un bloc connu. [bytes] et [formula] : octets comptés à partir de 0 après l'écho de la requête (« 61 01 ») ;
     * [obd] : la même grandeur en OBD standard (nom de [Explore.PIDS]), pour vérifier la formule sur la voiture.
     */
    class Field(val name: String, val unit: String, val decimals: Int, val bytes: String, val formula: String, val obd: String?, val read: (IntArray) -> Double?) {
        fun text(v: Double) = "%.${decimals}f %s".format(Locale.FRANCE, v, unit)
    }

    private fun u8(d: IntArray, i: Int): Double? = d.getOrNull(i)?.toDouble()
    private fun le16(d: IntArray, i: Int): Double? = if (i + 1 < d.size) (d[i] or (d[i + 1] shl 8)).toDouble() else null
    private fun temp(d: IntArray, i: Int): Double? = u8(d, i)?.let { it * 0.75 - 48 }

    /** Mesures décodées des blocs connus, par « calculateur:requête » (relevés réels de Picanto TA 2012 et 2013). */
    val FIELDS: Map<String, List<Field>> = mapOf(
        "7E0:2101" to listOf(
            Field("Régime", "tr/min", 0, "7-8", "(octet 7 + 256 × octet 8) ÷ 4", "regime") { le16(it, 7)?.div(4) },
            Field("Régime de ralenti visé", "tr/min", 0, "9", "octet × 10", null) { u8(it, 9)?.times(10) },
            Field("Pression collecteur (MAP)", "kPa", 1, "16-17", "(octet 16 + 256 × octet 17) ÷ 256", "pression_admission") { le16(it, 16)?.div(256) },
            Field("Temp. liquide", "°C", 1, "25", "octet × 0,75 − 48", "temp_eau") { temp(it, 25) },
            Field("Temp. admission", "°C", 1, "33", "octet × 0,75 − 48", "temp_air_admission") { temp(it, 33) },
            Field("Temp. huile", "°C", 1, "34", "octet × 0,75 − 48", "temp_huile") { temp(it, 34) },
        ),
        "7D1:2101" to listOf(
            Field("Roue avant gauche", "km/h", 0, "11", "octet", "vitesse") { u8(it, 11) },
            Field("Roue avant droite", "km/h", 0, "12", "octet", "vitesse") { u8(it, 12) },
            Field("Roue arrière gauche", "km/h", 0, "13", "octet", "vitesse") { u8(it, 13) },
            Field("Roue arrière droite", "km/h", 0, "14", "octet", "vitesse") { u8(it, 14) },
        ),
    )

    /** Mesures OBD standard à relever avec les blocs décodés, pour comparer. */
    val OBD_REFERENCES = listOf(0x0C, 0x0B, 0x05, 0x0F, 0x0D, 0x5C)

    /** Mesures d'une réponse complète (écho compris) au bloc [key] (« 7E0:2101 »), avec leur valeur. */
    fun decode(key: String, payload: IntArray): List<Pair<Field, Double>> {
        val fields = FIELDS[key] ?: return emptyList()
        val req = key.substringAfter(':')
        if (payload.size < 2 || payload[0] != (Explore.bytes(req)[0] + 0x40)) return emptyList()
        val d = payload.drop(Explore.echoSize(req)).toIntArray()
        return fields.mapNotNull { f -> f.read(d)?.let { f to it } }
    }

    /** Ligne affichée pour une mesure décodée, avec la même mesure en OBD standard si on l'a. */
    fun line(f: Field, v: Double, obd: Double?): String =
        if (obd != null) "📐 ${f.name} : ${f.text(v)} (OBD : ${f.text(obd)})" else "📐 ${f.name} : ${f.text(v)}"

    // ------------------------------------------------------------------ Bus moteur

    /** Trames principales du bus moteur Hyundai / Kia (matrice CAN commune) : nom et rôle. */
    val BUS_NAMES: Map<Int, String> = mapOf(
        0x080 to "EMS_DCT11 (moteur)", 0x112 to "TCU12 (boîte automatique)", 0x200 to "EMS20 (moteur)", 0x220 to "ESP12 (ESP)",
        0x260 to "EMS16 (moteur)", 0x2B0 to "SAS11 (angle du volant)", 0x316 to "EMS11 (moteur : régime, vitesse)",
        0x329 to "EMS12 (moteur : température d'eau)", 0x367 to "LVR12 (levier de vitesses)", 0x383 to "FATC11 (climatisation)",
        0x386 to "WHL_SPD11 (vitesse des roues)", 0x394 to "TCS13 (ABS / ESP)", 0x4F1 to "CLU11 (combiné)", 0x52A to "CLU15 (combiné)",
        0x541 to "CGW1 (habitacle)", 0x559 to "CGW4 (habitacle)", 0x593 to "TPMS11 (pression des pneus)",
    )

    /** Grandeur lue dans une trame du bus. */
    class BusValue(val name: String, val unit: String, val decimals: Int, val value: Double) {
        fun text() = "%.${decimals}f %s".format(Locale.FRANCE, value, unit)
    }

    /** Grandeurs principales d'une trame du bus moteur, d'après la matrice CAN Hyundai / Kia (à confirmer sur chaque voiture). */
    fun busValues(id: Int, d: IntArray): List<BusValue> = when (id) {
        0x316 -> listOfNotNull(
            le16(d, 2)?.let { BusValue("Régime", "tr/min", 0, it / 4) },
            u8(d, 6)?.let { BusValue("Vitesse", "km/h", 0, it) },
        )
        0x329 -> listOfNotNull(temp(d, 1)?.let { BusValue("Temp. liquide", "°C", 1, it) })
        0x386 -> listOf("Roue avant gauche", "Roue avant droite", "Roue arrière gauche", "Roue arrière droite").mapIndexedNotNull { i, n ->
            le16(d, 2 * i)?.let { BusValue(n, "km/h", 1, (it.toInt() and 0x3FFF) * 0.03125) }
        }
        else -> emptyList()
    }

    /** Ligne affichée pour une grandeur lue sur le bus. */
    fun busLine(id: Int, v: BusValue) = "📐 ${v.name} : ${v.text()} (bus 0x${"%03X".format(id)})"
}
