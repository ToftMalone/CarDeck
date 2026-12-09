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
    fun explorateurHyundaiKia() {
        assertEquals("Known Hyundai / Kia ECUs", en("Calculateurs Hyundai / Kia connus"))
        assertEquals("Known Hyundai / Kia addresses · 0x7E0 · 1/19", en("Adresses Hyundai / Kia connues · 0x7E0 · 1/19"))
        assertEquals("🟢 0x7E0 → 0x7E8 · Engine · KWP", en("🟢 0x7E0 → 0x7E8 · Moteur · KWP"))
        assertEquals("🟢 0x7C6 → 0x7CE · Instrument cluster · UDS", en("🟢 0x7C6 → 0x7CE · Combiné d'instruments · UDS"))
        assertEquals("🟢 0x7E2 → 0x7EA · Known Hyundai / Kia address · UDS", en("🟢 0x7E2 → 0x7EA · Adresse connue Hyundai / Kia · UDS"))
        assertEquals("── 7E0 · known Hyundai / Kia blocks and identifiers", en("── 7E0 · blocs et identifiants connus Hyundai / Kia"))
        assertEquals("✔ 2 ECU(s) at Hyundai / Kia addresses", en("✔ 2 calculateur(s) aux adresses Hyundai / Kia"))
        assertEquals("📐 Engine speed: 567 rpm (OBD: 567 rpm)", en("📐 Régime : 567 tr/min (OBD : 567 tr/min)"))
        assertEquals("📐 Target idle speed: 970 rpm", en("📐 Régime de ralenti visé : 970 tr/min"))
        assertEquals("📐 Manifold pressure (MAP): 65,8 kPa (OBD: 66,0 kPa)", en("📐 Pression collecteur (MAP) : 65,8 kPa (OBD : 66,0 kPa)"))
        assertEquals("📐 Oil temp.: 116,3 °C", en("📐 Temp. huile : 116,3 °C"))
        assertEquals("🎯 Mileage: 3 lead(s)", en("🎯 Kilométrage : 3 piste(s)"))
        assertEquals("📐 7C6:2101 · byte(s) 4-6 · 3 bytes, most significant first → 87 412,0 km", en("📐 7C6:2101 · octet(s) 4-6 · 3 octets, poids fort en tête → 87 412,0 km"))
        assertEquals("✅ Oil temperature in standard OBD: 82,0 °C", en("✅ Température d'huile en OBD standard : 82,0 °C"))
        assertEquals("⚠️ 0x7E1: answer never ends, address skipped", en("⚠️ 0x7E1 : pas de fin de réponse, adresse passée"))
        assertEquals("📐 Front left wheel: 15 km/h (OBD: 15 km/h)", en("📐 Roue avant gauche : 15 km/h (OBD : 15 km/h)"))
        assertEquals("📐 Engine speed: 779 rpm (bus 0x316)", en("📐 Régime : 779 tr/min (bus 0x316)"))
        assertEquals("📐 Gear engaged: 3", en("📐 Rapport engagé : 3"))
        assertEquals("📐 Instantaneous consumption: 3,69 L/h (bus 0x545)", en("📐 Consommation instantanée : 3,69 L/h (bus 0x545)"))
        assertEquals("📐 Accelerator pedal: 25 % (bus 0x329)", en("📐 Pédale d'accélérateur : 25 % (bus 0x329)"))
        assertEquals("📐 Wheel 2: 50,1 km/h (bus 0x580)", en("📐 Roue 2 : 50,1 km/h (bus 0x580)"))
        assertEquals("📐 Ignition advance: 9,4 ° (bus 0x260)", en("📐 Avance à l'allumage : 9,4 ° (bus 0x260)"))
        assertEquals("📐 Time since start: 202 s (OBD: 203 s)", en("📐 Temps depuis le démarrage : 202 s (OBD : 203 s)"))
        I18n.lang = Lang.Ru
        assertEquals("📐 Обороты: 567 об/мин (OBD: 567 об/мин)", tr("📐 Régime : 567 tr/min (OBD : 567 tr/min)"))
        assertEquals("📐 Заднее правое колесо: 15 км/ч (OBD: 15 км/ч)", tr("📐 Roue arrière droite : 15 km/h (OBD : 15 km/h)"))
        I18n.lang = Lang.De
        assertEquals("📐 Kühlmitteltemp.: 86,3 °C (Bus 0x329)", tr("📐 Temp. liquide : 86,3 °C (bus 0x329)"))
        // Toutes les lignes de l'étape, dans toutes les langues.
        val fr = listOf(
            "Calculateurs Hyundai / Kia connus", "Adresses Hyundai / Kia connues · 0x7D1 · 2/19", "🟢 0x7D4 → 0x7DC · Direction assistée · KWP",
            "🟢 0x770 → 0x778 · Habitacle · UDS", "🟢 0x7B3 → 0x7BB · Climatisation · UDS", "── 7D1 · blocs et identifiants connus Hyundai / Kia",
            "✔ 1 calculateur(s) aux adresses Hyundai / Kia", "📐 Temp. admission : 42,8 °C (OBD : 42,0 °C)", "📐 Roue avant droite : 0 km/h (OBD : 0 km/h)",
            "📐 Roue arrière gauche : 0 km/h", "📐 Régime de ralenti visé : 870 tr/min", "📐 Vitesse : 50 km/h (bus 0x316)",
        )
        for (l in Lang.entries.drop(1)) {
            I18n.lang = l
            val missing = fr.filter { tr(it) == it || tr(it).contains(Regex("connu|Roue|ralenti|calculateur|Habitacle|Direction|Vitesse|tr/min|admission :")) }
            assertTrue("${l.code} : $missing", missing.isEmpty())
        }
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
            "Sauvegarde interrompue : relancez-la", "Création de la clé interrompue : relancez-la",
            "Enregistrement de la clé impossible sur ce téléphone", "Enregistrement du fichier-clé impossible : Enregistrement de la clé impossible",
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
