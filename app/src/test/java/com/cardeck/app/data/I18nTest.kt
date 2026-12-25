package com.cardeck.app.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class I18nTest {
    companion object {
        @BeforeClass @JvmStatic
        fun load() = I18n.load(File("src/main/assets/i18n/strings.tsv").readText())
    }

    @After
    fun reset() { I18n.lang = Lang.Fr }

    private fun en(s: String): String { I18n.lang = Lang.En; return tr(s) }

    @Test
    fun francaisInchange() {
        I18n.lang = Lang.Fr
        assertEquals("Tableau de bord", tr("Tableau de bord"))
    }

    @Test
    fun textesSimples() {
        assertEquals("Dashboard", en("Tableau de bord"))
        I18n.lang = Lang.De; assertEquals("Armaturenbrett", tr("Tableau de bord"))
        I18n.lang = Lang.Ru; assertEquals("Приборная панель", tr("Tableau de bord"))
        I18n.lang = Lang.Es; assertEquals("Panel", tr("Tableau de bord"))
        // Absent de la table : reste en français ; sans lettres : tel quel.
        assertEquals("Texte inconnu", en("Texte inconnu"))
        assertEquals("812", en("812"))
    }

    @Test
    fun gabarits() {
        assertEquals("Step 3/13 · ECUs on 11-bit CAN", en("Étape 3/13 · Calculateurs CAN 11 bits"))
        assertEquals("Trip in progress · 12,5 km", en("Trajet en cours · 12,5 km"))
        // Ordre changé ({1}, {3}…) : le suffixe du pluriel français est ignoré.
        I18n.lang = Lang.De
        assertEquals("3 Code(s) · Scan heute", tr("3 codes · scan heute"))
    }

    @Test
    fun evenementsDeConduite() {
        assertEquals("0,51 g · at 45 km/h", en("0,51 g · à 45 km/h"))
        assertEquals("0,42 g · 68 → 12 km/h", en("0,42 g · 68 → 12 km/h"))
        assertEquals("Show all (12)", en("Tout afficher (12)"))
        I18n.lang = Lang.Ru
        assertEquals("0,51 g · на 45 км/ч", tr("0,51 g · à 45 km/h"))
        assertEquals("0,42 g · 68 → 12 км/ч", tr("0,42 g · 68 → 12 km/h"))
        assertEquals("08:12 · 3:05 с начала", tr("08:12 · 3:05 depuis le départ"))
        // Libellés des évènements et de la légende du tracé : tous traduits.
        for (l in listOf(Lang.En, Lang.De, Lang.Ru, Lang.Es)) {
            I18n.lang = l
            (DriveEventType.entries.map { it.label } + TrackColors.UNIT)
                .forEach { assertTrue("${l.code} : $it", tr(it) != it || (l != Lang.Ru && it == TrackColors.UNIT)) }
        }
    }

    @Test
    fun consommationEtSondesTraduites() {
        val fr = listOf(TripFuel.missing(FuelType.Gazole), TripFuel.missing(FuelType.E10), DashGauges.TOO_LOW, DashGauges.MISSING) +
            listOf("std55", "std56", "std57", "std58").map { StdPids.byId(it)!!.label }
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            for (t in fr) assertTrue("${l.code} : $t", tr(t) != t && "banc " !in tr(t))
        }
        assertEquals("Secondary O2 sensor trim LT bank 2", en("Correction sonde O2 secondaire LT banc 2"))
    }

    @Test
    fun repriseDeLExplorateur() {
        assertEquals("↩️ Resuming at address 0x7C0: 3 already found", en("↩️ Reprise à l'adresse 0x7C0 : 3 déjà trouvé(s)"))
        assertEquals("   0x700 discarded: echo of another ECU", en("   0x700 écarté : écho d'un autre calculateur"))
        assertEquals("↩️ K-line 0x03: resuming reads at 112/290", en("↩️ Ligne K 0x03 : reprise des lectures à 112/290"))
        I18n.lang = Lang.De
        assertEquals("↩️ Fortsetzung bei Adresse 0x7C0: 3 bereits gefunden", tr("↩️ Reprise à l'adresse 0x7C0 : 3 déjà trouvé(s)"))
        I18n.lang = Lang.Ru
        assertEquals("   0x700 отброшен: эхо другого блока", tr("   0x700 écarté : écho d'un autre calculateur"))
        I18n.lang = Lang.Es
        assertEquals("↩️ Línea K 0x03: reanudación de las lecturas en 112/290", tr("↩️ Ligne K 0x03 : reprise des lectures à 112/290"))
    }

    @Test
    fun etatDeLaLiaisonTraduit() {
        val texts = com.cardeck.app.obd.ObdUser.entries.flatMap { listOf(it.pause, it.refusal) } +
            com.cardeck.app.obd.EcuState.entries.map { com.cardeck.app.screens.ecuText(it) }
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            for (t in texts) assertTrue("${l.code} : $t", tr(t) != t)
        }
        // Notification (nom du véhicule repris tel quel) et page d'appairage (version du boîtier, tension).
        assertEquals("Ma BMW · no answer: turn the ignition on", en("Ma BMW · pas de réponse : mettez le contact"))
        assertEquals("Ma BMW · looking for the ECU…", en("Ma BMW · recherche du calculateur…"))
        assertEquals("Ma BMW · adapter connected, ignition off", en("Ma BMW · boîtier connecté, contact coupé"))
        assertEquals("ELM327 v2.2 · 12,4 V · the car isn't answering: turn the ignition on", en("ELM327 v2.2 · 12,4 V · la voiture ne répond pas : mettez le contact"))
    }

    @Test
    fun pluriels() {
        assertEquals("Backup CarDeck.cdbak saved · 2 vehicles, 1 trip", en("Sauvegarde CarDeck.cdbak enregistrée · 2 véhicules, 1 trajet"))
        I18n.lang = Lang.Ru
        assertEquals("Резервная копия CarDeck.cdbak сохранена · автомобилей: 2, поездок: 1", tr("Sauvegarde CarDeck.cdbak enregistrée · 2 véhicules, 1 trajet"))
        // Nom choisi par l'utilisateur : repris tel quel.
        I18n.lang = Lang.Es
        assertEquals("¿Eliminar «Ma petite Clio»?", tr("Supprimer « Ma petite Clio » ?"))
        assertEquals("1 dispositivo(s) encontrado(s)", tr("1 appareil trouvé"))
    }

    @Test
    fun textesAssembles() {
        assertEquals("Engine · Ignition", en("Moteur · Allumage"))
        assertEquals("Misfire detected, cylinder 3", en("Raté d'allumage détecté, cylindre 3"))
        assertEquals("Fuel level sensor A: signal low", en("Capteur de niveau de carburant A : signal bas"))
    }

    /** Traduction attendue de [fr] dans chaque langue : en, de, ru, es. */
    private fun attendu(fr: String, vararg out: String) {
        for ((l, t) in Lang.entries.drop(1).zip(out)) { I18n.lang = l; assertEquals("${l.code} : $fr", t, tr(fr)) }
    }

    @Test
    fun phrasesEntieresAvecUnNom() {
        // Un nom ne se traduit pas : la phrase garde quand même sa ligne entière, elle n'est pas découpée sur « : » ou « , ».
        attendu(
            "Explorez Ma Swift : l'explorateur découvre tous ses calculateurs et tout ce qu'ils acceptent de donner, puis vous pouvez exporter les résultats. Voiture à l'arrêt, c'est le balayage complet ; voiture qui roule, c'est l'enregistrement en roulant.",
            "Explore Ma Swift: the explorer discovers all its ECUs and everything they are willing to share, then you can export the results. Car stationary, it's the full scan; car moving, it's the driving recording.",
            "Erkunde Ma Swift: der Explorer entdeckt alle Steuergeräte und alles, was sie preisgeben, danach kannst du die Ergebnisse exportieren. Auto im Stand, vollständiger Scan; Auto in Fahrt, Aufzeichnung während der Fahrt.",
            "Исследуйте Ma Swift: исследователь находит все блоки и всё, что они готовы сообщить, затем вы можете экспортировать результаты. На стоянке — полное сканирование, в движении — запись в движении.",
            "Explora Ma Swift: el explorador descubre todas sus centralitas y todo lo que aceptan dar, y luego puedes exportar los resultados. Con el coche parado, escaneo completo; en marcha, grabación en marcha.",
        )
        attendu(
            "Essayez la marque et le modèle seuls, ou choisissez « Other vehicle » : les données OBD2 standard fonctionnent sur toutes les voitures essence depuis 2001 et diesel depuis 2004.",
            "Try the brand and model only, or choose “Other vehicle”: standard OBD2 data works on all petrol cars since 2001 and diesel cars since 2004.",
            "Versuche nur Marke und Modell oder wähle „Other vehicle“: die Standard-OBD2-Daten funktionieren bei allen Benzinern ab 2001 und Dieseln ab 2004.",
            "Попробуйте только марку и модель или выберите «Other vehicle»: стандартные данные OBD2 работают на всех бензиновых автомобилях с 2001 г. и дизельных с 2004 г.",
            "Prueba solo con la marca y el modelo, o elige «Other vehicle»: los datos OBD2 estándar funcionan en todos los gasolina desde 2001 y diésel desde 2004.",
        )
        attendu(
            "Véhicule rétro-ingénié : données constructeur décodées par CarDeck, en plus des données OBD2 standard. ${SWIFT_SPORT_ZC33S.protocol}.",
            "Reverse-engineered vehicle: manufacturer data decoded by CarDeck, in addition to standard OBD2 data. ISO 15765-4 CAN 11-bit 500 kb/s.",
            "Reverse-Engineered-Fahrzeug: von CarDeck entschlüsselte Herstellerdaten zusätzlich zu den Standard-OBD2-Daten. ISO 15765-4 CAN 11 Bit 500 kb/s.",
            "Автомобиль с выполненным реверс-инжинирингом: данные производителя, расшифрованные CarDeck, в дополнение к стандартным данным OBD2. ISO 15765-4 CAN 11 бит 500 кбит/с.",
            "Vehículo con ingeniería inversa hecha: datos del fabricante descifrados por CarDeck, además de los datos OBD2 estándar. ISO 15765-4 CAN 11 bits 500 kb/s.",
        )
        attendu(
            "Constructeur : Tesla, absent de la liste. Choisissez « Other vehicle » : les données OBD2 standard fonctionneront.",
            "Manufacturer: Tesla, not in the list. Choose “Other vehicle”: standard OBD2 data will work.",
            "Hersteller: Tesla, nicht in der Liste. „Other vehicle“ wählen: die Standard-OBD2-Daten funktionieren.",
            "Производитель: Tesla, нет в списке. Выберите «Other vehicle»: стандартные данные OBD2 будут работать.",
            "Fabricante: Tesla, no está en la lista. Elige «Other vehicle»: los datos OBD2 estándar funcionarán.",
        )
        attendu(
            "Constructeur : Suzuki · année modèle ≈ 2019. Choisissez le modèle dans la liste (ceux de cette année sont en premier).",
            "Manufacturer: Suzuki · model year ≈ 2019. Choose the model from the list (those from that year come first).",
            "Hersteller: Suzuki · Modelljahr ≈ 2019. Wähle das Modell aus der Liste (die aus diesem Jahr stehen zuerst).",
            "Производитель: Suzuki · модельный год ≈ 2019. Выберите модель из списка (модели этого года идут первыми).",
            "Fabricante: Suzuki · año modelo ≈ 2019. Elige el modelo en la lista (los de ese año aparecen primero).",
        )
        // Notification : même avec un nom plus long que le reste de la phrase.
        for (name in listOf("Ma Swift", "Ma vieille voiture de tous les jours")) attendu(
            "$name · boîtier connecté, contact coupé",
            "$name · adapter connected, ignition off", "$name · Adapter verbunden, Zündung aus",
            "$name · адаптер подключён, зажигание выключено", "$name · adaptador conectado, contacto quitado",
        )
    }

    @Test
    fun terminaisonsDuPluriel() {
        // « motorisation{} » n'accepte qu'un « s » : la suite de la phrase n'est plus avalée, les années restent.
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            assertTrue(l.code, "2005" in tr("3 générations · 12 motorisations · Depuis 2005"))
        }
        // La ligne d'un modèle : ses deux parties sont traduites séparément, puis assemblées.
        attendu("3 générations · 12 motorisations", "3 generations · 12 engines", "3 Generation(en) · 12 Motorisierung(en)", "Поколений: 3 · двигателей: 12", "3 generación(es) · 12 motorización(es)")
        attendu("Depuis 2005", "Since 2005", "Seit 2005", "С 2005", "Desde 2005")
        attendu("1 calculateur a répondu sans code défaut.", "1 ECU answered without a fault code.", "1 Steuergerät hat ohne Fehlercode geantwortet.", "Блоков, ответивших без кодов: 1.", "1 centralita respondió sin código de avería.")
        attendu("3 calculateurs ont répondu sans code défaut.", "3 ECUs answered without a fault code.", "3 Steuergeräte haben ohne Fehlercode geantwortet.", "Блоков, ответивших без кодов: 3.", "3 centralitas respondieron sin código de avería.")
    }

    @Test
    fun phrasesDesDialogues() {
        attendu(
            "3 codes au dernier scan (Moteur, ABS / ESP, Calculateur 7A0).",
            "3 codes at the last scan (Engine, ABS / ESP, ECU 7A0).", "3 Code(s) beim letzten Scan (Motor, ABS / ESP, Steuergerät 7A0).",
            "Кодов при последнем сканировании: 3 (Двигатель, ABS / ESP, Блок 7A0).", "3 código(s) en el último escaneo (Motor, ABS / ESP, Centralita 7A0).",
        )
        attendu(
            "Le tracé et les données de ces trajets (12,4 km) seront définitivement supprimés.",
            "The route and data of these trips (12,4 km) will be permanently deleted.", "Strecke und Daten dieser Fahrten (12,4 km) werden endgültig gelöscht.",
            "Маршрут и данные этих поездок (12,4 км) будут удалены навсегда.", "El recorrido y los datos de estos trayectos (12,4 km) se eliminarán definitivamente.",
        )
        attendu("Exporter ces 3 trajets (tableur)", "Export these 3 trips (spreadsheet)", "Diese 3 Fahrten exportieren (Tabelle)", "Экспорт этих поездок: 3 (таблица)", "Exportar estos 3 trayectos (hoja de cálculo)")
        attendu("Pour « Ma Swift ». ", "For “Ma Swift”. ", "Für „Ma Swift“. ", "Для «Ma Swift». ", "Para «Ma Swift». ")
    }

    @Test
    fun bilanDUnEffacement() {
        fun bilan(l: Lang, cleared: List<String>, refused: List<Pair<String, Int?>>): String { I18n.lang = l; return ClearedCodes.summary(cleared, refused) }
        val done = listOf("moteur (OBD)", "Moteur")
        val refused = listOf("ABS / ESP" to 0x22, "Calculateur 7A0" to null)
        assertEquals("Codes effacés : moteur (OBD), Moteur · Refusé par ABS / ESP (conditions non remplies (contact mis, moteur arrêté ?)), Calculateur 7A0", bilan(Lang.Fr, done, refused))
        assertEquals("Codes cleared: engine (OBD), Engine · Refused by ABS / ESP (conditions not met (ignition on, engine off?)), ECU 7A0", bilan(Lang.En, done, refused))
        assertEquals("Codes gelöscht: Motor (OBD), Motor · Abgelehnt von ABS / ESP (Bedingungen nicht erfüllt (Zündung an, Motor aus?)), Steuergerät 7A0", bilan(Lang.De, done, refused))
        assertEquals("Коды стёрты: двигатель (OBD), Двигатель · Отказано: ABS / ESP (условия не выполнены (зажигание включено, двигатель заглушен?)), Блок 7A0", bilan(Lang.Ru, done, refused))
        assertEquals("Códigos borrados: motor (OBD), Motor · Rechazado por ABS / ESP (condiciones no cumplidas (¿contacto puesto, motor apagado?)), Centralita 7A0", bilan(Lang.Es, done, refused))
        assertEquals("Refused by ABS / ESP (refused by the module (code 0x55)) · ignition on, engine off", bilan(Lang.En, emptyList(), listOf("ABS / ESP" to 0x55)))
        assertEquals("Clearing refused: switch the ignition on, engine off", bilan(Lang.En, emptyList(), emptyList()))
        // Le message affiché repasse par la traduction : elle ne doit plus rien y changer. Tous les refus sont traduits.
        for (l in Lang.entries.drop(1)) for (nrc in 0x10..0x7F) {
            val s = bilan(l, done, listOf("Moteur" to nrc))
            assertEquals(s, tr(s))
            assertTrue("${l.code} $nrc : $s", !Regex("\\b(refus|non|module occupé|accès|clé|délai|échec|séquence|trop)\\b").containsMatchIn(s))
        }
    }

    @Test
    fun boutonsAIconeSeule() {
        // Le lecteur d'écran lit le libellé des boutons sans texte : chacun a sa ligne dans la table (le russe s'écrit autrement).
        I18n.lang = Lang.Ru
        val labels = File("src/main/java/com/cardeck/app").walk().filter { it.extension == "kt" }.flatMap { it.readLines() }
            .filter { "IconBtn(" in it || ".named(" in it }
            .flatMap { l -> Regex("\"([^\"$]+)\"").findAll(l.substring(maxOf(l.indexOf("IconBtn("), l.indexOf(".named(")))).map { it.groupValues[1] } }
            .filter { it.any(Char::isLetter) }.toSet()
        assertTrue("$labels", labels.containsAll(listOf("Retour", "Paramètres", "Fermer", "Effacer la recherche", "Tout sélectionner", "Réduire le panneau")))
        for (l in labels) assertTrue(l, tr(l).any { it in 'а'..'я' })
        attendu("Modifier Ma Swift", "Edit Ma Swift", "Ma Swift bearbeiten", "Изменить Ma Swift", "Editar Ma Swift")
        attendu("Supprimer Ma Swift", "Delete Ma Swift", "Ma Swift löschen", "Удалить Ma Swift", "Eliminar Ma Swift")
    }

    @Test
    fun partiesVariablesToutesReprises() {
        // Une partie variable absente d'une traduction disparaîtrait de l'écran (nom, nombre, années…) ; seul le « s » du pluriel peut l'être.
        val wrong = mutableListOf<String>()
        for (raw in File("src/main/assets/i18n/strings.tsv").readLines()) {
            val cols = raw.split('\t')
            if (raw.startsWith("#") || "{}" !in cols[0]) continue
            val parts = cols[0].split("{}")
            val needed = (1 until parts.size).filter { i -> parts[i - 1].let { it.isEmpty() || !it.last().isLetter() || it.endsWith("0x") } }
            for (c in 1..4) {
                val v = cols[c]
                val used = Regex("\\{(\\d)\\}").findAll(v).map { it.groupValues[1].toInt() }.toSet()
                if (if (used.isEmpty()) v.split("{}").size != parts.size else !used.containsAll(needed)) wrong += "${cols[0]} -> $v"
            }
        }
        assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
    }

    @Test
    fun tousLesCodesDefautTraduits() {
        val titles = File("src/main/resources/dtc_p0.txt").readLines().filter { it.isNotBlank() }.map { it.split('|')[1] }
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            val missing = titles.filter { tr(it) == it }
            assertTrue("${l.code} : ${missing.size} titres non traduits, ex. ${missing.take(5)}", missing.isEmpty())
            // Aucun morceau resté en français (repéré par ses mots courants).
            val mixed = titles.map { tr(it) }.filter { Regex("\\b(signal bas|circuit de|défaut|capteur)\\b", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            assertTrue("${l.code} : ${mixed.take(5)}", mixed.isEmpty())
        }
    }

    @Test
    fun codesGeneriquesMultilinguesTraduits() {
        DtcCatalog.info("P0000") // charge la base (et ses traductions)
        val rows = File("src/main/resources/dtc_generic.txt").readLines().filter { it.isNotBlank() }.map { it.split('|') }
        assertTrue(rows.size > 8000)
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            // Chaque titre est traduit (par strings.tsv s'il y figure déjà, sinon par la base).
            val wrong = rows.filter { r -> tr(r[3]) == r[3] }
            assertTrue("${l.code} : ${wrong.size} titres, ex. ${wrong.take(3).map { it[0] }}", wrong.isEmpty())
            val text = rows.joinToString("\n") { tr(it[3]) }
            assertTrue("${l.code} : texte français restant", !Regex("\\b(signal bas|circuit de|défaut|capteur|calculateur|plage)\\b").containsMatchIn(text))
            assertTrue("${l.code} : # restant", '#' !in text)
        }
    }

    @Test
    fun codesSuzukiTraduits() {
        val infos = DtcBrands.all("Suzuki")
        assertEquals(471, infos.size)
        assertTrue(infos.all { it.desc != null })
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            for (i in infos) for (t in listOfNotNull(i.title, i.desc) + i.causes + i.recos)
                assertTrue("${l.code} ${i.code} : $t", tr(t) != t)
        }
        I18n.lang = Lang.Fr
    }

    @Test
    fun codesParMarque() {
        assertEquals("Capteur de courant de la batterie : caractéristiques anormales", DtcCatalog.info("P0A5A", "SUZUKI").title)
        assertTrue(DtcCatalog.info("P0A5A", "Peugeot").title != DtcCatalog.info("P0A5A", "Suzuki").title)
        assertEquals(DtcCatalog.info("P0A5A").title, DtcCatalog.info("P0A5A", null).title)
        assertTrue(DtcCatalog.info("B1A30", "Suzuki").known)
        assertEquals("Électrovanne de la wastegate (WGV) : court-circuit à la masse", DtcCatalog.info("P0245", "Suzuki").title)
        assertEquals(Severity.Crit, DtcCatalog.info("B1060", "Suzuki").sev)
        assertTrue(DtcCatalog.info("P0245", "Suzuki").desc!!.endsWith("Détection en 1 cycle de conduite, voyant moteur allumé."))
        val all = DtcCatalog.all("Suzuki")
        assertEquals(1, all.count { it.code == "P0A5A" })
        assertEquals("Capteur de courant de la batterie : caractéristiques anormales", all.first { it.code == "P0A5A" }.title)
    }

    @Test
    fun codesDetaillesTraduits() {
        val info = DtcCatalog.info("P0420")
        I18n.lang = Lang.En
        assertTrue(tr(info.title) != info.title)
        assertTrue(info.causes.all { tr(it) != it })
        assertTrue(info.recos.all { tr(it) != it })
        assertTrue(tr(info.sys.label) != info.sys.label)
    }

    @Test
    fun messagesDuServeurSmbTraduits() {
        fun api(st: com.hierynomus.mserref.NtStatus) = com.hierynomus.mssmb2.SMBApiException(st.value, com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_SESSION_SETUP, null)
        val fr = listOf(
            SmbBackup.describe(api(com.hierynomus.mserref.NtStatus.STATUS_LOGON_FAILURE)),
            SmbBackup.describe(api(com.hierynomus.mserref.NtStatus.STATUS_BAD_NETWORK_NAME)),
            SmbBackup.describe(api(com.hierynomus.mserref.NtStatus.STATUS_ACCESS_DENIED)),
            SmbBackup.describe(api(com.hierynomus.mserref.NtStatus.STATUS_DISK_FULL)),
            SmbBackup.describe(java.net.UnknownHostException("nas")),
            SmbBackup.describe(java.net.ConnectException("refused")),
            SmbBackup.describe(java.net.SocketTimeoutException()),
            SmbServer.problem("", null, "P", "", "u")!!, SmbServer.problem("nas", 0, "P", "", "u")!!, SmbServer.problem("nas", null, "", "", "u")!!,
            SmbServer.problem("nas", null, "P", "..", "u")!!, SmbServer.problem("nas", null, "P", "", "")!!,
            "Connexion réussie. 3 sauvegardes sur le serveur.", "Connexion réussie. 1 sauvegarde sur le serveur.",
            "Sauvegarde envoyée sur le serveur · 2 véhicules, 1 trajet",
        )
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            val missing = fr.filter { tr(it) == it }
            assertTrue("${l.code} : $missing", missing.isEmpty())
        }
        // Phrases assemblées : le préfixe et le message du serveur sont traduits séparément.
        assertEquals("Backup to the server failed: Access denied: this account is not allowed to write to this folder",
            en("Sauvegarde sur le serveur impossible : Accès refusé : ce compte n'a pas le droit d'écrire dans ce dossier"))
        assertEquals("Server saved: \\\\nas\\Partage", en("Serveur enregistré : \\\\nas\\Partage"))
        assertEquals("Connection successful. 3 backup(s) on the server.", en("Connexion réussie. 3 sauvegardes sur le serveur."))
    }

    @Test
    fun textesVouvoyesTraduits() {
        val fr = listOf(
            "Sélectionnez un 2e trajet pour fusionner", "Choisissez une autre période pour retrouver vos trajets.",
            "Connectez le boîtier OBD2 pour vérifier.", "Celles de votre fond d'écran (Material You), ou une palette fixe",
            "Au moment de sauvegarder, vous choisissez la protection : chiffrée avec votre clé, ou aucune.",
            "Mettez le contact. CarDeck interroge le véhicule pour savoir quelles données il fournit.",
            "Content de vous revoir. On démarre ?", "Autre véhicule", "Pistes de décodage en roulant", "Performances", "400 m départ arrêté", "Freinage de 100 à 0 km/h", "Prêt : freinez à fond, le chrono part sous 100 km/h",
            "Passez sous 50 km/h pour lancer un essai", "Dépassez 100 km/h pour lancer un essai", "12 °C dehors · admission 25 °C · 101 kPa · SP98", "Prêt : accélérez à fond, le chrono part tout seul",
            "Essai abandonné : Accélération interrompue", "203 km/h au passage des 400 m", "Seulement 3,5 mesures par seconde : chrono peu précis", "Modifier le véhicule", "Changer de modèle", "Changer de boîtier", "Dissocier le boîtier ?", "Modèle modifié",
            "Ma Swift n'aura plus de boîtier OBD2 : plus de connexion ni d'enregistrement automatique des trajets tant qu'un autre n'est pas associé.",
            "Explorez Ma Swift : l'explorateur découvre tous ses calculateurs et tout ce qu'ils acceptent de donner, puis vous pouvez exporter les résultats. Voiture à l'arrêt, c'est le balayage complet ; voiture qui roule, c'est l'enregistrement en roulant.",
            "🔎 route/2026-11-26_10-27 : 12 piste(s) de décodage (PISTES.md)", "ℹ️ Ligne K 0x03 : réveil à 0x03, messages à 0x28, réponses de 0x28",
            "Recherche de l'adresse des messages de 0x03 · 0x28 (1/20)",
            "Le dossier n'est plus accessible : choisissez-le à nouveau", "Création de la clé interrompue : relancez-la",
            "Enregistrement de la clé impossible sur ce téléphone", "Enregistrement du fichier-clé impossible : Enregistrement de la clé impossible",
        ) + com.cardeck.app.screens.PORT_SPOTS.flatMap { listOf(it.title, it.text) } + listOf(
            "Où est la prise OBD2 ?", "Prise trapézoïdale à 16 broches, à portée du conducteur",
            "La prise : un trapèze à 16 broches sur deux rangées. Le boîtier n'entre que dans un sens.",
            "Habitacle : volant à gauche, emplacements possibles de la prise numérotés de 1 à 4",
        )
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            val missing = fr.filter { tr(it) == it }
            assertTrue("${l.code} : $missing", missing.isEmpty())
        }
    }

    @Test
    fun langueDuTelephone() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY); assertEquals(Lang.De, Lang.system())
            java.util.Locale.setDefault(java.util.Locale.JAPAN); assertEquals(Lang.En, Lang.system())
            java.util.Locale.setDefault(java.util.Locale.FRANCE); assertEquals(Lang.Fr, Lang.system())
        } finally { java.util.Locale.setDefault(saved) }
    }
}
