package com.cardeck.app.explorer

import java.util.Locale

/**
 * Ce que l'on sait déjà des Hyundai et des Kia (Picanto TA, i10…), utilisé par l'explorateur quand le profil du véhicule
 * est de l'une de ces marques. Uniquement des lectures :
 *  - adresses de diagnostic CAN 11 bits de la marque (réponse à +8). Ces calculateurs se taisent souvent sur les demandes
 *    de présence (3E 00) et d'ouverture de session de la recherche générale, mais répondent à leurs blocs 21 xx ;
 *  - blocs 21 xx et identifiants 22 xxxx déjà vus sur des Hyundai et des Kia ;
 *  - mesures déjà décodées sur des relevés réels de Picanto TA (blocs 21 xx du moteur, de l'ABS et de la direction) ;
 *  - trames principales du bus moteur (matrice CAN commune aux Hyundai et Kia), à confirmer sur chaque voiture. Celles de
 *    la Picanto TA 1.0 (0A0, 0A1, 260, 2A0, 316, 329, 545, 580) ont été vérifiées contre l'OBD sur des trajets réels.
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
        fun text(v: Double) = "%.${decimals}f %s".format(Locale.FRANCE, v, unit).trim()
    }

    private fun u8(d: IntArray, i: Int): Double? = d.getOrNull(i)?.toDouble()
    private fun le16(d: IntArray, i: Int): Double? = if (i + 1 < d.size) (d[i] or (d[i + 1] shl 8)).toDouble() else null
    private fun be16(d: IntArray, i: Int): Double? = if (i + 1 < d.size) ((d[i] shl 8) or d[i + 1]).toDouble() else null
    private fun temp(d: IntArray, i: Int): Double? = u8(d, i)?.let { it * 0.75 - 48 }

    /**
     * Mesures décodées des blocs connus, par « calculateur:requête » (relevés réels de Picanto TA 2012 et 2013). N'y figurent
     * que les mesures vérifiées sur la voiture : contre l'OBD, ou contre le régime et la vitesse lus au même moment.
     */
    val FIELDS: Map<String, List<Field>> = mapOf(
        "7E0:2101" to listOf(
            Field("Régime", "tr/min", 0, "7-8", "(octet 7 + 256 × octet 8) ÷ 4", "regime") { le16(it, 7)?.div(4) },
            Field("Régime de ralenti visé", "tr/min", 0, "9", "octet × 10", null) { u8(it, 9)?.times(10) },
            Field("Pression collecteur (MAP)", "kPa", 1, "16-17", "(octet 16 + 256 × octet 17) ÷ 256", "pression_admission") { le16(it, 16)?.div(256) },
            Field("Temp. liquide", "°C", 1, "25", "octet × 0,75 − 48", "temp_eau") { temp(it, 25) },
            Field("Temp. admission", "°C", 1, "33", "octet × 0,75 − 48", "temp_air_admission") { temp(it, 33) },
            Field("Temp. huile", "°C", 1, "34", "octet × 0,75 − 48", "temp_huile") { temp(it, 34) },
        ),
        "7E0:2102" to listOf(
            Field("Vitesse", "km/h", 0, "12", "octet × 1,25", "vitesse") { u8(it, 12)?.times(1.25) },
        ),
        "7E0:2113" to listOf(
            Field("Pression atmosphérique", "kPa", 1, "39", "octet ÷ 2", "pression_atmospherique") { u8(it, 39)?.div(2) },
        ),
        "7E0:2114" to listOf(
            Field("Rapport engagé", "", 0, "19", "octet (0 = point mort)", null) { u8(it, 19) },
            Field("Vitesse", "km/h", 1, "20-21", "(octet 20 + 256 × octet 21) ÷ 128", "vitesse") { le16(it, 20)?.div(128) },
        ),
        "7E0:2119" to listOf(
            Field("Temps depuis le démarrage", "s", 0, "18-19", "(octet 18 + 256 × octet 19) ÷ 10", "temps_depuis_demarrage") { le16(it, 18)?.div(10) },
        ),
        "7D1:2101" to listOf(
            Field("Vitesse", "km/h", 0, "6", "octet", "vitesse") { u8(it, 6) },
            Field("Roue avant gauche", "km/h", 0, "11", "octet", "vitesse") { u8(it, 11) },
            Field("Roue avant droite", "km/h", 0, "12", "octet", "vitesse") { u8(it, 12) },
            Field("Roue arrière gauche", "km/h", 0, "13", "octet", "vitesse") { u8(it, 13) },
            Field("Roue arrière droite", "km/h", 0, "14", "octet", "vitesse") { u8(it, 14) },
        ),
        "7D4:21A2" to listOf(
            Field("Vitesse", "km/h", 0, "3", "octet", "vitesse") { u8(it, 3) },
            Field("Régime", "tr/min", 0, "4", "octet × 20", "regime") { u8(it, 4)?.times(20) },
        ),
        "7D4:21A6" to listOf(
            Field("Vitesse", "km/h", 0, "1", "octet", "vitesse") { u8(it, 1) },
            Field("Régime", "tr/min", 0, "2-3", "256 × octet 2 + octet 3", "regime") { be16(it, 2) },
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
        0x080 to "EMS_DCT11 (moteur)", 0x0A0 to "EngFrzFrm1 (moteur : charge, régime, papillon)",
        0x0A1 to "EngFrzFrm2 (moteur : corrections de richesse)", 0x112 to "TCU12 (boîte automatique)", 0x200 to "EMS20 (moteur)", 0x220 to "ESP12 (ESP)",
        0x260 to "EMS16 (moteur : couple, avance)", 0x2A0 to "EMS15 (moteur : température d'air)", 0x2B0 to "SAS11 (angle du volant)", 0x316 to "EMS11 (moteur : régime, vitesse)",
        0x329 to "EMS12 (moteur : température d'eau, papillon, pédale)", 0x367 to "LVR12 (levier de vitesses)", 0x383 to "FATC11 (climatisation)",
        0x386 to "WHL_SPD11 (vitesse des roues)", 0x394 to "TCS13 (ABS / ESP)", 0x4F1 to "CLU11 (combiné)", 0x52A to "CLU15 (combiné)",
        0x541 to "CGW1 (habitacle)", 0x545 to "EMS14 (moteur : consommation, tension)", 0x559 to "CGW4 (habitacle)", 0x593 to "TPMS11 (pression des pneus)",
        0x580 to "ABS (vitesse des roues, 12 bits)",
    )

    /** Grandeur lue dans une trame du bus. */
    class BusValue(val name: String, val unit: String, val decimals: Int, val value: Double) {
        fun text() = "%.${decimals}f %s".format(Locale.FRANCE, value, unit)
    }

    /** Pourcentage de couple des trames moteur : 100 % pour 256. */
    private fun torque(d: IntArray, i: Int): Double? = u8(d, i)?.let { it * 0.390625 }

    /** Grandeurs principales d'une trame du bus moteur, d'après la matrice CAN Hyundai / Kia (à confirmer sur chaque voiture). */
    fun busValues(id: Int, d: IntArray): List<BusValue> = when (id) {
        0x0A0 -> listOfNotNull(
            u8(d, 0)?.let { BusValue("Charge moteur", "%", 0, it * 100 / 255) },
            u8(d, 1)?.let { BusValue("Temp. liquide", "°C", 0, it - 40) },
            le16(d, 2)?.let { BusValue("Régime", "tr/min", 0, it / 4) },
            u8(d, 4)?.let { BusValue("Vitesse", "km/h", 0, it) },
            u8(d, 5)?.let { BusValue("Papillon", "%", 0, it * 100 / 255) },
        )
        0x0A1 -> listOfNotNull(
            u8(d, 0)?.let { BusValue("Correction carburant court terme", "%", 1, it * 100 / 128 - 100) },
            u8(d, 1)?.let { BusValue("Correction carburant long terme", "%", 1, it * 100 / 128 - 100) },
        )
        0x260 -> listOfNotNull(
            torque(d, 1)?.let { BusValue("Couple réel", "%", 0, it) },
            torque(d, 2)?.let { BusValue("Couple demandé", "%", 0, it) },
            u8(d, 6)?.let { BusValue("Avance à l'allumage", "°", 1, it * 0.375 - 35.625) },
        )
        0x2A0 -> listOfNotNull(temp(d, 2)?.let { BusValue("Temp. admission", "°C", 1, it) })
        0x316 -> listOfNotNull(
            le16(d, 2)?.let { BusValue("Régime", "tr/min", 0, it / 4) },
            u8(d, 6)?.let { BusValue("Vitesse", "km/h", 0, it) },
            torque(d, 4)?.let { BusValue("Couple réel", "%", 0, it) },
            torque(d, 5)?.let { BusValue("Couple de frottement", "%", 0, it) },
        )
        0x329 -> listOfNotNull(
            temp(d, 1)?.let { BusValue("Temp. liquide", "°C", 1, it) },
            u8(d, 5)?.let { BusValue("Papillon", "%", 0, it * 0.469484 - 15.0235) },
            u8(d, 6)?.let { BusValue("Pédale d'accélérateur", "%", 0, it * 0.390625) },
        )
        // Carburant injecté : 0,128 µl par trame de 10 ms, soit 0,04608 L/h par unité.
        0x545 -> listOfNotNull(
            le16(d, 1)?.let { BusValue("Consommation instantanée", "L/h", 2, it * 0.04608) },
            u8(d, 3)?.let { BusValue("Tension du système", "V", 1, it * 0.1015625) },
        )
        // Quatre vitesses de 12 bits à la suite, à partir de l'octet 2 ; l'essieu de chaque paire reste à établir.
        0x580 -> if (d.size < 8) emptyList() else listOf(
            d[2] or ((d[3] and 0x0F) shl 8), (d[3] shr 4) or (d[4] shl 4), d[5] or ((d[6] and 0x0F) shl 8), (d[6] shr 4) or (d[7] shl 4),
        ).mapIndexed { i, v -> BusValue("Roue ${i + 1}", "km/h", 1, v * 0.125) }
        0x386 -> listOf("Roue avant gauche", "Roue avant droite", "Roue arrière gauche", "Roue arrière droite").mapIndexedNotNull { i, n ->
            le16(d, 2 * i)?.let { BusValue(n, "km/h", 1, (it.toInt() and 0x3FFF) * 0.03125) }
        }
        else -> emptyList()
    }

    /** Ligne affichée pour une grandeur lue sur le bus. */
    fun busLine(id: Int, v: BusValue) = "📐 ${v.name} : ${v.text()} (bus 0x${"%03X".format(id)})"
}
