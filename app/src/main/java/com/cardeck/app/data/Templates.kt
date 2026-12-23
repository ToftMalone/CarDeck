package com.cardeck.app.data

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeviceThermostat
import androidx.compose.material.icons.rounded.LocalGasStation
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * PID lisible sur le véhicule.
 * [request] = requête envoyée à l'ELM327 (ex. « 010C » ou « 221234 »), [header] = en-tête CAN optionnel (ATSH),
 * [decode] reçoit les octets de données qui suivent l'écho du service/PID.
 */
data class PidDef(
    val id: String,
    val label: String,
    val unit: String,
    val icon: ImageVector,
    val request: String,
    val header: String? = null,
    val decimals: Int = 0,
    val min: Double = 0.0,
    val max: Double = 100.0,
    /** Lu moins souvent (valeur qui varie peu). */
    val slow: Boolean = false,
    /** Nombre minimal d'octets de données attendus (réponse trop courte ignorée). */
    val size: Int = 1,
    /** Catégorie d'affichage (tableau de bord, historique des trajets). */
    val category: String = "Autres",
    /** Donnée lue par écoute du bus CAN : identifiant de la trame (null = requête de diagnostic). */
    val can: Int? = null,
    /** Durée d'écoute minimale (ms) pour voir passer la trame au moins une fois. */
    val window: Long = 200,
    /** Libellés des états (0, 1, 2…) pour une donnée tout-ou-rien ou à plusieurs positions. */
    val states: List<String>? = null,
    /** Libellés de valeurs particulières, en plus de [states] (cas que la voiture ne distingue pas). */
    val labels: Map<Double, String> = emptyMap(),
    /** Garder la plus grande valeur vue pendant l'écoute (signal qui clignote). */
    val peak: Boolean = false,
    /** Relu à chaque tour de lecture (valeur qui change vite), au lieu d'un tour sur 3. */
    val often: Boolean = false,
    /** Mesure sûre mais échelle pas encore vérifiée : signalé partout où la valeur s'affiche en direct. */
    val provisional: Boolean = false,
    val decode: (IntArray) -> Double,
) {
    /** Valeur mise en forme pour l'affichage (état en clair ou nombre à la française), sans l'unité. */
    fun text(v: Double): String = labels[v] ?: states?.getOrNull(v.toInt()) ?: fr(v, decimals)
}

/**
 * Calculateur connu d'un modèle (relevé avec l'explorateur) : adresses de requête [tx] et de réponse [rx],
 * en CAN 29 bits si [wide]. [name] n'est renseigné que si le calculateur est identifié avec certitude.
 */
data class KnownEcu(val tx: Int, val rx: Int, val wide: Boolean = false, val name: String? = null) {
    /** En-tête de réponse tel que l'affiche le boîtier (« 734 », « 18DAF115 »). */
    val header get() = if (wide) "%08X".format(rx) else "%03X".format(rx)
    val label get() = name ?: "Calculateur " + if (wide) "%08X".format(tx) else "%03X".format(tx)
}

/** Modèle de véhicule : caractéristiques + fonctionnalités dédiées (PIDs…). Un profil est créé à partir d'un modèle. */
data class VehicleTemplate(
    val id: String,
    val brand: String,
    val model: String,
    val code: String,
    val engine: String,
    val power: String,
    val fuel: String,
    /** Carburant proposé par défaut pour le coût des trajets. */
    val defaultFuel: FuelType = FuelType.E10,
    val protocol: String,
    /** PIDs spécifiques au véhicule, affichés au tableau de bord. */
    val pids: List<PidDef>,
    /** Protocole imposé à l'ELM327 (ATSP), connu pour ce modèle : évite la recherche automatique. */
    val elmProtocol: String? = null,
    /** Commandes AT propres au modèle, envoyées après l'initialisation (contrôle de flux…). */
    val elmInit: List<String> = emptyList(),
    /** Calculateurs connus du modèle : le diagnostic les interroge tous, y compris hors du protocole OBD de la voiture. */
    val ecus: List<KnownEcu> = emptyList(),
    /** Rétro-ingénierie pas terminée : il manque encore des données de la Swift Sport (référence de ce que chaque voiture doit avoir). */
    val reverseInProgress: Boolean = false,
) {
    /** Noms des calculateurs identifiés, par en-tête de réponse. */
    val ecuNames: Map<String, String> get() = ecus.filter { it.name != null }.associate { it.header to it.name!! }

    val fullName get() = "$brand $model $code".trim()
    val specs get() = listOf(engine, power, fuel).filter { it.isNotBlank() }.joinToString(" · ")

    /** Profil dédié : données propres au modèle en plus des données OBD2 standard. */
    val dedicated get() = pids.isNotEmpty() || elmProtocol != null || ecus.isNotEmpty()
}

private fun u16(d: IntArray, i: Int) = (d[i] * 256 + d[i + 1]).toDouble()

private fun bus(
    id: String, label: String, unit: String, icon: ImageVector, can: Int, category: String, size: Int, window: Long,
    min: Double = 0.0, max: Double = 1.0, decimals: Int = 0, slow: Boolean = false, states: List<String>? = null, peak: Boolean = false,
    decode: (IntArray) -> Double,
) = PidDef(
    id, label, unit, icon, request = "", decimals = decimals, min = min, max = max, slow = slow, size = size,
    category = category, can = can, window = window, states = states, peak = peak, decode = decode,
)

private const val COUNTERS = "Compteurs"

/**
 * Données diffusées sur le bus CAN de la Swift ZC33S (rétro-ingénierie, uniquement les mesures confirmées).
 * Fenêtres d'écoute selon la fréquence des trames : ~100/s → 40 ms, ~50/s → 60 ms, ~10/s → 200 ms, ~1/s → 1,2 s.
 */
private val SWIFT_BUS = listOf(
    // Carburant : octet 5 de 0x3B9 (lissé), 240 = plein ≈ 37 L. L'octet 4 (flotteur brut) n'est jamais utilisé.
    bus("std2F", "Carburant", "%", Icons.Rounded.LocalGasStation, 0x3B9, "Carburant", 6, 200, max = 100.0, slow = true) { (it[5] / 240.0 * 100).coerceAtMost(100.0) },
    bus("swift_fuel_l", "Carburant (litres, estimé)", "L", Icons.Rounded.LocalGasStation, 0x3B9, "Carburant", 6, 200, max = 37.0, decimals = 1, slow = true) { it[5] / 6.5 },
    bus("std46", "Temp. extérieure", "°C", Icons.Rounded.Thermostat, 0x3BA, "Températures", 1, 200, min = -20.0, max = 50.0, slow = true) { it[0] / 2.0 - 40 },
    bus("swift_odo", "Kilométrage", "km", Icons.Rounded.Speed, 0x460, COUNTERS, 3, 1200, max = 300_000.0, slow = true) { it[0] * 65536.0 + it[1] * 256 + it[2] },
)

val SWIFT_SPORT_ZC33S = VehicleTemplate(
    id = "suzuki-swift-sport-zc33s",
    brand = "Suzuki",
    model = "Swift Sport",
    code = "ZC33S",
    engine = "K14C 1.4 BoosterJet",
    power = "140 ch",
    fuel = "Essence",
    // K14C turbo : indice d'octane 95 minimum, SP98 conseillé.
    defaultFuel = FuelType.SP98,
    protocol = "ISO 15765-4 CAN 11 bits 500 kb/s",
    elmProtocol = "6",
    // Contrôle de flux vers le moteur, 5 ms entre trames : sans cela les longs blocs saturent le Bluetooth (BUFFER FULL).
    elmInit = listOf("ATFCSH7E0", "ATFCSD300005", "ATFCSM1"),
    pids = listOf(
        // Bloc constructeur KWP 21 00 du moteur (210 octets, ~230 ms) : l'huile n'existe pas en PID OBD (5C non supporté).
        // Octet 10 de la réponse (écho « 61 00 » compris) = huile − 40, confirmé sur bus 0x32F et démarrage à froid.
        PidDef(
            "std5C", "Temp. huile", "°C", Icons.Rounded.DeviceThermostat, request = "2100", header = "7E0",
            min = 20.0, max = 150.0, slow = true, size = 9, category = "Températures",
        ) { it[8] - 40.0 },
    ) + SWIFT_BUS,
)

/** Rapport 1 à basse vitesse : la première ou la marche arrière, que la voiture ne distingue pas. */
internal const val GEAR_FIRST_OR_REVERSE = 0.5

/** Moteur coupé : aucun rapport à afficher. */
internal const val GEAR_NONE = 0.25

/**
 * Rapport de la Picanto, bloc moteur 21 14 (après l'écho) : octet 19 = rapport, octets 20-21 = vitesse × 128 (poids faible en
 * premier). Le moteur ne connaît pas la position du levier : il déduit le rapport du régime et de la vitesse. D'où 0 presque
 * à l'arrêt (sous 1,5 km/h, pas forcément au point mort), 1 en marche arrière comme en première, et 5 moteur coupé.
 */
internal fun picantoGear(d: IntArray): Double {
    val gear = d[19]
    val kmh = (d[20] + d[21] * 256) / 128.0
    return when {
        gear > 5 -> Double.NaN // jamais vu
        kmh < 1.5 && gear >= 2 -> GEAR_NONE
        gear == 1 && kmh < 8 -> GEAR_FIRST_OR_REVERSE
        else -> gear.toDouble()
    }
}

/** Données constructeur de la Picanto TA 1.0, confirmées sur 5 trajets de décembre 2026. */
private val PICANTO_PIDS = listOf(
    // Trame de la climatisation, ~100/s. Octet 3 = valeur filtrée (l'octet 4, sonde brute, chauffe à l'arrêt) ; octet 7 = OU
    // exclusif des autres : une trame abîmée est ignorée. Remplace le PID 01 46, bloqué à 3 °C sur cette voiture.
    bus("std46", "Temp. extérieure", "°C", Icons.Rounded.Thermostat, 0x350, StdPids.TEMPS, 8, 60, min = -20.0, max = 50.0, slow = true) { d ->
        if (d.size == 8 && d.reduce { a, b -> a xor b } == 0) d[3] / 2.0 - 40 else Double.NaN
    },
    // Débit injecté (octets 1-2, poids faible en premier), ~100/s : 0 en coupure d'injection. Échelle vérifiée à ±20 % seulement.
    bus("std5E", "Consommation (provisoire)", "L/h", Icons.Rounded.LocalGasStation, 0x545, StdPids.FUEL, 8, 60, max = 30.0, decimals = 1) { d ->
        if (d.size == 8) (d[1] + d[2] * 256) * 0.04608 else Double.NaN
    }.copy(often = true, provisional = true),
    PidDef(
        "picanto_gear", "Rapport engagé", "", Icons.Rounded.Settings, request = "2114", header = "7E0",
        max = 5.0, size = 22, category = "Transmission", states = listOf("À l'arrêt", "1", "2", "3", "4", "5"),
        labels = mapOf(GEAR_FIRST_OR_REVERSE to "1 ou R", GEAR_NONE to "—"), often = true, decode = ::picantoGear,
    ),
)

/**
 * Kia Picanto TA 1.0 (Kappa 3 cylindres, 69 ch) : uniquement ce qui est sûr, d'après les explorations de décembre 2026.
 * Protocole CAN 11 bits 500 kb/s, et calculateurs relevés : le diagnostic les interroge tous, dont l'ABS que la recherche
 * générale ne trouve pas (il ne répond qu'à son bloc 21 01). Noms donnés seulement quand le calculateur est identifié avec
 * certitude : moteur (identification « ECM-Engine Control »), direction assistée (« TA MDPS »), ABS (vitesse des quatre roues).
 * Données constructeur (5 trajets) : température extérieure, rapport engagé, consommation (échelle à vérifier par un plein).
 * Il manque encore l'huile (l'octet 34 du bloc 21 01 suit l'eau + 30 °C : ce n'est pas une mesure), le carburant et le kilométrage.
 */
val KIA_PICANTO_TA_10 = VehicleTemplate(
    id = "kia-picanto-ii-1-0-69ch-essence", // identifiant de la motorisation du catalogue : les profils existants en profitent
    brand = "Kia",
    model = "Picanto",
    code = "II",
    engine = "1.0",
    power = "69 ch",
    fuel = "Essence",
    defaultFuel = FuelType.E10,
    protocol = "ISO 15765-4 CAN 11 bits 500 kb/s",
    elmProtocol = "6",
    pids = PICANTO_PIDS,
    ecus = listOf(
        KnownEcu(0x7E0, 0x7E8, name = "Moteur"),
        KnownEcu(0x7D1, 0x7D9, name = "ABS / ESP"),
        KnownEcu(0x7D4, 0x7DC, name = "Direction assistée"),
        KnownEcu(0x7C6, 0x7CE),
        KnownEcu(0x7D2, 0x7DA),
        KnownEcu(0x71A, 0x71B),
        KnownEcu(0x6D1, 0x6D2),
    ),
    reverseInProgress = true,
)

/** Modèles avec un profil dédié (données constructeur, protocole connu, calculateurs relevés…). */
val DEDICATED = listOf(SWIFT_SPORT_ZC33S, KIA_PICANTO_TA_10)

/** Tous les modèles : profils dédiés et motorisations du catalogue (données OBD2 standard). */
val TEMPLATES: List<VehicleTemplate> by lazy { DEDICATED + CATALOG_TEMPLATES.filter { t -> DEDICATED.none { it.id == t.id } } }

private val byId by lazy { TEMPLATES.associateBy { it.id } }

/**
 * Retrouve une donnée moteur (standard ou propre à un modèle) par son identifiant. La définition standard passe d'abord : un
 * modèle peut fournir la même donnée autrement, et son libellé ne doit pas s'afficher pour les autres véhicules.
 */
fun pidById(id: String): PidDef? = StdPids.byId(id) ?: DEDICATED.flatMap { it.pids }.find { it.id == id }

/** Données lues sur un véhicule : les PIDs standard déclarés ([sup]), sauf ceux que le modèle fournit autrement, puis les siennes. */
fun VehicleTemplate.readable(sup: Set<Int>): List<PidDef> = standard(StdPids.forSupported(sup)) + pids

/** [std] sans les données que le modèle fournit autrement (sur la Picanto, le PID 46 est bloqué à 3 °C). */
fun VehicleTemplate.standard(std: List<PidDef>): List<PidDef> = std.filter { p -> pids.none { it.id == p.id } }

/**
 * Modèle d'un profil dont l'identifiant n'existe pas dans ce catalogue (sauvegarde d'une autre version, fichier fabriqué) :
 * données OBD2 standard seulement, en lecture seule. Aucune requête propre à une autre voiture ne part vers celle-ci.
 */
val UNKNOWN_TEMPLATE = VehicleTemplate(
    id = "modele-inconnu", brand = "Modèle inconnu", model = "", code = "", engine = "", power = "", fuel = "",
    protocol = "OBD2 · protocole détecté automatiquement", pids = emptyList(),
)

fun templateById(id: String): VehicleTemplate = byId[id] ?: UNKNOWN_TEMPLATE
