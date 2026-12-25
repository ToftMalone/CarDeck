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
