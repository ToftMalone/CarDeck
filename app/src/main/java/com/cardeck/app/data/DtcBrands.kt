package com.cardeck.app.data

/**
 * Codes défaut propres à une marque : ils remplacent la définition générique (ou « code spécifique au constructeur »)
 * quand le véhicule actif est de cette marque. Chaque fiche cite sa source.
 *
 * Suzuki — sources :
 * - manuel d'atelier Suzuki Swift Sport ZC33S (traduction russe publiée dans github.com/maltcevrg/zc33s, public/manual) :
 *   les 465 codes de ses listes de codes défaut (moteur K14C, boîte automatique, ABS/ESP®, direction assistée, régulateur
 *   adaptatif, DSBS, climatisation, airbags, éclairage, combiné, caméras, BCM, accès sans clé, antidémarrage, réseau CAN).
 *   Titres et conditions de détection rédigés à partir du manuel dans les 5 langues : ressource dtc_suzuki.txt
 *   (« CODE|Système|Gravité|titre fr|en|de|ru|es|description fr|en|de|ru|es »). P0A5A, C1630 et C16A8 sont détaillés ci-dessous
 *   (causes, modes dégradés) ;
 * - relevé d'un calculateur de pression des pneus Continental de Swift 2017-2023 (dataspin.net, cas 100259) : B1A30 à B1A33 ;
 * - relevé d'un calculateur de pression des pneus Continental de Vitara 2017 (github.com/merbanan/rtl_433, discussion 2922) : B1A11.
 */
object DtcBrands {
    private val byBrand = HashMap<String, HashMap<String, DtcInfo>>()

    private fun add(brand: String, code: String, title: String, sys: DtcSystem, sev: Severity, desc: String, causes: List<String>, recos: List<String>) {
        byBrand.getOrPut(brand.lowercase()) { HashMap() }[code] = DtcInfo(code, title, sys, sev, true, desc, causes, recos)
    }

    /** Fiche propre à [brand] pour [code], ou null. */
    fun info(code: String, brand: String?): DtcInfo? = brand?.let { byBrand[it.lowercase()]?.get(code) }

    /** Toutes les fiches propres à [brand]. */
    fun all(brand: String?): Collection<DtcInfo> = brand?.let { byBrand[it.lowercase()]?.values }.orEmpty()

    /** Charge les fiches multilingues de [file] (voir le format ci-dessus) pour [brand] et enregistre leurs traductions. */
    private fun load(brand: String, file: String) {
        val text = DtcBrands::class.java.classLoader?.getResourceAsStream(file)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
        val translations = HashMap<String, Array<String?>>()
        for (line in text.lineSequence()) {
            val p = line.split('|')
            if (p.size < 13) continue
            val sys = DtcSystem.entries.find { it.name == p[1] } ?: continue
            val sev = when (p[2]) { "C" -> Severity.Crit; "L" -> Severity.Low; else -> Severity.Mid }
            add(brand, p[0], p[3], sys, sev, p[8], emptyList(), emptyList())
            translations[p[3]] = arrayOf(p[4], p[5], p[6], p[7])
            translations[p[8]] = arrayOf(p[9], p[10], p[11], p[12])
        }
        I18n.register(translations)
    }

    init {
        val s = "Suzuki"
        load(s, "dtc_suzuki.txt")

        // ---- Calculateur moteur (K14C)
        add(
            s, "P0A5A", "Capteur de courant de la batterie : caractéristiques anormales", DtcSystem.Electrical, Severity.Mid,
            "Chez Suzuki, ce code concerne le capteur de courant de la batterie 12 V (associé au capteur de température de la batterie), " +
                "et non un générateur hybride. Le calculateur moteur l'enregistre quand la tension de sortie du capteur reste à 4,80 V ou plus, " +
                "ou sous 0,20 V, pendant 5 secondes, ou quand elle ne varie plus assez. Détection en 2 cycles, sans allumer le voyant moteur. " +
                "Tant que le défaut est présent, le calculateur arrête de piloter l'alternateur.",
            listOf("Fil ou connecteur du capteur de courant de la batterie", "Capteur de courant de la batterie défectueux", "Calculateur moteur"),
            listOf(
                "Contrôlez le connecteur du capteur de courant et de température de la batterie",
                "Contact mis, l'alimentation du capteur doit être d'environ 5 V",
                "Surveillez la charge de la batterie : l'alternateur n'est plus piloté tant que le défaut est présent",
            ),
        )

        // ---- Régulateur de vitesse adaptatif (calculateur de freinage automatique, radar)
        add(
            s, "C1630", "Régulateur de vitesse adaptatif : données CAN de l'ABS/ESP® anormales", DtcSystem.Network, Severity.Mid,
            "Le calculateur de freinage automatique (radar du régulateur de vitesse adaptatif) a reçu des données anormales de l'ESP® " +
                "sur le réseau CAN. Le témoin du régulateur adaptatif s'allume et le régulateur adaptatif est désactivé ; " +
                "il revient si tout est normal après avoir coupé puis remis le contact.",
            listOf("Défaut dans le système ESP®", "Calculateur ESP®"),
            listOf(
                "Lisez d'abord les codes du calculateur ABS/ESP® et traitez-les",
                "Effacez le code, coupez puis remettez le contact : s'il revient, faites contrôler le système ESP®",
            ),
        )

        // ---- Freinage d'urgence à double capteur (DSBS : caméra et laser)
        add(
            s, "C16A8", "Freinage d'urgence (DSBS) : données de commande CAN anormales (ABS/ESP®)", DtcSystem.Network, Severity.Mid,
            "Le calculateur ESP® a détecté des données anormales envoyées sur le réseau CAN par le calculateur du freinage d'urgence " +
                "à double capteur (DSBS). Les témoins du DSBS, de l'alerte de franchissement de ligne et de l'assistance aux feux de route s'allument. " +
                "Le freinage d'urgence, la prévention des accélérations intempestives, l'alerte et la prévention de sortie de voie, l'alerte de louvoiement, " +
                "l'alerte de démarrage du véhicule qui précède et l'assistance aux feux de route sont désactivés jusqu'au prochain démarrage normal.",
            listOf("Calculateur ESP®", "Calculateur du freinage d'urgence à double capteur (DSBS)"),
            listOf(
                "Lisez d'abord les codes du calculateur ABS/ESP® et traitez-les",
                "Si l'ESP® n'a aucun code, le manuel Suzuki prévoit de remplacer le calculateur DSBS puis de recontrôler",
            ),
        )

        // ---- Surveillance de la pression des pneus (calculateur Continental)
        val tpmsRecos = listOf(
            "Contrôlez les pressions à froid et corrigez-les selon l'étiquette de pression du véhicule",
            "Si la pression est correcte, faites contrôler la valve-capteur de cette roue",
        )
        listOf(
            "B1A30" to "avant droit", "B1A31" to "avant gauche", "B1A32" to "arrière droit", "B1A33" to "arrière gauche",
        ).forEach { (code, wheel) ->
            add(
                s, code, "Capteur de pression du pneu $wheel : pression basse", DtcSystem.Body, Severity.Mid,
                "Le calculateur de surveillance de la pression des pneus a reçu une pression trop basse du capteur de la roue $wheel.",
                listOf("Pneu sous-gonflé ou crevaison lente", "Valve-capteur de pression défectueuse ou pile faible"),
                tpmsRecos,
            )
        }
        add(
            s, "B1A11", "Surveillance de la pression des pneus : apprentissage des identifiants des capteurs non terminé", DtcSystem.Body, Severity.Low,
            "Le calculateur de surveillance de la pression des pneus n'a pas fini d'apprendre automatiquement l'identifiant des capteurs de roue. " +
                "Ce code apparaît couramment pendant cet apprentissage, par exemple après un changement de roues ou de capteurs.",
            listOf("Apprentissage automatique en cours", "Capteur de roue absent, muet ou non reconnu"),
            listOf("Roulez quelques kilomètres puis refaites un diagnostic", "Si le code reste, faites contrôler les capteurs de roue"),
        )
        add(
            s, "B1A2F", "Surveillance de la pression des pneus : code Suzuki non documenté", DtcSystem.Body, Severity.Low,
            "Code relevé sur le même calculateur que B1A11 et B1A30 à B1A33 (surveillance de la pression des pneus). " +
                "Sa signification exacte n'est publiée dans aucune source accessible.",
            emptyList(),
            listOf("Contrôlez les pressions des quatre pneus", "Pour le détail, faites lire ce code par un outil Suzuki"),
        )
    }
}
