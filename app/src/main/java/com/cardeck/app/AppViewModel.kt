package com.cardeck.app

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cardeck.app.data.AdapterConfig
import com.cardeck.app.data.VehicleTemplate
import com.cardeck.app.obd.Elm327
import com.cardeck.app.obd.ObdManager
import com.cardeck.app.obd.ObdUser
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.Prefs
import com.cardeck.app.explorer.ExplorerUi
import com.cardeck.app.service.TripService
import com.cardeck.app.ui.Palette
import com.cardeck.app.ui.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface Screen {
    data object Welcome : Screen
    data object AddVehicle : Screen
    data object Pair : Screen
    data object Home : Screen
    data object Dash : Screen
    data object Diag : Screen
    data class Dtc(val code: String) : Screen
    data object Trips : Screen
    data class Trip(val id: Long) : Screen
    data object Settings : Screen
    data object ObdData : Screen
    data object Changelog : Screen
    data object About : Screen
    data object Explorer : Screen
    data object Perf : Screen
    /** Commandes OBD tapées à la main. */
    data object Terminal : Screen
    /** Où trouver la prise OBD2 de la voiture. */
    data object PortGuide : Screen
    /** Modification d'un véhicule du garage : nom, immatriculation, année, modèle et boîtier OBD2. */
    data class EditVehicle(val id: Long) : Screen
    /** Choix d'un autre modèle pour un véhicule du garage (même sélecteur que pour un nouveau véhicule). */
    data class ChangeModel(val id: Long) : Screen
}

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val ctx = app
    private val prefs = Prefs(app)
    val repo = app.cardeck.repo
    val obd = app.cardeck.obd

    // ---- Navigation ----
    var onboarded by mutableStateOf(prefs.onboarded && repo.vehicles.value.isNotEmpty())
        private set
    val stack = mutableStateListOf<Screen>(if (onboarded) Screen.Home else Screen.Welcome)
    val screen: Screen get() = stack.last()

    init {
        // Onboarding interrompu : on repart d'un garage vide.
        if (!onboarded) repo.vehicles.value.forEach { repo.deleteVehicle(it.id) }
        // Base de codes défaut (plus de 9 000 codes et leurs traductions) chargée en arrière-plan, pas au premier affichage.
        viewModelScope.launch(Dispatchers.IO) { com.cardeck.app.data.DtcCatalog.all }
    }

    /** Ouvre une page. Déjà affichée (deux touches rapides) : pas une deuxième fois, il faudrait sinon deux retours pour la quitter. */
    fun go(s: Screen) {
        if (s == Screen.Pair) obd.pairing = true
        if (stack.lastOrNull() != s) stack.add(s)
    }

    /** Défilement de l'accueil, gardé d'une visite à l'autre (les pages rentrent dans leur carte au retour). */
    val homeScroll = androidx.compose.foundation.ScrollState(0)



    /** @return true si le retour a été consommé. */
    fun back(): Boolean {
        if (stack.size > 1) {
            // On quitte la création d'un profil : la lecture du VIN n'a plus d'objet.
            if (stack.last() == Screen.AddVehicle) clearVin()
            stack.removeAt(stack.lastIndex)
            return true
        }
        return false
    }

    // ---- Accueil ----
    /** Message d'accueil (un nouveau à chaque lancement). */
    var greeting by mutableStateOf("")
        private set

    fun newGreeting() {
        val all = com.cardeck.app.data.Greetings.all(ctx)
        val i = com.cardeck.app.data.Greetings.pick(all.size, prefs.lastGreeting)
        prefs.lastGreeting = i
        greeting = all[i]
    }

    // ---- Mises à jour (releases GitHub) ----
    /** Releases publiées (null = pas encore vérifié). */
    var releases by mutableStateOf<List<com.cardeck.app.data.Release>?>(null)
        private set
    var updateChecking by mutableStateOf(false)
        private set
    var updateError by mutableStateOf<String?>(null)
        private set
    /** Avancement du téléchargement (null = aucun en cours). */
    var updateProgress by mutableStateOf<Float?>(null)
        private set
    /** Proposition affichée au lancement (masquée par « Plus tard » jusqu'au prochain lancement), puis suivi du téléchargement. */
    var updatePrompt by mutableStateOf(false)
    /** Échec du téléchargement ou de l'installation, affiché dans la fenêtre et dans Paramètres. */
    var updateFailure by mutableStateOf<String?>(null)
        private set
    /** L'APK est prêt, mais un trajet est en cours : l'installation, qui arrête CarDeck, attend sa fin. */
    var updateWaiting by mutableStateOf(false)
        private set
    /** APK vérifié dont l'installation est demandée et pas encore ouverte. */
    private var updateReady: Pair<java.io.File, com.cardeck.app.data.Release>? = null
    private var installJob: Job? = null
    /** CarDeck est affichée : Android bloque, sans rien signaler, un écran ouvert depuis l'arrière-plan. */
    private var foreground = false

    /** Version plus récente que celle installée, avec un APK à télécharger. */
    val update: com.cardeck.app.data.Release?
        get() = releases?.firstOrNull { it.apkUrl != null && com.cardeck.app.data.Updater.compare(it.version, BuildConfig.VERSION_NAME) > 0 }

    fun checkUpdate(prompt: Boolean = false) {
        if (updateChecking) return
        updateChecking = true
        updateError = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.Updater.releases() } }
            r.onSuccess { releases = it }.onFailure { updateError = it.message ?: "Vérification impossible" }
            updateChecking = false
            if (prompt && update != null) updatePrompt = true
        }
    }

    fun installUpdate() {
        val u = update ?: return
        if (updateReady != null) { openInstaller(); return }
        if (updateProgress != null) return
        updateFailure = null
        updateProgress = 0f
        viewModelScope.launch {
            val f = withContext(Dispatchers.IO) {
                runCatching {
                    com.cardeck.app.data.Updater.cached(ctx, u)
                        ?: com.cardeck.app.data.Updater.download(ctx, u) { p -> viewModelScope.launch { updateProgress = p } }
                            .also { com.cardeck.app.data.Updater.verify(ctx, it, u) }
                }
            }
            updateProgress = null
            f.onSuccess { updateReady = it to u; openInstaller() }.onFailure { updateFailed(it.message ?: "Téléchargement impossible") }
        }
    }

    private fun updateFailed(msg: String) {
        updateFailure = msg
        if (!updatePrompt) showSnack(msg)
    }

    /**
     * Ouvre l'installeur d'Android sur l'APK prêt. L'installation arrête CarDeck : jamais pendant un trajet, dont la suite ne
     * serait pas enregistrée. Appli à l'arrière-plan : repris au retour ([onForeground]).
     */
    private fun openInstaller() {
        if (installJob?.isActive == true) return
        installJob = viewModelScope.launch {
            val (apk, release) = updateReady ?: return@launch
            while (true) {
                updateWaiting = TripService.busy
                if (updateWaiting) { delay(2_000); continue }
                if (!foreground) return@launch
                // Le fichier a pu attendre longtemps : vérifié à nouveau juste avant d'être installé.
                val ok = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.Updater.verify(ctx, apk, release) } }
                if (ok.isFailure) { updateReady = null; updateFailed(ok.exceptionOrNull()?.message ?: "Téléchargement impossible"); return@launch }
                if (!TripService.busy && foreground) break
            }
            updateReady = null
            runCatching { com.cardeck.app.data.Updater.install(ctx, apk) }
                .onSuccess { updatePrompt = false }.onFailure { updateFailed("Installation impossible : ${it.message}") }
        }
    }

    /** Renonce à l'installation en attente ; l'APK téléchargé est gardé pour la prochaine fois. */
    fun cancelInstall() {
        installJob?.cancel()
        updateReady = null
        updateWaiting = false
        updatePrompt = false
    }

    /** CarDeck passe au premier plan ou le quitte. */
    fun onForeground(on: Boolean) {
        foreground = on
        if (on && updateReady != null) openInstaller()
    }

    // ---- Apparence ----
    var themeMode by mutableStateOf(prefs.themeMode)
        private set
    var palette by mutableStateOf(prefs.palette)
        private set

    var dashSport by mutableStateOf(prefs.dashMode == "sport")
        private set

    fun updateDashSport(sport: Boolean) { dashSport = sport; prefs.dashMode = if (sport) "sport" else "standard" }

    fun updateThemeMode(m: ThemeMode) { themeMode = m; prefs.themeMode = m }
    fun updatePalette(p: Palette) { palette = p; prefs.palette = p }

    // ---- Profils de véhicule ----
    /** Véhicule en cours d'appairage (création de profil ou changement de boîtier). */
    var pairVehicleId by mutableStateOf<Long?>(null)
        private set

    fun createVehicle(templateId: String, nickname: String, plate: String, year: String) {
        if (screen != Screen.AddVehicle) return // deuxième appui sur « Continuer », pendant la transition
        val id = repo.addVehicle(templateId, nickname, plate, year)
        repo.select(id)
        pairVehicleId = id
        // Boîtier déjà utilisé pour lire le VIN : inutile de l'appairer une deuxième fois.
        val adapter = vinAdapter
        if (adapter != null) {
            val vin = vinResult?.vin
            clearVin()
            finishPairing(adapter, vin)
            return
        }
        // Hors onboarding, le retour depuis l'appairage ne doit pas recréer le profil.
        if (onboarded) stack.remove(Screen.AddVehicle)
        go(Screen.Pair)
    }

    /** Nom proposé pour un nouveau profil : « Swift Sport », puis « Swift Sport 2 »… */
    fun defaultName(t: VehicleTemplate): String {
        val n = repo.vehicles.value.count { it.templateId == t.id }
        return if (n == 0) t.model else "${t.model} ${n + 1}"
    }

    fun pairActive() {
        pairVehicleId = repo.active?.id ?: return
        go(Screen.Pair)
    }

    /** Associe un (autre) boîtier OBD2 à un véhicule du garage ; l'appairage revient ensuite à la page d'où il est parti. */
    fun pairFor(vehicleId: Long) {
        pairVehicleId = vehicleId
        go(Screen.Pair)
    }

    /** Liaison en cours avec le boîtier du véhicule actif [vehicleId] : coupée, pour repartir avec ses nouveaux réglages. */
    private fun dropLinkOf(vehicleId: Long) {
        if (repo.active?.id != vehicleId) return
        // Le suivi a pu déjà la refaire avec les nouveaux réglages : elle est alors gardée.
        viewModelScope.launch(Dispatchers.IO) { obd.disconnect { repo.active?.let { obd.linkedTo(it) } != true } }
    }

    /** Retire le boîtier OBD2 associé à un véhicule (la liaison en cours est coupée). */
    fun unpair(vehicleId: Long) {
        repo.clearAdapter(vehicleId)
        dropLinkOf(vehicleId)
        showSnack("Boîtier dissocié")
    }

    /** Nouveau modèle pour un véhicule : trajets, diagnostics et boîtier sont gardés ; la liaison repart avec le nouveau profil. */
    fun changeModel(vehicleId: Long, templateId: String) {
        val before = repo.vehicles.value.find { it.id == vehicleId }?.templateId
        if (before != templateId) {
            repo.setTemplate(vehicleId, templateId)
            dropLinkOf(vehicleId)
            TripService.start(ctx)
            showSnack("Modèle modifié")
        }
        stack.removeAll { it is Screen.ChangeModel }
        if (stack.isEmpty()) stack.add(Screen.Home)
    }

    /** État de la page d'appairage, gardé ici : la page est recréée à la rotation et retirée pendant le guide de la prise. */
    private var pairSession: com.cardeck.app.screens.PairSession? = null

    /** Appairage de cette [visit] de la page : le même à chaque retour, un nouveau à la visite suivante. */
    fun pairSession(visit: Long): com.cardeck.app.screens.PairSession {
        pairSession?.let { if (it.visit == visit) return it else it.attempt?.cancel() }
        return com.cardeck.app.screens.PairSession(visit).also { pairSession = it }
    }

    /** La page d'appairage est fermée pour de bon : l'essai en cours s'arrête. */
    fun closePairSession(s: com.cardeck.app.screens.PairSession) {
        s.attempt?.cancel()
        if (pairSession === s) { pairSession = null; obd.pairing = false }
    }

    private var shown = false

    /**
     * CarDeck passe à l'écran ou en arrière-plan (une rotation ne compte pas). Page d'appairage restée ouverte : en arrière-plan,
     * le suivi des trajets reprend la main ; au retour, l'appairage la reprend, sauf si un trajet est en cours.
     */
    fun appShown(on: Boolean) {
        shown = on
        if (Screen.Pair !in stack) return
        if (!on) hidePairing()
        else if (!TripService.recording) {
            obd.pairing = true
            freeBle()
        }
    }

    /**
     * Page d'appairage à l'écran : un boîtier BLE encore connecté n'émet plus d'annonces et manquerait à la liste. Il est
     * libéré, sauf si c'est celui que cette page vient de connecter.
     */
    fun freeBle() {
        val s = pairSession ?: return
        if (!s.connecting && s.connected == null) viewModelScope.launch(Dispatchers.IO) { obd.releaseBle() }
    }

    /** Fin d'un essai de connexion de l'appairage : si CarDeck a été quittée entre-temps, le suivi des trajets reprend. */
    fun pairAttemptDone() { if (!shown && Screen.Pair in stack) hidePairing() }

    private fun hidePairing() {
        val s = pairSession
        when (s?.whenHidden(vinPairing)) {
            com.cardeck.app.screens.PairSession.Hidden.Wait -> {}
            com.cardeck.app.screens.PairSession.Hidden.Link -> finishPairing(s.connected, s.vin)
            else -> obd.pairing = false
        }
    }

    /** Fin de l'appairage ; [adapter] null = « plus tard ». */
    fun finishPairing(adapter: AdapterConfig?, vin: String?) {
        val id = pairVehicleId
        if (id != null && adapter != null) repo.setAdapter(id, adapter, vin)
        obd.pairing = false
        if (!onboarded) {
            prefs.onboarded = true
            onboarded = true
            stack.clear()
            stack.add(Screen.Home)
        } else {
            stack.removeAll { it == Screen.Pair || it == Screen.AddVehicle }
            if (stack.isEmpty()) stack.add(Screen.Home)
        }
        TripService.start(ctx)
    }

    /** Retour depuis l'appairage pendant l'onboarding : le profil à peine créé est abandonné. */
    fun cancelOnboardingPair() {
        obd.pairing = false
        pairVehicleId?.let { repo.deleteVehicle(it) }
        pairVehicleId = null
        back()
    }

    // ---- Reconnaissance du véhicule par son VIN ----
    /** L'écran d'appairage sert à lire le VIN (avant la création du profil). */
    var vinPairing by mutableStateOf(false)
        private set

    /** Boîtier utilisé pour lire le VIN : il sera associé au nouveau profil. */
    private var vinAdapter: AdapterConfig? = null

    /** Résultat de la lecture : null tant qu'elle n'a pas eu lieu. */
    var vinResult by mutableStateOf<com.cardeck.app.data.VinInfo?>(null)
        private set

    /** Lecture faite mais aucun VIN exploitable (contact coupé, VIN absent ou illisible). */
    var vinFailed by mutableStateOf(false)
        private set

    var vinBusy by mutableStateOf(false)
        private set

    /** Numéro de la dernière lecture demandée : le résultat d'une lecture abandonnée ne s'applique pas au véhicule suivant. */
    @Volatile private var vinRequest = 0

    /** Profil déjà au garage portant ce VIN, s'il existe. */
    val vinExisting: com.cardeck.app.data.VehicleProfile?
        get() = vinResult?.let { r -> repo.vehicles.value.firstOrNull { it.vin.equals(r.vin, ignoreCase = true) } }

    /**
     * « Je ne connais pas le modèle de ma voiture » : lit le VIN avec le boîtier. Si un boîtier est déjà connecté on
     * l'utilise tout de suite, sinon on ouvre l'appairage (le profil n'existe pas encore).
     */
    fun detectVin() {
        if (vinBusy) return
        val connected = (obd.state.value as? com.cardeck.app.obd.ObdState.Connected)?.adapter
        if (connected == null) {
            vinPairing = true
            pairVehicleId = null
            go(Screen.Pair)
            return
        }
        vinBusy = true
        val mine = ++vinRequest
        viewModelScope.launch {
            // Lecture abandonnée (retour) : elle n'est pas coupée au milieu d'un échange avec le boîtier, mais son résultat est ignoré.
            val r = withContext(Dispatchers.IO) { obd.useNow(ObdUser.Diagnostic) { e -> if (mine == vinRequest && e.probe()) e.vin() else null } }
            if (mine != vinRequest) return@launch
            vinBusy = false
            when (r) {
                is ObdManager.Now.Busy -> showSnack(r.reason)
                is ObdManager.Now.Done -> { vinAdapter = connected; applyVin(r.value) }
            }
        }
    }

    /** Heure de la dernière lecture du VIN : distingue une nouvelle lecture, même identique, d'un écran recréé. */
    var vinReadAt by androidx.compose.runtime.mutableLongStateOf(0L)
        private set

    private fun applyVin(raw: String?) {
        val info = raw?.let { com.cardeck.app.data.Vin.decode(it) }
        vinResult = info
        vinReadAt = System.currentTimeMillis()
        vinFailed = info == null
    }

    /** Fin de l'appairage en mode VIN : retour à la liste des véhicules avec le résultat. */
    fun finishVinPairing(adapter: AdapterConfig?, vin: String?) {
        obd.pairing = false
        vinPairing = false
        vinAdapter = adapter
        applyVin(vin)
        stack.removeAll { it == Screen.Pair }
    }

    fun cancelVinPairing() {
        obd.pairing = false
        vinPairing = false
        back()
    }

    fun clearVin() {
        vinRequest++
        vinResult = null; vinFailed = false; vinAdapter = null; vinBusy = false
    }

    // ---- Suppression d'un véhicule ou d'un trajet ----
    /** Suppression en cours : sa fenêtre reste ouverte, boutons bloqués. */
    var deleting by mutableStateOf(false)
        private set

    /** Suppression refusée ou ratée, affichée dans la fenêtre de confirmation. */
    var deleteError by mutableStateOf<String?>(null)
        private set

    fun clearDeleteError() { deleteError = null }

    /**
     * Supprime un véhicule et tout ce qui lui est propre : trajets, diagnostics, réglages, découvertes de l'explorateur et
     * journal du diagnostic. Hors du fil principal : des mois de trajets demandent plusieurs secondes.
     */
    fun deleteVehicle(id: Long) {
        if (deleting) return
        deleteError = carBusyMessage(scanning, clearing, explorer.running || obd.exploring)
            ?: if (TripService.recording) "Trajet en cours : supprimez ce véhicule une fois le moteur arrêté" else null
        if (deleteError != null) return
        deleting = true
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    repo.deleteVehicle(id)
                    runCatching { explorerFolders.delete(id); scanLogFile(id).delete() }
                }
            }
            deleting = false
            r.onFailure { deleteError = "Suppression impossible : ${it.message}" }
            if (repo.vehicles.value.isEmpty()) {
                prefs.onboarded = false
                onboarded = false
                stack.clear()
                stack.add(Screen.Welcome)
            }
        }
    }

    /** Supprime un trajet depuis sa page, puis la quitte. */
    fun deleteTrip(id: Long) {
        if (deleting) return
        deleting = true
        deleteError = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { repo.deleteTrip(id) } }
            deleting = false
            r.onSuccess {
                stack.removeAll { it == Screen.Trip(id) }
                if (stack.isEmpty()) stack.add(Screen.Home)
            }.onFailure { deleteError = "Suppression impossible : ${it.message}" }
        }
    }

    private var connectJob: Job? = null

    /** « Se connecter » : le suivi, seul maître de la liaison, essaie aussitôt ; la raison d'un échec est affichée. */
    fun connectNow() {
        val a = repo.active?.adapter ?: return
        obd.users.value.firstOrNull()?.let { showSnack(it.refusal); return }
        if (a.transport != com.cardeck.app.data.Transport.Wifi && !Perms.bluetoothOk(ctx)) {
            showSnack("CarDeck n'a pas l'autorisation d'utiliser le Bluetooth")
            return
        }
        val before = obd.attempts.value.count
        TripService.start(ctx)
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            val tried = withTimeoutOrNull(60_000) { obd.attempts.first { it.count != before } }
            // Aucun essai en une minute (suivi refusé par Android…) : dit aussi, sauf si la liaison est là.
            val why = if (tried != null) tried.error else "Connexion impossible".takeIf { obd.state.value !is com.cardeck.app.obd.ObdState.Connected }
            if (why != null) showSnack(why)
        }
    }

    // ---- Diagnostic ----
    var scanning by mutableStateOf(false)
        private set
    var scanStep by mutableIntStateOf(0)
        private set
    var filter by mutableStateOf("all")
    var query by mutableStateOf("")

    /** Niveau du diagnostic : complet (tous les calculateurs) ou simple (codes OBD classiques, quelques secondes). */
    var diagFull by mutableStateOf(prefs.diagFull)
        private set

    fun updateDiagFull(v: Boolean) { diagFull = v; prefs.diagFull = v }

    private val stepsSimple = listOf("Préparation du boîtier", "Codes mémorisés", "Codes en attente", "Codes permanents", "Calculateur moteur", "Données figées")
    private val stepsFull = stepsSimple + listOf("Recherche des calculateurs", "Codes de chaque calculateur")

    /** Étapes du scan en cours. */
    var scanSteps by mutableStateOf(stepsFull)
        private set

    /** Calculateurs dont les codes ont été lus en OBD classique au dernier scan (effacés par le service 04). */
    private var obdEcuNames: Set<String> = emptySet()

    /** Détail de l'étape en cours (adresse balayée, calculateur interrogé). */
    var scanDetail by mutableStateOf<String?>(null)
        private set

    /** Résultat d'un scan ; [noAnswer] = boîtier joignable mais aucun calculateur ne répond (contact coupé). */
    private class ScanOut(val ecus: Int, val codes: List<FoundCode>, val ff: Pair<String, List<String>>?, val noAnswer: Boolean = false)

    /** Journal du dernier scan de ce véhicule (un par véhicule, à part des exports qui sont vidés à chaque export de trajet). */
    private fun scanLogFile(vehicleId: Long) = java.io.File(java.io.File(ctx.cacheDir, "journaux"), "CarDeck-diagnostic-$vehicleId.txt")

    fun scanLog(vehicleId: Long): java.io.File? = scanLogFile(vehicleId).takeIf { it.exists() }

    /** Journal du scan prêt à partager : numéro de série du VIN masqué (aussi dans un journal écrit avant ce masquage). */
    suspend fun scanLogForShare(vehicleId: Long): java.io.File? = withContext(Dispatchers.IO) {
        val f = scanLogFile(vehicleId).takeIf { it.exists() } ?: return@withContext null
        val vin = repo.vehicles.value.find { it.id == vehicleId }?.vin
        runCatching {
            val text = f.readText()
            val masked = com.cardeck.app.data.Redact.text(text, listOfNotNull(vin))
            if (masked != text) f.writeText(masked)
            f
        }.getOrNull()
    }

    fun startScan() {
        if (scanning || clearing) return
        if (obd.exploring) { showSnack("Exploration en cours : arrêtez-la avant de lancer un diagnostic"); return }
        val v = repo.active ?: return
        val full = diagFull
        scanning = true
        scanStep = 0
        scanSteps = if (full) stepsFull else stepsSimple
        query = ""
        viewModelScope.launch {
            val log = StringBuilder()
            // Le suivi laisse le boîtier au diagnostic dès maintenant, et les écrans le disent.
            obd.diagnosing = true
            val out = try { withContext(Dispatchers.IO) {
                obd.use { e ->
                    obd.diagnosing = true
                    val date = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm:ss", java.util.Locale.FRANCE).format(java.util.Date())
                    log.append("CarDeck ${BuildConfig.VERSION_NAME} · diagnostic ${if (full) "complet" else "simple"} du $date\nVéhicule : ${v.nickname} (${v.template.fullName})\n\n")
                    e.trace = log
                    // Résultats du scan précédent oubliés dès maintenant : un scan interrompu ne laisse aucune ancienne cible d'effacement.
                    scanEcus = emptyList()
                    obdEcuNames = emptySet()
                    scanBound = null
                    try {
                        // Boîtier remis à zéro : aucun réglage laissé par la lecture des données (filtres, en-têtes…) ne gêne le scan.
                        if (!e.reset()) {
                            e.note("Aucune réponse à 0100 : contact coupé ou boîtier mal branché")
                            return@use ScanOut(0, emptyList(), null, noAnswer = true)
                        }
                        e.note("Boîtier ${e.version} · protocole ${e.protocolName} (${e.protocolNum})")
                        scanStep = 1
                        val (stored, ecus) = e.readDtcs("03")
                        scanStep = 2
                        val (pending, _) = e.readDtcs("07")
                        scanStep = 3
                        val (permanent, _) = e.readDtcs("0A")
                        // Calculateur moteur interrogé directement aussi : certains ne répondent pas aux demandes diffusées.
                        scanStep = 4
                        val engine = if (e.is11bit) e.readDtcs("03", 0x7E0, 0x7E8).first + e.readDtcs("07", 0x7E0, 0x7E8).first else emptyList()
                        scanStep = 5
                        val ff = runCatching { e.freezeFrame() }.getOrNull()
                        val obdCodes = (stored + pending + permanent + engine).distinctBy { it.code to it.ecu }
                        obdEcuNames = obdCodes.map { it.ecu }.toSet()
                        if (!full) {
                            // Diagnostic simple : codes OBD classiques seulement.
                            scanEcus = emptyList()
                            scanBound = v.id to java.lang.ref.WeakReference(e)
                            e.note("Résultat : ${obdCodes.size} code(s) ${obdCodes.joinToString { "${it.code} (${it.ecu}, ${it.status.label})" }}")
                            return@use ScanOut(ecus.size.coerceAtLeast(1), obdCodes, ff)
                        }
                        // Tous les calculateurs, un par un (environ 1 à 2 minutes) : y compris ceux hors OBD2 (ABS…).
                        scanStep = 6
                        val found = e.findEcus { scanDetail = "Adresse %03X".format(it) }.toMutableList()
                        if (e.is11bit && found.none { it.first == 0x7E0 }) found.add(0, 0x7E0 to 0x7E8)
                        scanStep = 7
                        var answered = 0
                        // Calculateurs connus du modèle (relevés par l'explorateur), y compris en CAN 29 bits ou hors du protocole OBD.
                        val known = v.template.ecus
                        val targets = found.map { (tx, rx) -> com.cardeck.app.data.KnownEcu(tx, rx, name = known.firstOrNull { k -> !k.wide && k.tx == tx }?.name) } +
                            known.filter { k -> found.none { it.first == k.tx && !k.wide } }
                        val withCodes = mutableListOf<com.cardeck.app.data.KnownEcu>()
                        val more = targets.flatMap { k ->
                            val name = k.name ?: if (k.wide) k.label else com.cardeck.app.obd.Elm327.ecuLabel(k.tx, k.rx)
                            scanDetail = name
                            val c = e.ecuDtcs(k.tx, k.rx, name, k.wide)
                            if (c != null) answered++
                            if (!c.isNullOrEmpty()) withCodes += k.copy(name = name)
                            c.orEmpty()
                        }
                        scanEcus = withCodes
                        scanBound = v.id to java.lang.ref.WeakReference(e)
                        scanDetail = null
                        val all = (stored + pending + permanent + engine + more).distinctBy { it.code to it.ecu }
                        e.note("Résultat : ${all.size} code(s) ${all.joinToString { "${it.code} (${it.ecu}, ${it.status.label})" }}")
                        ScanOut(maxOf(ecus.size, found.size, answered).coerceAtLeast(1), all, ff)
                    } finally {
                        e.trace = null
                    }
                }
            } } finally { obd.diagnosing = false }
            withContext(Dispatchers.IO) {
                // Boîtier non connecté : rien n'a été échangé, le journal du scan précédent est gardé.
                // Journal destiné à être partagé : numéro de série du VIN masqué.
                if (log.isNotEmpty()) runCatching { scanLogFile(v.id).apply { parentFile?.mkdirs() }.writeText(com.cardeck.app.data.Redact.text(log.toString(), listOfNotNull(v.vin))) }
            }
            if (out == null) {
                showSnack("Boîtier non connecté ou liaison perdue pendant le scan : reconnectez-le et relancez")
            } else if (out.noAnswer) {
                showSnack("Aucun calculateur ne répond : branchez le boîtier et mettez le contact")
            } else {
                // Un véhicule disparu entre-temps ne doit pas faire planter l'appli à la fin du scan.
                val saved = withContext(Dispatchers.IO) { runCatching { repo.saveScan(v.id, System.currentTimeMillis(), out.ecus, out.codes, out.ff?.first, out.ff?.second) } }
                saved.onSuccess { filter = "all" }.onFailure { e ->
                    showSnack(if (repo.vehicles.value.none { it.id == v.id }) "Diagnostic non enregistré : ce véhicule n'est plus dans le garage" else "Diagnostic non enregistré : ${e.message}")
                }
            }
            scanDetail = null
            scanning = false
        }
    }

    // ---- Explorateur (balayage à l'arrêt / enregistrement en roulant) ----
    val explorer = ExplorerUi()

    // ---- Terminal OBD ----
    val terminal = com.cardeck.app.obd.TerminalSession(obd, viewModelScope)

    private var explorerJob: Job? = null

    private val explorerFolders = com.cardeck.app.data.ExplorerFolders(ctx.filesDir)

    init { viewModelScope.launch(Dispatchers.IO) { runCatching { explorerFolders.match(repo.createdDates()) } } }

    /** Explorations mises de côté (véhicules absents du garage depuis une restauration), voir [com.cardeck.app.data.ExplorerFolders]. */
    var asideExplorations by mutableIntStateOf(0)
        private set

    fun loadAsideExplorations() {
        viewModelScope.launch { asideExplorations = withContext(Dispatchers.IO) { runCatching { explorerFolders.asideCount() }.getOrDefault(0) } }
    }

    fun deleteAsideExplorations() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { runCatching { explorerFolders.deleteAside() } }
            loadAsideExplorations()
        }
    }

    /** Dossier des découvertes d'un véhicule. */
    fun explorerDir(vehicleId: Long) = java.io.File(ctx.filesDir, "explorateur/$vehicleId")

    /**
     * Lance l'exploration du véhicule actif : enregistrement en roulant si la voiture roule à cet instant,
     * balayage à l'arrêt sinon. Tout en lecture seule.
     */
    fun startExplore() {
        if (explorer.running) return
        val v = repo.active ?: return
        val dir = explorerDir(v.id)
        explorer.reset()
        explorer.running = true
        explorerJob = viewModelScope.launch(Dispatchers.IO) {
            obd.exploring = true
            var end: com.cardeck.app.explorer.ExplorerEnd? = null
            try {
                val r = obd.use { e ->
                    val wasReadOnly = e.readOnly
                    e.readOnly = true
                    val data = com.cardeck.app.explorer.ExplorerData.load(java.io.File(dir, "decouvertes.json"))
                    val ex = com.cardeck.app.explorer.Explorer(e, data, dir, explorer, v.template.brand)
                    try {
                        explorer.step(0, 1, "Préparation du boîtier")
                        if (!ex.prepare()) return@use "Aucun calculateur ne répond : mettez le contact (moteur tournant de préférence)."
                        val name = "${v.nickname} (${v.template.fullName})"
                        val speed = ex.speed()
                        if (speed != null && speed >= 3) {
                            explorer.mode = "Enregistrement en roulant"
                            explorer.line("🚗 La voiture roule (${speed.toInt()} km/h) : enregistrement en roulant")
                            end = ex.drive(BuildConfig.VERSION_NAME, name)
                        } else {
                            explorer.mode = "Balayage à l'arrêt"
                            explorer.line("🅿️ La voiture est à l'arrêt : balayage complet")
                            end = ex.stationary(BuildConfig.VERSION_NAME, name)
                        }
                        // Liaison perdue pendant le travail : la connexion est fermée pour de bon, sinon elle resterait affichée « connectée ».
                        if (end?.lost == true) throw java.io.IOException("Connexion au boîtier perdue")
                        null
                    } finally {
                        withContext(kotlinx.coroutines.NonCancellable) {
                            e.trace = null
                            e.readOnly = wasReadOnly
                            runCatching { e.reset(search = false) }
                        }
                    }
                }
                explorer.done = r ?: (end ?: com.cardeck.app.explorer.ExplorerEnd.LinkLost).text
            } catch (c: kotlinx.coroutines.CancellationException) {
                explorer.done = (if (explorer.mode == "Enregistrement en roulant") com.cardeck.app.explorer.ExplorerEnd.Drive else com.cardeck.app.explorer.ExplorerEnd.Stopped).text
                throw c
            } finally {
                obd.exploring = false
                explorer.running = false
                explorer.refresh++
            }
        }
    }

    fun stopExplore() { explorerJob?.cancel() }

    /** Résultats de l'exploration à partager (dossier zippé, avec le rapport). */
    fun explorerZip(vehicleId: Long): java.io.File? {
        val dir = explorerDir(vehicleId)
        if (!dir.exists()) return null
        val v = repo.vehicles.value.find { it.id == vehicleId }
        val data = com.cardeck.app.explorer.ExplorerData.load(java.io.File(dir, "decouvertes.json"))
        runCatching { java.io.File(dir, "RAPPORT.md").writeText(data.report(v?.let { "${it.nickname} (${it.template.fullName})" } ?: "Véhicule", BuildConfig.VERSION_NAME, com.cardeck.app.explorer.DriveDecode.maps(dir, data.drives))) }
        val out = java.io.File(java.io.File(ctx.cacheDir, "exports").apply { mkdirs() }, "CarDeck_exploration_${v?.nickname?.replace(Regex("[^A-Za-z0-9]+"), "_") ?: vehicleId}.zip")
        // Numéro de série du VIN masqué dans tous les fichiers texte : celui du profil, et ceux lus par l'explorateur.
        val small = listOf("decouvertes.json", "RAPPORT.md").mapNotNull { n -> java.io.File(dir, n).takeIf { it.exists() }?.let { runCatching { it.readText() }.getOrNull() } }
        val vins = (listOfNotNull(v?.vin) + small.flatMap { com.cardeck.app.data.Redact.findVins(it) }).toSet()
        // Fichier temporaire propre à cet export : deux partages lancés coup sur coup ne s'écrivent pas l'un sur l'autre.
        val tmp = java.io.File.createTempFile("exploration", ".tmp", out.parentFile)
        try {
            java.util.zip.ZipOutputStream(java.io.FileOutputStream(out)).use { zip ->
                dir.walkTopDown().filter { it.isFile && !it.name.endsWith(".tmp") }.forEach { f ->
                    zip.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(dir).path))
                    val text = f.extension.lowercase() in setOf("json", "md", "csv", "txt")
                    if (text) {
                        com.cardeck.app.data.Redact.file(f, tmp, vins)
                        tmp.inputStream().use { it.copyTo(zip) }
                    } else {
                        f.inputStream().use { it.copyTo(zip) }
                    }
                    zip.closeEntry()
                }
            }
        } finally {
            tmp.delete()
        }
        return out
    }

    /** Efface les découvertes (exploration en cours arrêtée d'abord, son enregistrement final compris) : tout repart de zéro. */
    fun clearExplorer(vehicleId: Long) {
        val job = explorerJob
        viewModelScope.launch {
            job?.cancelAndJoin()
            withContext(Dispatchers.IO) { explorerDir(vehicleId).deleteRecursively() }
            explorer.reset()
            explorer.refresh++
            showSnack("Découvertes effacées : le prochain balayage repartira de zéro")
        }
    }

    /** Calculateurs qui avaient des codes au dernier scan (ils seront effacés un par un). */
    private var scanEcus: List<com.cardeck.app.data.KnownEcu> = emptyList()

    /**
     * Véhicule et connexion du scan terminé qui a rempli [scanEcus] : l'effacement complet ne vise ces calculateurs que sur ce
     * même véhicule et cette même connexion (jamais les adresses d'une autre voiture, après un changement de boîtier ou de profil).
     */
    private var scanBound: Pair<Long, java.lang.ref.WeakReference<com.cardeck.app.obd.Elm327>>? = null

    var clearing by mutableStateOf(false)
        private set

    // ---- Prêt pour le contrôle technique ----
    /** Dernier état des tests antipollution lu, avec le véhicule concerné. */
    var readiness by mutableStateOf<Pair<Long, com.cardeck.app.data.Readiness>?>(null)
        private set
    var readinessBusy by mutableStateOf(false)
        private set

    /** Lit l'état des tests antipollution embarqués (PID 01), la distance et les démarrages depuis l'effacement des défauts. */
    fun checkReadiness() {
        if (readinessBusy || scanning || clearing) return
        val v = repo.active ?: return
        readinessBusy = true
        viewModelScope.launch {
            val out = withContext(Dispatchers.IO) {
                obd.useNow(ObdUser.Diagnostic) { e ->
                    val payloads = e.pid01All(0x01)
                    val km = e.pid01(0x31)?.takeIf { it.size >= 2 }?.let { it[0] * 256 + it[1] }
                    val warmups = e.pid01(0x30)?.firstOrNull()
                    listOf(com.cardeck.app.data.Readiness.from(payloads, km, warmups))
                }
            }
            readinessBusy = false
            if (out is ObdManager.Now.Busy) { showSnack(out.reason); return@launch }
            val read = (out as ObdManager.Now.Done).value
            when {
                read == null -> showSnack("Boîtier OBD2 non connecté")
                read[0] == null -> showSnack("La voiture n'a pas donné l'état de ses tests antipollution : mettez le contact et réessayez.")
                else -> readiness = v.id to read[0]!!
            }
        }
    }

    /**
     * Efface les codes défaut. Simple : codes OBD classiques (service 04 : moteur, voyant, données figées).
     * Complet : en plus, chaque calculateur qui avait des codes au dernier scan (UDS 14 / KWP 14) ; à défaut de scan
     * complet, les calculateurs connus du modèle. La liste de l'appli est mise à jour aussitôt : les codes des calculateurs
     * qui ont confirmé l'effacement disparaissent (les codes « permanents » OBD ne s'effacent pas par ce moyen :
     * ils disparaissent seuls après quelques trajets sans défaut).
     * Tout de suite ou pas du tout : boîtier pris (exploration, terminal) ou voiture qui roule, l'effacement est refusé avec
     * la raison, et n'est jamais fait plus tard, quand plus personne ne s'y attend.
     */
    fun clearFaults(full: Boolean) {
        if (clearing || scanning) return
        val v = repo.active ?: return
        clearing = true
        // L'effacement remet les tests antipollution à zéro : l'état affiché ne serait plus à jour.
        readiness = null
        viewModelScope.launch {
            var notScanned = false
            var moving = false
            val turn = withContext(Dispatchers.IO) {
                obd.useNow(ObdUser.Diagnostic) { e ->
                    if (e.foundProtocol != null && (e.speed() ?: 0) > 0) { moving = true; return@useNow null }
                    // Effacement complet : seulement les calculateurs relevés par un scan de ce véhicule, sur cette connexion.
                    val bound = scanBound?.let { (id, elm) -> id == v.id && elm.get() === e } == true
                    if (full && !bound) { notScanned = true; return@useNow null }
                    val targets = if (!full) emptyList() else scanEcus.ifEmpty { v.template.ecus }
                    val obdOk = e.clearDtcs()
                    obdOk to targets.map { it.label to e.clearEcu(it.tx, it.rx, it.wide) }
                }
            }
            clearing = false
            if (turn is ObdManager.Now.Busy) { showSnack(turn.reason); return@launch }
            if (moving) { showSnack("Effacement refusé : la voiture roule. Arrêtez-vous, puis réessayez"); return@launch }
            val r = (turn as ObdManager.Now.Done).value
            if (notScanned) { showSnack("Effacement complet : lancez d'abord un diagnostic de cette voiture, puis effacez"); return@launch }
            if (r == null) { showSnack("Boîtier non connecté ou liaison perdue : reconnectez-le et réessayez"); return@launch }
            val (obdOk, per) = r
            val done = per.filter { it.second.result == com.cardeck.app.obd.ClearResult.Cleared }.map { it.first }
            val refused = per.filter { it.second.result == com.cardeck.app.obd.ClearResult.Refused }
            val cleared = (if (obdOk) listOf("moteur (OBD)") else emptyList()) + done
            // Liste de l'appli : on retire ce qui a été effacé.
            if (cleared.isNotEmpty()) withContext(Dispatchers.IO) {
                val last = repo.lastScan(v.id)
                if (last != null) {
                    val left = com.cardeck.app.data.ClearedCodes.remaining(last.codes, obdEcuNames, obdOk, done.toSet())
                    runCatching { repo.saveScan(v.id, System.currentTimeMillis(), last.ecus, left, if (obdOk) null else last.ffCode, if (obdOk) null else last.ff) }
                }
            }
            showSnack(com.cardeck.app.data.ClearedCodes.summary(cleared, refused.map { (n, o) -> n to o.nrc }))
        }
    }

    // ---- Trajets ----
    var tripFilter by mutableStateOf("all")

    /**
     * Dernières données lues par l'historique des trajets et par le diagnostic (véhicule, données) : la page les affiche dès
     * qu'on y revient, avant de les relire. Sans elles, elle serait vide un instant et perdrait sa position de défilement.
     */
    var tripsCache: Pair<Long, List<com.cardeck.app.data.Trip>>? = null
    var scanCache: Pair<Long?, com.cardeck.app.data.DtcScan?>? = null

    // ---- Sauvegarde ----
    /** Opération en cours (« Sauvegarde… », « Restauration… »), null sinon. */
    var backupBusy by mutableStateOf<String?>(null)
        private set

    /** Nom proposé pour le fichier de sauvegarde. */
    fun backupName(): String = "CarDeck-" + java.text.SimpleDateFormat("yyyy-MM-dd-HHmm", java.util.Locale.FRANCE).format(java.util.Date()) + ".cdbak"

    /** Écrit la sauvegarde dans le fichier [uri] (supprimé si l'écriture échoue). */
    private suspend fun backupTo(uri: android.net.Uri, lock: com.cardeck.app.data.BackupLock) {
        // Seulement un document du système (jamais un fichier « file:// » qui désignerait un fichier privé de l'appli).
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) { showSnack("Sauvegarde impossible : emplacement refusé"); return }
        val r = withContext(Dispatchers.IO) {
            runCatching {
                val out = ctx.contentResolver.openOutputStream(uri, "wt") ?: error("Fichier inaccessible")
                com.cardeck.app.data.Backup.write(ctx, repo, out, lock)
            }.onFailure { runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) } }
        }
        val kind = when (lock) {
            com.cardeck.app.data.BackupLock.None -> "en clair"
            is com.cardeck.app.data.BackupLock.Personal -> "chiffrée avec votre clé"
        }
        r.onSuccess { showSnack("Sauvegarde $kind enregistrée · ${it.vehicles} véhicule${if (it.vehicles > 1) "s" else ""}, ${it.trips} trajet${if (it.trips > 1) "s" else ""}") }
            .onFailure { showSnack("Sauvegarde impossible : ${it.message}") }
    }

    // ---- Clé personnelle des sauvegardes (fichier-clé) ----
    private val keyStore by lazy { com.cardeck.app.data.BackupKeyStore(ctx) }
    private var backupKey: ByteArray? = null

    /**
     * Clé créée, en attente de son fichier-clé : le téléphone ne la garde qu'une fois ce fichier écrit. Choix de l'emplacement
     * annulé ou écriture ratée : aucune clé n'existe, donc aucune sauvegarde ne peut en dépendre sans copie de la clé.
     */
    private var pendingKey: ByteArray? = null
    private var keyJob: kotlinx.coroutines.Job? = null

    /** Empreinte de la clé personnelle du téléphone (« A1B2-C3D4 »), null s'il n'en a pas. */
    var backupKeyPrint by mutableStateOf<String?>(null)
        private set

    /** Création ou enregistrement de la clé raté : affiché aussi dans la fenêtre de protection, qui cacherait le message du bas de l'écran. */
    var backupKeyError by mutableStateOf<String?>(null)
        private set

    fun clearBackupKeyError() { backupKeyError = null }

    private fun keyFailed(msg: String) { backupKeyError = msg; showSnack(msg) }

    private fun setKey(key: ByteArray?) {
        backupKey = key
        if (key != null) pendingKey = null
        backupKeyPrint = key?.let { com.cardeck.app.data.BackupKey.fingerprint(it) }
    }

    fun loadBackupKey() {
        viewModelScope.launch { setKey(withContext(Dispatchers.IO) { runCatching { keyStore.load() }.getOrNull() }) }
    }

    /** Protection « chiffrée avec ma clé », null si le téléphone n'a pas de clé personnelle. */
    fun personalLock(): com.cardeck.app.data.BackupLock.Personal? = backupKey?.let { com.cardeck.app.data.BackupLock.Personal(it) }

    /**
     * Clé personnelle du téléphone, ou une nouvelle s'il n'en a pas (une seule fois : ensuite c'est toujours la même), puis
     * [then] avec le nom proposé pour son fichier-clé, à enregistrer aussitôt. Une nouvelle clé n'est gardée qu'une fois ce
     * fichier écrit ([exportBackupKey]). Deux touches rapides ne lancent qu'une demande.
     */
    fun ensureBackupKey(then: (String) -> Unit) {
        if (keyJob?.isActive == true) return
        backupKeyError = null
        keyJob = viewModelScope.launch {
            val stored = withContext(Dispatchers.IO) { runCatching { keyStore.load() } }
            if (stored.isFailure) { keyFailed("Création de la clé impossible sur ce téléphone"); return@launch }
            val key = stored.getOrNull()?.also { setKey(it) }
                ?: pendingKey ?: com.cardeck.app.data.BackupKey.generate().also { pendingKey = it }
            then(com.cardeck.app.data.BackupKey.fileName(key))
        }
    }

    /** Écrit le fichier-clé à l'emplacement choisi ; une nouvelle clé n'est gardée par le téléphone qu'après cette écriture. */
    fun exportBackupKey(uri: android.net.Uri) {
        val key = backupKey ?: pendingKey
        val isNew = backupKey == null
        backupKeyError = null
        if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) { keyFailed("Enregistrement du fichier-clé impossible : emplacement refusé"); return }
        viewModelScope.launch {
            if (key == null) {
                // Clé en attente perdue pendant le choix de l'emplacement (appli fermée par Android) : rien n'a été créé.
                withContext(Dispatchers.IO) { runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) } }
                keyFailed("Création de la clé interrompue : relancez-la")
                return@launch
            }
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    (ctx.contentResolver.openOutputStream(uri, "wt") ?: error("Fichier inaccessible")).use {
                        it.write(com.cardeck.app.data.BackupKey.toFile(key).toByteArray(Charsets.UTF_8))
                    }
                    if (isNew) keyStore.save(key)
                }
            }
            r.onSuccess {
                if (isNew) setKey(key)
                showSnack("Fichier-clé enregistré. Gardez-le en lieu sûr, à part de vos sauvegardes.")
            }
                .onFailure {
                    runCatching { android.provider.DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
                    keyFailed("Enregistrement du fichier-clé impossible : ${it.message}")
                }
        }
    }

    /** Lit un fichier-clé (4 Ko au plus) ; null si ce n'en est pas un. */
    private fun readKeyFile(uri: android.net.Uri): ByteArray? = runCatching {
        (ctx.contentResolver.openInputStream(uri) ?: error("Fichier inaccessible")).use { inp ->
            val buf = ByteArray(com.cardeck.app.data.BackupKey.MAX_FILE + 1)
            var n = 0
            while (n < buf.size) { val k = inp.read(buf, n, buf.size - n); if (k < 0) break; n += k }
            if (n > com.cardeck.app.data.BackupKey.MAX_FILE) null else com.cardeck.app.data.BackupKey.parse(String(buf, 0, n, Charsets.UTF_8))
        }
    }.getOrNull()

    /** Reprend la clé d'un fichier-clé existant (nouveau téléphone) ; refusé si le téléphone a déjà une clé. */
    fun importBackupKey(uri: android.net.Uri) {
        if (backupKey != null) return
        viewModelScope.launch {
            val key = withContext(Dispatchers.IO) { readKeyFile(uri) }
            if (key == null) { showSnack("Ce fichier n'est pas un fichier-clé CarDeck"); return@launch }
            // Gardée en mémoire seulement si le téléphone l'a bien enregistrée : sinon elle disparaîtrait au prochain lancement.
            if (withContext(Dispatchers.IO) { runCatching { keyStore.save(key) } }.isFailure) {
                showSnack("Enregistrement de la clé impossible sur ce téléphone")
                return@launch
            }
            setKey(key)
            showSnack("Clé reprise : ${backupKeyPrint}")
        }
    }

    /** Fichier-clé choisi pour la sauvegarde à restaurer : accepté seulement si c'est bien sa clé. */
    fun provideRestoreKey(uri: android.net.Uri) {
        val req = restoreRequest ?: return
        restoreError = null
        viewModelScope.launch {
            val key = withContext(Dispatchers.IO) { readKeyFile(uri) }
            when {
                key == null -> restoreError = "Ce fichier n'est pas un fichier-clé CarDeck"
                !req.header.opensWith(key) -> restoreError = "Ce fichier-clé n'est pas celui de cette sauvegarde"
                restoreRequest === req -> restoreRequest = RestoreRequest(req.file, req.header, key, req.explored)
            }
        }
    }

    /**
     * Restauration en préparation : fichier choisi et en-tête lu, en attente de confirmation. [key] : clé personnelle
     * vérifiée pour cette sauvegarde (celle du téléphone ou celle d'un fichier-clé), null tant qu'elle manque. [explored] : ce
     * téléphone a des découvertes de l'explorateur, qui ne sont pas dans les sauvegardes.
     */
    class RestoreRequest(val file: java.io.File, val header: com.cardeck.app.data.BackupHeader, val key: ByteArray? = null, val explored: Boolean = false) {
        /** Sauvegarde chiffrée avec une clé personnelle que CarDeck n'a pas encore : le fichier-clé est à choisir. */
        val needsKey get() = header.mode == com.cardeck.app.data.BackupCrypto.MODE_KEY && key == null
    }

    var restoreRequest by mutableStateOf<RestoreRequest?>(null)
        private set

    /** Ce qui empêche de restaurer pour l'instant, affiché dans la fenêtre de restauration (un message du bas de l'écran serait derrière). */
    var restoreError by mutableStateOf<String?>(null)
        private set

    /**
     * Copie privée de la sauvegarde à restaurer (hors des dossiers partagés). Le fichier choisi n'est lu qu'une fois : l'en-tête
     * montré à l'utilisateur et le contenu restauré viennent de la même copie, qu'aucune autre application ne peut modifier.
     */
    private fun restoreCopy(): java.io.File =
        java.io.File(java.io.File(ctx.cacheDir, "restauration").apply { mkdirs() }, "restauration.cdbak").apply { delete() }

    /** Copie le fichier choisi (document du système seulement) dans la copie privée, puis lit son en-tête avant de demander confirmation. */
    fun prepareRestore(uri: android.net.Uri) {
        if (backupBusy != null) return
        // Occupé pendant toute la copie : un second fichier choisi entre-temps s'écrirait au même endroit.
        backupBusy = "Lecture de la sauvegarde…"
        viewModelScope.launch {
            val copy = restoreCopy()
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    if (uri.scheme != android.content.ContentResolver.SCHEME_CONTENT) error("Fichier refusé")
                    (ctx.contentResolver.openInputStream(uri) ?: error("Fichier inaccessible")).use { inp ->
                        copy.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            val room = com.cardeck.app.data.Backup.room(copy.parentFile!!)
                            var total = 0L
                            while (true) {
                                val n = inp.read(buf)
                                if (n < 0) break
                                total += n
                                if (total > room) throw com.cardeck.app.data.BackupCrypto.BadBackup(com.cardeck.app.data.Backup.NO_SPACE)
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
            }
            r.onSuccess { prepareCopied(copy) }
                .onFailure { copy.delete(); showSnack(if (it is com.cardeck.app.data.BackupCrypto.BadBackup) it.message ?: "Sauvegarde illisible" else "Fichier illisible : ${it.message}") }
            backupBusy = null
        }
    }

    /** Lit l'en-tête de la copie privée (protection, fichier valide) avant de demander confirmation. */
    private suspend fun prepareCopied(copy: java.io.File) {
        val r = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.Backup.header(copy.inputStream()) } }
        // Clé personnelle : celle du téléphone est essayée d'abord ; sinon le fichier-clé sera demandé.
        r.onSuccess { h ->
            val own = withContext(Dispatchers.IO) { runCatching { keyStore.load() }.getOrNull() }?.takeIf { h.opensWith(it) }
            val explored = withContext(Dispatchers.IO) { runCatching { repo.vehicles.value.any { explorerDir(it.id).isDirectory } }.getOrDefault(false) }
            restoreError = null
            restoreRequest = RestoreRequest(copy, h, own, explored)
        }
            .onFailure { copy.delete(); showSnack(if (it is com.cardeck.app.data.BackupCrypto.BadBackup) it.message ?: "Sauvegarde illisible" else "Fichier illisible : ${it.message}") }
    }

    fun cancelRestore() { restoreRequest?.file?.delete(); restoreRequest = null }

    /** Restaure la sauvegarde de [restoreRequest]. */
    fun restoreFrom() {
        val req = restoreRequest ?: return
        if (backupBusy != null || deleting || req.needsKey) return
        // Fenêtre gardée ouverte : il suffit de réessayer ensuite, sans choisir à nouveau le fichier.
        restoreError = carBusyMessage(scanning, clearing, explorer.running || obd.exploring)
            ?: if (com.cardeck.app.service.TripService.recording) "Trajet en cours : restaurez une fois le moteur arrêté" else null
        if (restoreError != null) return
        backupBusy = "Restauration en cours…"
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    // Trajet qui vient de se terminer : sa fin, écrite après coup, irait au trajet restauré qui porte le même numéro.
                    withTimeoutOrNull(45_000) { while (TripService.busy) delay(200) }
                        ?: throw java.io.IOException("le dernier trajet finit de s'enregistrer, réessayez dans un instant")
                    // Dossiers de l'explorateur marqués avec le garage actuel : après la restauration, un même numéro peut désigner une autre voiture.
                    explorerFolders.match(repo.createdDates())
                    com.cardeck.app.data.Backup.read(ctx, repo, req.file.inputStream(), req.key, req.header.mode).also {
                        runCatching { explorerFolders.match(repo.createdDates()) }
                        // Journaux de diagnostic : aucun ne correspond plus au dernier diagnostic affiché.
                        scanLogFile(0).parentFile?.listFiles()?.forEach { it.delete() }
                        // Nouveau téléphone : la clé du fichier-clé devient celle du téléphone (jamais une deuxième clé).
                        if (req.key != null && keyStore.load() == null) runCatching { keyStore.save(req.key) }
                    }
                }
            }
            backupBusy = null
            restoreRequest = null
            req.file.delete()
            r.onSuccess { s ->
                loadBackupKey()
                themeMode = prefs.themeMode
                palette = prefs.palette
                dashSport = prefs.dashMode == "sport"
                diagFull = prefs.diagFull
                // Tout ce qui était gardé par numéro de véhicule : le même numéro peut désigner une autre voiture.
                tripsCache = null
                scanCache = null
                readiness = null
                scanBound = null
                scanEcus = emptyList()
                obdEcuNames = emptySet()
                explorer.reset()
                loadAsideExplorations()
                obd.supported.value = null
                if (repo.vehicles.value.isNotEmpty()) {
                    prefs.onboarded = true
                    onboarded = true
                    repo.active?.let { repo.select(it.id) }
                    stack.clear(); stack.add(Screen.Home); stack.add(Screen.Settings)
                } else {
                    prefs.onboarded = false
                    onboarded = false
                    stack.clear(); stack.add(Screen.Welcome)
                }
                val sum = "Sauvegarde restaurée · ${s.vehicles} véhicule${if (s.vehicles > 1) "s" else ""}, ${s.trips} trajet${if (s.trips > 1) "s" else ""}"
                showSnack(if (s.orphans == 0) sum else "$sum · données incomplètes ignorées : ${s.orphans}")
            }.onFailure {
                showSnack(if (it is com.cardeck.app.data.BackupCrypto.BadBackup) it.message ?: "Sauvegarde illisible" else "Restauration impossible : ${it.message}")
            }
        }
    }

    // ---- Serveur SMB (NAS, PC…) ----
    private val smbStore by lazy { com.cardeck.app.data.SmbStore(ctx) }

    /** Serveur enregistré (mot de passe compris, en mémoire seulement), null s'il n'y en a pas. */
    var smb by mutableStateOf<com.cardeck.app.data.SmbServer?>(null)
        private set

    /** Le mot de passe enregistré n'est plus lisible : à ressaisir. */
    var smbPasswordLost by mutableStateOf(false)
        private set

    /** Résultat du dernier essai de connexion : (réussi, message), null tant qu'aucun essai. */
    var smbTest by mutableStateOf<Pair<Boolean, String>?>(null)
        private set
    var smbTesting by mutableStateOf(false)
        private set

    /** Sauvegardes trouvées à l'emplacement choisi (null = pas encore chargées) et erreur éventuelle. */
    var backupFiles by mutableStateOf<List<com.cardeck.app.data.BackupFile>?>(null)
        private set
    var backupListError by mutableStateOf<String?>(null)
        private set

    fun loadSmb() {
        viewModelScope.launch {
            val (s, lost) = withContext(Dispatchers.IO) { runCatching { smbStore.load() to smbStore.passwordLost() }.getOrDefault(null to false) }
            smb = s
            smbPasswordLost = lost
        }
    }

    fun clearSmbTest() { smbTest = null }

    fun saveSmb(s: com.cardeck.app.data.SmbServer) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { smbStore.save(s) }
            smb = s
            smbPasswordLost = false
            setPlace(com.cardeck.app.data.BackupPlace.Server)
            showSnack("Serveur enregistré : ${s.label}")
        }
    }

    fun forgetSmb() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { smbStore.clear() }
            smb = null
            smbPasswordLost = false
            smbTest = null
            if (backupPlace == com.cardeck.app.data.BackupPlace.Server) setPlace(null)
            showSnack("Serveur oublié")
        }
    }

    /** Essaie la connexion (identification, partage, droit d'écrire dans le dossier). */
    fun testSmb(s: com.cardeck.app.data.SmbServer) {
        if (smbTesting) return
        smbTesting = true
        smbTest = null
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.SmbBackup.test(s) } }
            smbTesting = false
            smbTest = r.fold(
                { n -> true to if (n == 0) "Connexion réussie. Aucune sauvegarde sur le serveur pour l'instant." else "Connexion réussie. $n sauvegarde${if (n > 1) "s" else ""} sur le serveur." },
                { false to com.cardeck.app.data.SmbBackup.describe(it) },
            )
        }
    }

    // ---- Emplacement des sauvegardes (dossier du téléphone ou serveur) ----
    private val placeStore by lazy { com.cardeck.app.data.BackupPlaceStore(ctx) }

    /** Emplacement choisi pour sauvegarder et restaurer, null tant qu'aucun n'est choisi. */
    var backupPlace by mutableStateOf<com.cardeck.app.data.BackupPlace?>(null)
        private set

    /** Dossier du téléphone choisi (même quand le serveur est l'emplacement actif) et son nom affiché. */
    private var backupFolder: android.net.Uri? = null
    var backupFolderLabel by mutableStateOf<String?>(null)
        private set

    /** L'accès au dossier choisi a été perdu (dossier supprimé, accès retiré…) : il est à choisir à nouveau. */
    var backupFolderLost by mutableStateOf(false)
        private set

    fun loadBackupPlace() {
        viewModelScope.launch {
            val (place, folder, label, lost) = withContext(Dispatchers.IO) {
                runCatching {
                    // Serveur déjà réglé avant l'arrivée du choix d'emplacement : il reste l'emplacement des sauvegardes.
                    val place = placeStore.place ?: if (runCatching { smbStore.load() }.getOrNull() != null) com.cardeck.app.data.BackupPlace.Server else null
                    val folder = placeStore.folder
                    val ok = folder != null && com.cardeck.app.data.BackupFolder.usable(ctx, folder)
                    PlaceInfo(place, folder, folder?.takeIf { ok }?.let { com.cardeck.app.data.BackupFolder.label(ctx, it) }, folder != null && !ok)
                }.getOrDefault(PlaceInfo(null, null, null, false))
            }
            backupPlace = place
            backupFolder = folder
            backupFolderLabel = label
            backupFolderLost = lost
        }
    }

    private data class PlaceInfo(val place: com.cardeck.app.data.BackupPlace?, val folder: android.net.Uri?, val label: String?, val lost: Boolean)

    private fun setPlace(p: com.cardeck.app.data.BackupPlace?) {
        backupPlace = p
        backupFiles = null
        placeStore.place = p
    }

    /** Dossier choisi avec le sélecteur : l'accès est gardé, et il devient l'emplacement des sauvegardes. */
    fun setBackupFolder(tree: android.net.Uri) {
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    com.cardeck.app.data.BackupFolder.keep(ctx, tree, backupFolder)
                    placeStore.folder = tree
                    com.cardeck.app.data.BackupFolder.label(ctx, tree)
                }
            }
            r.onSuccess { label ->
                backupFolder = tree
                backupFolderLabel = label
                backupFolderLost = false
                setPlace(com.cardeck.app.data.BackupPlace.Folder)
                showSnack("Les sauvegardes iront dans « $label »")
            }.onFailure { showSnack("Ce dossier ne peut pas être utilisé : ${it.message}") }
        }
    }

    /** Texte qui désigne l'emplacement actif, null s'il n'y en a pas (ou plus d'utilisable). */
    val backupPlaceLabel: String?
        get() = when (backupPlace) {
            com.cardeck.app.data.BackupPlace.Folder -> backupFolderLabel?.takeIf { !backupFolderLost }?.let { "Dossier « $it »" }
            com.cardeck.app.data.BackupPlace.Server -> smb?.let { "Serveur ${it.label}" }
            null -> null
        }

    /** Sauvegarde les données à l'emplacement choisi (dossier du téléphone ou serveur). */
    fun backupToPlace(lock: com.cardeck.app.data.BackupLock) {
        if (backupBusy != null) return
        when (backupPlace) {
            com.cardeck.app.data.BackupPlace.Server -> backupToSmb(lock)
            com.cardeck.app.data.BackupPlace.Folder -> {
                val tree = backupFolder ?: return
                // Occupé dès maintenant : créer le fichier peut être long (stockage en ligne, clé USB), un second appui en créerait un autre, vide.
                backupBusy = "Sauvegarde en cours…"
                viewModelScope.launch {
                    val r = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.BackupFolder.create(ctx, tree, backupName()) } }
                    r.onSuccess { uri -> backupFiles = null; backupTo(uri, lock) }
                        .onFailure { showSnack("Sauvegarde impossible dans ce dossier : ${it.message}") }
                    backupBusy = null
                }
            }
            null -> Unit
        }
    }

    /** Liste les sauvegardes présentes à l'emplacement choisi. */
    fun refreshBackupFiles() {
        backupFiles = null
        backupListError = null
        val place = backupPlace ?: return
        val s = smb
        val tree = backupFolder
        viewModelScope.launch {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    when (place) {
                        com.cardeck.app.data.BackupPlace.Server -> com.cardeck.app.data.SmbBackup.list(s ?: error("Aucun serveur réglé"))
                        com.cardeck.app.data.BackupPlace.Folder -> com.cardeck.app.data.BackupFolder.list(ctx, tree ?: error("Aucun dossier choisi"))
                    }
                }
            }
            r.onSuccess { backupFiles = it }.onFailure {
                backupListError = if (place == com.cardeck.app.data.BackupPlace.Server) com.cardeck.app.data.SmbBackup.describe(it) else "Dossier inaccessible : ${it.message}"
            }
        }
    }

    /** Prépare la restauration d'une sauvegarde de l'emplacement choisi (même fenêtre de confirmation dans les deux cas). */
    fun restoreFromPlace(file: com.cardeck.app.data.BackupFile) {
        val uri = file.uri
        if (uri != null) prepareRestore(android.net.Uri.parse(uri)) else restoreFromSmb(file)
    }

    /** Sauvegarde les données et les envoie sur le serveur. */
    private fun backupToSmb(lock: com.cardeck.app.data.BackupLock) {
        val s = smb ?: return
        if (backupBusy != null) return
        backupBusy = "Envoi de la sauvegarde sur le serveur…"
        viewModelScope.launch {
            // Fichier temporaire hors des dossiers partagés : une sauvegarde en clair n'y reste jamais accessible.
            val tmp = java.io.File(java.io.File(ctx.cacheDir, "envoi").apply { mkdirs() }, SMB_TMP)
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    val sum = java.io.FileOutputStream(tmp).use { com.cardeck.app.data.Backup.write(ctx, repo, it, lock) }
                    com.cardeck.app.data.SmbBackup.upload(s, tmp, backupName())
                    sum
                }.also { tmp.delete() }
            }
            backupBusy = null
            backupFiles = null
            r.onSuccess { showSnack("Sauvegarde envoyée sur le serveur · ${it.vehicles} véhicule${if (it.vehicles > 1) "s" else ""}, ${it.trips} trajet${if (it.trips > 1) "s" else ""}") }
                .onFailure { showSnack("Sauvegarde sur le serveur impossible : ${com.cardeck.app.data.SmbBackup.describe(it)}") }
        }
    }

    /** Télécharge une sauvegarde du serveur puis prépare sa restauration (même fenêtre de confirmation qu'un fichier local). */
    private fun restoreFromSmb(file: com.cardeck.app.data.BackupFile) {
        val s = smb ?: return
        if (backupBusy != null) return
        backupBusy = "Téléchargement de la sauvegarde…"
        viewModelScope.launch {
            val tmp = restoreCopy()
            val r = withContext(Dispatchers.IO) { runCatching { com.cardeck.app.data.SmbBackup.download(s, file.name, tmp) } }
            r.onSuccess { prepareCopied(tmp) }
                .onFailure { tmp.delete(); showSnack("Téléchargement impossible : ${com.cardeck.app.data.SmbBackup.describe(it)}") }
            backupBusy = null
        }
    }

    // ---- Snackbar ----
    var snack by mutableStateOf<String?>(null)
        private set
    private var snackJob: Job? = null

    fun showSnack(msg: String) {
        snack = msg
        snackJob?.cancel()
        snackJob = viewModelScope.launch { delay(3500); snack = null }
    }

    private companion object {
        /** Sauvegarde envoyée au serveur, le temps de l'envoi (dossier de cache privé de l'appli). */
        const val SMB_TMP = "serveur.cdbak.tmp"
    }
}

/**
 * Travail en cours avec la voiture qui interdit de supprimer un véhicule ou de remplacer les données : son résultat serait perdu,
 * ou rangé sur une autre voiture. null si rien ne l'empêche.
 */
internal fun carBusyMessage(scanning: Boolean, clearing: Boolean, exploring: Boolean): String? = when {
    scanning -> "Diagnostic en cours : attendez la fin, puis réessayez"
    clearing -> "Effacement des défauts en cours : attendez la fin, puis réessayez"
    exploring -> "Exploration en cours : arrêtez-la, puis réessayez"
    else -> null
}
