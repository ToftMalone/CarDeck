package com.cardeck.app.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.RadioButtonChecked
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.cardeck.app.AppViewModel
import com.cardeck.app.BuildConfig
import com.cardeck.app.Screen
import com.cardeck.app.data.BackupCrypto
import com.cardeck.app.data.BackupLock
import com.cardeck.app.data.BackupFile
import com.cardeck.app.data.BackupPlace
import com.cardeck.app.data.SmbServer
import com.cardeck.app.data.VehicleProfile
import com.cardeck.app.data.WakeConfig
import com.cardeck.app.data.fr
import com.cardeck.app.data.tr
import com.cardeck.app.ui.BackBar
import com.cardeck.app.ui.Cd
import com.cardeck.app.ui.Field
import com.cardeck.app.ui.Ico
import com.cardeck.app.ui.Palette
import com.cardeck.app.ui.ReadableWidth
import com.cardeck.app.ui.SectionLabel
import com.cardeck.app.ui.Segmented
import com.cardeck.app.ui.T
import com.cardeck.app.ui.ThemeMode
import com.cardeck.app.ui.isWide
import com.cardeck.app.ui.named
import com.cardeck.app.ui.readable
import com.cardeck.app.ui.rise
import com.cardeck.app.ui.scrolledPast

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val c = Cd.c
    val scroll = rememberScrollState()
    val vehicles by vm.repo.vehicles.collectAsState()
    val active = rememberActiveVehicle(vm)
    var toDelete by remember { mutableStateOf<VehicleProfile?>(null) }
    val wide = isWide()
    val garage: @Composable () -> Unit = {
        SectionLabel("Garage")
        Group {
            vehicles.forEach { v ->
                val sel = v.id == active?.id
                Row(
                    Modifier.fillMaxWidth().background(c.sf1).clickable { vm.repo.select(v.id) }.heightIn(min = 72.dp).padding(start = 16.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (sel) c.p else c.onv, CircleShape), contentAlignment = Alignment.Center) {
                        if (sel) Box(Modifier.size(10.dp).clip(CircleShape).background(c.p))
                    }
                    Column(Modifier.weight(1f)) {
                        T(v.nickname, 16, maxLines = 1)
                        T(listOf(v.plate, v.template.model + " " + v.template.code, v.year).filter { it.isNotBlank() }.joinToString(" · "), 13, c.onv, maxLines = 2)
                        T(v.adapter?.let { "Boîtier : ${it.name} (${it.transport.label})" } ?: "Aucun boîtier associé", 12, c.onv, maxLines = 1)
                    }
                    Box(Modifier.size(40.dp).clip(CircleShape).named("Modifier ${v.nickname}").clickable { vm.go(Screen.EditVehicle(v.id)) }, contentAlignment = Alignment.Center) { Ico(Icons.Rounded.Edit, 22, c.onv) }
                    Box(Modifier.size(40.dp).clip(CircleShape).named("Supprimer ${v.nickname}").clickable { vm.clearDeleteError(); toDelete = v }, contentAlignment = Alignment.Center) { Ico(Icons.Rounded.DeleteOutline, 22, c.onv) }
                }
            }
            Row(
                Modifier.fillMaxWidth().background(c.sf1).clickable { vm.go(Screen.AddVehicle) }.heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) { Ico(Icons.Rounded.Add, 24, c.p) }
                T("Ajouter un véhicule", 16, c.p, 500)
            }
        }
        T("Le véhicule sélectionné est utilisé partout : tableau de bord, diagnostic, trajets et connexion OBD2.", 12, c.onv, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), lineHeight = 16)

        WakeSection(vm, vehicles)
    }
    val appearance: @Composable () -> Unit = {
        SectionLabel("Apparence")
        Group {
            Column(Modifier.fillMaxWidth().background(c.sf1).padding(16.dp)) {
                T("Thème", 16, modifier = Modifier.padding(bottom = 12.dp))
                Segmented(
                    listOf(
                        Triple("Clair", Icons.Rounded.LightMode, vm.themeMode == ThemeMode.Light),
                        Triple("Sombre", Icons.Rounded.DarkMode, vm.themeMode == ThemeMode.Dark),
                        Triple("Système", Icons.Rounded.BrightnessAuto, vm.themeMode == ThemeMode.System),
                    ),
                ) { vm.updateThemeMode(ThemeMode.entries[it]) }
            }
            Column(Modifier.fillMaxWidth().background(c.sf1).padding(16.dp)) {
                T("Couleurs", 16)
                T(
                    if (com.cardeck.app.ui.dynamicColorAvailable) "Celles de votre fond d'écran (Material You), ou une palette fixe"
                    else "Palette de l'application",
                    13, c.onv, modifier = Modifier.padding(top = 2.dp, bottom = 14.dp),
                )
                PalettePicker(vm.palette) { vm.updatePalette(it) }
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        BackBar("Paramètres", scroll.scrolledPast(), { vm.back() })
        // Largeur de lecture ; en paysage, deux colonnes de groupes pour tenir dans la faible hauteur d'un autoradio.
        // 960 dp au plus : volets d'environ 470 dp, cartes proches de leur largeur de téléphone (comme l'édition du véhicule).
        Column(Modifier.weight(1f).verticalScroll(scroll).readable(if (wide) 960.dp else ReadableWidth).padding(start = 16.dp, end = 16.dp, bottom = 32.dp)) {
            com.cardeck.app.ui.ScreenTitle("Paramètres", "CarDeck ${BuildConfig.VERSION_NAME}")
            SidePanes(wide, left = { garage() }) {
                appearance()
                BackupSection(vm)
                AppSection(vm)
            }
        }
    }

    // Véhicule supprimé : oublié, sinon la fenêtre reviendrait d'elle-même si une sauvegarde restaurée ramenait son numéro.
    LaunchedEffect(vehicles, vm.deleting) { if (!vm.deleting && vehicles.none { it.id == toDelete?.id }) toDelete = null }
    // La fenêtre se ferme quand le véhicule a disparu du garage.
    toDelete?.takeIf { v -> vm.deleting || vehicles.any { it.id == v.id } }?.let { v ->
        AlertDialog(
            onDismissRequest = { if (!vm.deleting) toDelete = null },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Supprimer « ${v.nickname} » ?", 22, lineHeight = 28) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    T("Le profil et toutes ses données (trajets, diagnostics, découvertes de l'explorateur, boîtier associé) seront définitivement supprimés.", 14, c.onv, lineHeight = 20)
                    DeleteStatus(vm)
                }
            },
            confirmButton = { TextButton({ vm.deleteVehicle(v.id) }, enabled = !vm.deleting) { T("Supprimer", 14, if (vm.deleting) c.onv else c.e, 600) } },
            dismissButton = { TextButton({ toDelete = null }, enabled = !vm.deleting) { T("Annuler", 14, c.p, 500) } },
        )
    }
}

/** Dans la fenêtre de confirmation d'une suppression : suppression en cours, ou ce qui l'a empêchée. */
@Composable
internal fun DeleteStatus(vm: AppViewModel) {
    val c = Cd.c
    if (vm.deleting) T("Suppression…", 13, c.p, 500)
    vm.deleteError?.let { T(it, 13, c.e, 500, lineHeight = 18) }
}

/** Sortie de veille par véhicule : à la connexion Bluetooth à l'appareil choisi (autoradio de la voiture). */
@Composable
private fun WakeSection(vm: AppViewModel, vehicles: List<VehicleProfile>) {
    val c = Cd.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val changes by vm.repo.changes.collectAsState()
    var editing by remember { mutableStateOf<VehicleProfile?>(null) }
    var battery by remember { mutableStateOf(com.cardeck.app.service.Wake.batteryOk(ctx)) }
    val batteryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { battery = com.cardeck.app.service.Wake.batteryOk(ctx) }
    fun askBattery() = batteryLauncher.launchOr(batteryIntent(ctx)) {
        // Demande directe absente de l'appareil : la liste des applications optimisées, si elle existe.
        batteryLauncher.launchOr(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) { vm.showSnack(NO_SUCH_SCREEN) }
    }
    fun label(w: WakeConfig) =
        if (w.btReady) "Bluetooth « ${w.btName} »" else if (w.bluetooth) "Bluetooth (appareil à choisir)" else "Jamais : je lance CarDeck moi-même"
    SectionLabel("Réveil automatique")
    Group {
        vehicles.forEach { v ->
            val w = remember(v.id, changes) { vm.repo.wake(v.id) }
            BackupRow(Icons.Rounded.Bluetooth, v.nickname, label(w), true) { editing = v }
        }
    }
    val anyAuto = remember(vehicles, changes) { vehicles.any { vm.repo.wake(it.id).any } }
    T(
        // Deux textes traduits séparément (assemblés, ils ne correspondraient à aucune ligne de la table).
        tr(
            "Après un trajet, ou 5 minutes sans rouler (hors de l'application), CarDeck se met en veille, sans notification. " +
                "Elle en sort quand vous l'ouvrez, ou à la connexion Bluetooth choisie ci-dessus.",
        ) + if (anyAuto && !battery) tr(" Pour cela, l'optimisation de batterie doit être désactivée pour CarDeck : touchez ici pour l'autoriser.") else "",
        12, if (anyAuto && !battery) c.e else c.onv, lineHeight = 16,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp).then(
            if (anyAuto && !battery) Modifier.clickable { askBattery() } else Modifier,
        ),
    )

    editing?.let { v ->
        var w by remember(v.id) { mutableStateOf(vm.repo.wake(v.id)) }
        // Relu au retour d'une fenêtre ou des réglages d'Android (autorisation donnée, Bluetooth activé, appareil appairé).
        var bt by remember(v.id) { mutableStateOf(pairedDevices(ctx, v.adapter?.address)) }
        fun reread() { bt = pairedDevices(ctx, v.adapter?.address) }
        androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { reread() }
        val askBluetooth = rememberPermissionRequest { reread() }
        val enableBluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { reread() }
        fun save(n: WakeConfig) {
            w = n
            vm.repo.setWake(v.id, n)
        }
        AlertDialog(
            onDismissRequest = { editing = null },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Réveil de ${v.nickname}", 22, lineHeight = 28) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    CheckRow("Bluetooth", "Réveil à la connexion à l'autoradio de la voiture", w.bluetooth) { save(w.copy(bluetooth = it)) }
                    if (w.bluetooth) {
                        bt.problem?.let { p ->
                            T(p.text, 12, c.e, lineHeight = 16, modifier = Modifier.padding(start = 36.dp, top = 4.dp))
                            if (p.action != null) Box(Modifier.padding(start = 24.dp)) {
                                com.cardeck.app.ui.TextBtn(p.action, {
                                    if (p == BtProblem.Refused) askBluetooth(com.cardeck.app.Perms.bluetooth, true)
                                    else enableBluetooth.launchOr(android.content.Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)) { vm.showSnack(NO_SUCH_SCREEN) }
                                })
                            }
                        }
                        bt.devices.forEach { (addr, name) ->
                            val sel = w.btAddress.equals(addr, ignoreCase = true)
                            Row(
                                Modifier.fillMaxWidth().padding(start = 28.dp).clip(RoundedCornerShape(12.dp)).clickable { save(w.copy(btAddress = addr, btName = name)) }
                                    .padding(vertical = 8.dp, horizontal = 8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(Modifier.size(20.dp).clip(CircleShape).border(2.dp, if (sel) c.p else c.onv, CircleShape), contentAlignment = Alignment.Center) {
                                    if (sel) Box(Modifier.size(10.dp).clip(CircleShape).background(c.p))
                                }
                                T(name, 15, lineHeight = 20)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton({
                    editing = null
                    if (w.any && !com.cardeck.app.service.Wake.batteryOk(ctx)) askBattery()
                }) { T("OK", 14, c.p, 600) }
            },
        )
    }
}

@Composable
private fun CheckRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { onChange(!checked) }.padding(vertical = 8.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        androidx.compose.material3.Checkbox(checked, onChange, colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = c.p, uncheckedColor = c.onv))
        Column(Modifier.weight(1f)) { T(title, 16); T(sub, 12, c.onv, lineHeight = 16) }
    }
}

@android.annotation.SuppressLint("BatteryLife")
private fun batteryIntent(ctx: android.content.Context) =
    android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, "package:${ctx.packageName}".toUri())

/** Pourquoi la liste des appareils Bluetooth est vide, et le bouton qui y remédie. */
internal enum class BtProblem(val text: String, val action: String?) {
    Absent("Ce téléphone n'a pas de Bluetooth.", null),
    Refused("CarDeck a besoin de l'autorisation Bluetooth pour lister les appareils appairés.", "Autoriser"),
    Off("Le Bluetooth est désactivé.", "Activer le Bluetooth"),
    Empty("Aucun appareil Bluetooth appairé : appairez d'abord le téléphone à l'autoradio.", null);

    companion object {
        /** Android renvoie une liste vide dans tous ces cas : ils sont distingués ici ([on] null = pas de Bluetooth). */
        fun of(granted: Boolean, on: Boolean?, empty: Boolean): BtProblem? = when {
            on == null -> Absent
            !granted -> Refused
            !on -> Off
            empty -> Empty
            else -> null
        }
    }
}

/** Appareils Bluetooth appairés au téléphone (adresse, nom), ou la raison pour laquelle il n'y en a pas. */
private class PairedDevices(val devices: List<Pair<String, String>>, val problem: BtProblem?)

/** Appareils appairés, sauf le boîtier OBD2 ([except]). */
@android.annotation.SuppressLint("MissingPermission")
private fun pairedDevices(ctx: android.content.Context, except: String?): PairedDevices {
    val granted = com.cardeck.app.Perms.bluetoothOk(ctx)
    val bt = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
    val list = if (!granted || bt == null) emptyList()
    else runCatching { bt.bondedDevices.map { it.address to (it.name ?: it.address) }.sortedBy { it.second.lowercase() } }.getOrDefault(emptyList())
        .filter { !it.first.equals(except, ignoreCase = true) }
    return PairedDevices(list, BtProblem.of(granted, bt?.isEnabled, list.isEmpty()))
}

/**
 * Sauvegarde de toutes les données (protection au choix) et restauration (remplace les données actuelles), toutes deux à
 * l'emplacement choisi une fois : un dossier du téléphone ou le serveur SMB.
 */
@Composable
private fun BackupSection(vm: AppViewModel) {
    val c = Cd.c
    // Gardé si l'écran est recréé (rotation, thème…) : la boîte de protection reste ouverte.
    var choosing by rememberSaveable { mutableStateOf(false) }
    var showPlace by remember { mutableStateOf(false) }
    var showSmb by remember { mutableStateOf(false) }
    var showFiles by remember { mutableStateOf(false) }
    var showAside by remember { mutableStateOf(false) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let { vm.setBackupFolder(it) } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.prepareRestore(it) } }
    val saveKey = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> uri?.let { vm.exportBackupKey(it) } }
    val openKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.importBackupKey(it) } }
    LaunchedEffect(Unit) { vm.loadSmb(); vm.loadBackupKey(); vm.loadBackupPlace(); vm.loadAsideExplorations() }
    val missing = { vm.showSnack(NO_SUCH_SCREEN) }
    val keyPrint = vm.backupKeyPrint
    val busy = vm.backupBusy
    val place = vm.backupPlaceLabel
    SectionLabel("Sauvegarde")
    Group {
        // Emplacement choisi une fois : les deux boutons suivants s'en servent, sans redemander où.
        BackupRow(
            Icons.Rounded.Folder, "Emplacement des sauvegardes",
            place ?: if (vm.backupFolderLost && vm.backupPlace == BackupPlace.Folder) "Le dossier n'est plus accessible : choisissez-le à nouveau"
            else "À choisir : un dossier du téléphone ou un serveur du réseau (NAS, PC)",
            busy == null,
        ) { showPlace = true }
        BackupRow(Icons.Rounded.Lock, "Sauvegarder les données", "Véhicules, trajets, diagnostics et réglages", busy == null) {
            if (place == null) showPlace = true else { vm.clearBackupKeyError(); choosing = true }
        }
        BackupRow(Icons.Rounded.Restore, "Restaurer une sauvegarde", "Remplace toutes les données actuelles", busy == null) {
            if (place == null) showPlace = true else { vm.refreshBackupFiles(); showFiles = true }
        }
        // Clé personnelle : créée une seule fois, puis son fichier-clé peut être enregistré à nouveau à tout moment.
        BackupRow(
            Icons.Rounded.Key, "Ma clé de sauvegarde",
            if (keyPrint != null) "Clé $keyPrint · enregistrer à nouveau son fichier-clé"
            else "Créer ma clé (une seule fois) et enregistrer son fichier-clé",
            busy == null,
        ) { vm.ensureBackupKey { name -> saveKey.launchOr(name, missing) } }
        if (keyPrint == null) {
            BackupRow(Icons.Rounded.UploadFile, "J'ai déjà un fichier-clé", "Reprendre la clé créée sur un autre téléphone", busy == null) {
                openKey.launchOr(arrayOf("*/*"), missing)
            }
        }
        val aside = vm.asideExplorations
        if (aside > 0) {
            BackupRow(
                Icons.Rounded.TravelExplore, "Explorations mises de côté",
                "$aside véhicule${if (aside > 1) "s" else ""} absent${if (aside > 1) "s" else ""} du garage · toucher pour les effacer",
                busy == null,
            ) { showAside = true }
        }
    }
    T(
        busy ?: "Au moment de sauvegarder, vous choisissez la protection : chiffrée avec votre clé, ou aucune.",
        12, if (busy != null) c.p else c.onv, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp), lineHeight = 16,
    )

    if (choosing) {
        BackupProtectionDialog(
            vm.personalLock(), busy == null, vm.backupKeyError,
            onCreateKey = { vm.ensureBackupKey { name -> saveKey.launchOr(name, missing) } },
            onDismiss = { choosing = false },
        ) { lock ->
            choosing = false
            vm.backupToPlace(lock)
        }
    }
    if (showPlace) {
        BackupPlaceDialog(
            vm, onDismiss = { showPlace = false },
            onFolder = { showPlace = false; pickFolder.launchOr(null, missing) },
            onServer = { showPlace = false; vm.clearSmbTest(); showSmb = true },
        )
    }
    if (showSmb) SmbDialog(vm, onDismiss = { showSmb = false })
    if (showFiles) {
        BackupFilesDialog(
            vm, onDismiss = { showFiles = false },
            onOther = { showFiles = false; open.launchOr(arrayOf("*/*"), missing) },
        ) { showFiles = false; vm.restoreFromPlace(it) }
    }

    if (showAside) {
        AlertDialog(
            onDismissRequest = { showAside = false },
            containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
            title = { T("Explorations mises de côté", 22, lineHeight = 28) },
            text = {
                T(
                    "Ces découvertes de l'explorateur sont celles de véhicules qui ne sont plus dans le garage. " +
                        "Elles reviennent d'elles-mêmes si vous restaurez une sauvegarde qui contient leur véhicule, sauf les plus anciennes, dont le véhicule n'était pas noté. " +
                        "Effacées, elles sont perdues.",
                    14, c.onv, lineHeight = 20,
                )
            },
            confirmButton = { TextButton({ showAside = false; vm.deleteAsideExplorations() }) { T("Effacer", 14, c.e, 600) } },
            dismissButton = { TextButton({ showAside = false }) { T("Annuler", 14, c.p, 500) } },
        )
    }

    vm.restoreRequest?.let { req -> RestoreDialog(vm, req) }
}

/**
 * Choix de l'emplacement des sauvegardes : un dossier du téléphone (sélecteur de dossier d'Android, carte SD ou clé USB comprises)
 * ou un serveur SMB du réseau. Toucher l'option active permet de changer de dossier ou de modifier le serveur.
 */
@Composable
private fun BackupPlaceDialog(vm: AppViewModel, onDismiss: () -> Unit, onFolder: () -> Unit, onServer: () -> Unit) {
    val c = Cd.c
    val place = vm.backupPlace
    val folder = vm.backupFolderLabel?.takeIf { !vm.backupFolderLost }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
        title = { T("Emplacement des sauvegardes", 22, lineHeight = 28) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T("Les sauvegardes y sont enregistrées, et la restauration y retrouve la liste des sauvegardes.", 12, c.onv, lineHeight = 16)
                ProtectionOption(
                    Icons.Rounded.Folder, "Dossier du téléphone",
                    if (folder != null) "« $folder » · toucher pour choisir un autre dossier"
                    else "Choisir un dossier : mémoire du téléphone, carte SD ou clé USB",
                    place == BackupPlace.Folder, true, onFolder,
                )
                ProtectionOption(
                    Icons.Rounded.Dns, "Serveur du réseau (SMB)",
                    vm.smb?.let { it.label + " · toucher pour modifier" } ?: "Un NAS ou un PC du réseau (partage Windows / Samba)",
                    place == BackupPlace.Server, true, onServer,
                )
            }
        },
        confirmButton = { TextButton(onDismiss) { T("Fermer", 14, c.p, 600) } },
    )
}

/**
 * Choix de la protection d'une nouvelle sauvegarde : clé personnelle ([personal], null si elle n'existe pas encore) ou aucune.
 * Sans clé, le bouton la crée d'abord ([onCreateKey], une seule fois, avec l'enregistrement de son fichier-clé) ; la boîte reste
 * ouverte et la sauvegarde se lance ensuite.
 */
@Composable
private fun BackupProtectionDialog(
    personal: BackupLock.Personal?, enabled: Boolean, error: String?,
    onCreateKey: () -> Unit, onDismiss: () -> Unit, onConfirm: (BackupLock) -> Unit,
) {
    val c = Cd.c
    var mode by rememberSaveable { mutableStateOf(BackupCrypto.MODE_KEY) }
    val createFirst = mode == BackupCrypto.MODE_KEY && personal == null
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
        title = { T("Protéger la sauvegarde", 22, lineHeight = 28) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                error?.let { T(it, 13, c.e, 500, lineHeight = 18) }
                ProtectionOption(
                    Icons.Rounded.Key, "Chiffrée avec ma clé",
                    if (personal != null) "Chiffrée (AES-256) avec votre clé personnelle, sans mot de passe. Illisible sans votre fichier-clé : " +
                        "sur un autre appareil, CarDeck le demandera pour restaurer."
                    else "Chiffrée (AES-256) avec votre clé personnelle, sans mot de passe. Votre clé n'existe pas encore : " +
                        "elle sera créée maintenant, une seule fois, et vous enregistrerez son fichier-clé. Gardez-le à part de vos sauvegardes.",
                    mode == BackupCrypto.MODE_KEY, true,
                ) { mode = BackupCrypto.MODE_KEY }
                ProtectionOption(
                    Icons.Rounded.LockOpen, "Sans protection", "Fichier en clair, aucun mot de passe. ⚠️ Toute personne qui récupère ce fichier " +
                        "peut lire toutes vos données : véhicules, trajets avec positions GPS, diagnostics, réglages.",
                    mode == BackupCrypto.MODE_PLAIN, true,
                ) { mode = BackupCrypto.MODE_PLAIN }
            }
        },
        confirmButton = {
            TextButton({
                when {
                    createFirst -> onCreateKey()
                    mode == BackupCrypto.MODE_PLAIN -> onConfirm(BackupLock.None)
                    personal != null -> onConfirm(personal)
                }
            }, enabled = enabled) {
                T(if (createFirst) "Créer ma clé" else "Sauvegarder", 14, c.p, 600)
            }
        },
        dismissButton = { TextButton(onDismiss) { T("Annuler", 14, c.p, 500) } },
    )
}

@Composable
private fun ProtectionOption(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(if (selected) c.pc else c.sf1)
            .clickable(enabled = enabled, onClick = onClick).padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ico(if (selected) Icons.Rounded.RadioButtonChecked else Icons.Rounded.RadioButtonUnchecked, 20, if (!enabled) c.onv else if (selected) c.opc else c.onv)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Ico(icon, 18, if (!enabled) c.onv else if (selected) c.opc else c.on)
                T(title, 15, if (!enabled) c.onv else if (selected) c.opc else c.on, 500)
            }
            T(sub, 12, if (selected) c.opc else c.onv, lineHeight = 16)
        }
    }
}

/** Réglage du serveur SMB : adresse, partage, dossier, compte ; essai de connexion avant d'enregistrer. */
@Composable
private fun SmbDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val c = Cd.c
    val saved = vm.smb
    var host by remember { mutableStateOf(saved?.let { it.host + if (it.port != 445) ":${it.port}" else "" }.orEmpty()) }
    var share by remember { mutableStateOf(saved?.share.orEmpty()) }
    var folder by remember { mutableStateOf(saved?.folder ?: SmbServer.DEFAULT_FOLDER) }
    var user by remember { mutableStateOf(saved?.user.orEmpty()) }
    var pw by remember { mutableStateOf("") }
    var domain by remember { mutableStateOf(saved?.domain.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val built = SmbServer.build(host, share, folder, user, pw, domain, saved)
    val test = vm.smbTest
    AlertDialog(
        onDismissRequest = { if (!vm.smbTesting) onDismiss() },
        containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
        title = { T("Serveur SMB", 22, lineHeight = 28) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T(
                    "Un NAS, un PC ou une box avec un partage de fichiers (SMB). Le téléphone doit être sur le même réseau, en Wi-Fi ou par VPN. " +
                        "Les échanges sont signés et le mot de passe est gardé chiffré sur ce téléphone, jamais dans les sauvegardes.",
                    12, c.onv, lineHeight = 16,
                )
                Field("Serveur (nom ou adresse IP)", host, { host = it; error = null; vm.clearSmbTest() })
                Field("Partage", share, { share = it; error = null; vm.clearSmbTest() })
                Field("Dossier (dans le partage)", folder, { folder = it; error = null; vm.clearSmbTest() })
                Field("Utilisateur", user, { user = it; error = null; vm.clearSmbTest() })
                Field("Mot de passe", pw, { pw = it; error = null; vm.clearSmbTest() }, password = true)
                if (saved != null && !vm.smbPasswordLost) T("Laissez vide pour garder le mot de passe enregistré.", 12, c.onv)
                if (vm.smbPasswordLost) T("Le mot de passe enregistré n'est plus lisible : saisissez-le à nouveau.", 12, c.e)
                Field("Domaine (facultatif)", domain, { domain = it; error = null; vm.clearSmbTest() })
                (error ?: built.error.takeIf { host.isNotBlank() && it != null && (share.isNotBlank() || user.isNotBlank()) })?.let { T(it, 13, c.e, 500) }
                if (vm.smbTesting) T("Essai de connexion…", 13, c.p, 500)
                test?.let { (ok, msg) -> T((if (ok) "✅ " else "❌ ") + com.cardeck.app.data.tr(msg), 13, if (ok) c.g else c.e, 500, lineHeight = 18) }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton({
                        val s = built.server
                        if (s == null) error = built.error else vm.testSmb(s)
                    }, enabled = !vm.smbTesting) { T("Tester la connexion", 14, c.p, 500) }
                    if (saved != null) TextButton({ vm.forgetSmb(); onDismiss() }, enabled = !vm.smbTesting) { T("Oublier", 14, c.e, 500) }
                }
            }
        },
        confirmButton = {
            TextButton({
                val s = built.server
                if (s == null) error = built.error else { vm.saveSmb(s); onDismiss() }
            }, enabled = !vm.smbTesting) { T("Enregistrer", 14, c.p, 600) }
        },
        dismissButton = { TextButton(onDismiss, enabled = !vm.smbTesting) { T("Annuler", 14, c.p, 500) } },
    )
}

/**
 * Sauvegardes présentes à l'emplacement choisi : toucher l'une d'elles prépare sa restauration. « Autre fichier » ouvre le
 * sélecteur de fichiers, pour une sauvegarde rangée ailleurs (reçue par e-mail, copiée à la main…).
 */
@Composable
private fun BackupFilesDialog(vm: AppViewModel, onDismiss: () -> Unit, onOther: () -> Unit, onPick: (BackupFile) -> Unit) {
    val c = Cd.c
    val files = vm.backupFiles
    val err = vm.backupListError
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
        title = { T("Restaurer une sauvegarde", 22, lineHeight = 28) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                vm.backupPlaceLabel?.let { T(it, 12, c.onv, lineHeight = 16) }
                when {
                    err != null -> T(err, 14, c.e, lineHeight = 20)
                    files == null -> T("Chargement…", 14, c.onv)
                    files.isEmpty() -> T("Aucune sauvegarde à cet emplacement pour l'instant.", 14, c.onv, lineHeight = 20)
                    else -> files.forEach { f ->
                        val date = java.text.SimpleDateFormat("d MMM yyyy HH:mm", com.cardeck.app.data.I18n.locale).format(java.util.Date(f.modified))
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(c.sf1).clickable { onPick(f) }.padding(12.dp),
                        ) {
                            T(date, 15, weight = 500)
                            T(f.name + " · " + sizeText(f.size), 12, c.onv)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { T("Fermer", 14, c.p, 600) } },
        dismissButton = { TextButton(onOther) { T("Autre fichier…", 14, c.p, 500) } },
    )
}

private fun sizeText(bytes: Long): String = when {
    bytes >= 1_000_000 -> fr(bytes / 1_000_000.0, 1) + " MB"
    else -> fr(maxOf(1L, bytes / 1000).toDouble(), 0) + " kB"
}

/** Confirmation de la restauration. */
@Composable
private fun RestoreDialog(vm: AppViewModel, req: AppViewModel.RestoreRequest) {
    val c = Cd.c
    val busy = vm.backupBusy != null
    val openKey = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.provideRestoreKey(it) } }
    AlertDialog(
        onDismissRequest = { if (!busy) vm.cancelRestore() },
        containerColor = c.sf3, titleContentColor = c.on, textContentColor = c.onv,
        title = { T("Restaurer cette sauvegarde ?", 22, lineHeight = 28) },
        text = {
            // Écran bas (téléphone couché, autoradio) : le texte défile, et l'avertissement vient en premier.
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                com.cardeck.app.ui.RefuseObscuredTouches()
                // En premier : visible sans défiler sur un écran peu haut (autoradio).
                vm.restoreError?.let { T(it, 14, c.e, 500, lineHeight = 20) }
                vm.backupBusy?.let { T(it, 13, c.p) }
                T("Toutes les données actuelles (véhicules, trajets, diagnostics, réglages) seront remplacées par celles de la sauvegarde.", 14, c.on, lineHeight = 20)
                T(
                    when (req.header.mode) {
                        BackupCrypto.MODE_PLAIN -> "🔓 Sauvegarde en clair (sans protection)."
                        else -> "🔑 Sauvegarde chiffrée avec une clé personnelle."
                    },
                    14, c.on, lineHeight = 20,
                )
                if (req.header.mode == BackupCrypto.MODE_PLAIN) {
                    // Sans protection, rien ne prouve d'où vient le fichier : boîtiers et réveil Bluetooth ne sont pas repris.
                    if (vm.backupKeyPrint != null) {
                        T("⚠️ Vos sauvegardes sont normalement chiffrées avec votre clé, pas celle-ci : son origine ne peut pas être vérifiée. Ne la restaurez que si vous l'avez faite vous-même.", 14, c.e, lineHeight = 20)
                    }
                    T("Les boîtiers OBD2 et le réveil Bluetooth ne sont pas repris d'une sauvegarde sans protection : réassociez-les après la restauration.", 14, c.onv, lineHeight = 20)
                }
                if (req.needsKey) T("Ce téléphone n'a pas la clé de cette sauvegarde : choisissez son fichier-clé pour continuer.", 14, c.on, lineHeight = 20)
                if (req.explored) T("Les découvertes de l'explorateur ne sont pas dans les sauvegardes : celles d'un véhicule absent de cette sauvegarde sont mises de côté, et reviennent si vous le restaurez.", 14, c.onv, lineHeight = 20)
            }
        },
        confirmButton = {
            if (req.needsKey) {
                TextButton({ openKey.launchOr(arrayOf("*/*")) { vm.showSnack(NO_SUCH_SCREEN) } }, enabled = !busy) { T("Choisir le fichier-clé", 14, c.p, 600) }
            } else {
                TextButton({ vm.restoreFrom() }, enabled = !busy) {
                    T(if (req.header.mode == BackupCrypto.MODE_PLAIN && vm.backupKeyPrint != null) "Restaurer quand même" else "Restaurer", 14, if (!busy) c.e else c.onv, 600)
                }
            }
        },
        dismissButton = { TextButton({ vm.cancelRestore() }, enabled = !busy) { T("Annuler", 14, c.p, 500) } },
    )
}

@Composable
private fun BackupRow(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, sub: String, enabled: Boolean, onClick: () -> Unit) {
    val c = Cd.c
    Row(
        Modifier.fillMaxWidth().background(c.sf1).clickable(enabled = enabled, onClick = onClick).heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Ico(icon, 22, if (enabled) c.p else c.onv)
        Column(Modifier.weight(1f)) { T(title, 16, if (enabled) c.on else c.onv); T(sub, 13, c.onv, lineHeight = 18) }
    }
}

/**
 * [left] puis [right] l'un sous l'autre, ou côte à côte (deux moitiés, écartées de [gap]) si [wide]. Toujours composés au
 * même endroit : en tournant l'écran, les états gardés (boîte de protection ouverte…) ne sont pas perdus.
 */
@Composable
internal fun SidePanes(wide: Boolean, gap: Dp = 24.dp, left: @Composable () -> Unit, right: @Composable () -> Unit) {
    Layout(content = { Column { left() }; Column { right() } }) { ms, cs ->
        if (wide) {
            val w = ((cs.maxWidth - gap.roundToPx()) / 2).coerceAtLeast(0)
            val ps = ms.map { it.measure(Constraints(minWidth = w, maxWidth = w)) }
            layout(cs.maxWidth, ps.maxOf { it.height }) {
                ps[0].placeRelative(0, 0)
                ps[1].placeRelative(cs.maxWidth - w, 0)
            }
        } else {
            val ps = ms.map { it.measure(Constraints(minWidth = cs.maxWidth, maxWidth = cs.maxWidth)) }
            layout(cs.maxWidth, ps.sumOf { it.height }) {
                ps[0].placeRelative(0, 0)
                ps[1].placeRelative(0, ps[0].height)
            }
        }
    }
}

@Composable
private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().rise().clip(RoundedCornerShape(24.dp)), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

/** Choix des couleurs : fond d'écran (Android 12 et plus), Rose ou Neutre ; aperçu en trois teintes. */
@Composable
private fun PalettePicker(selected: Palette, onSelect: (Palette) -> Unit) {
    val c = Cd.c
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val haptics = Cd.haptics
    val options = Palette.entries.filter { it != Palette.Dynamique || com.cardeck.app.ui.dynamicColorAvailable }
    // Au plus trois pastilles de 120 dp : sur un écran large, elles ne s'écartent pas (inchangé sur un téléphone).
    Row(Modifier.widthIn(max = 384.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        options.forEach { p ->
            val scheme = when (p) {
                // Proposée seulement à partir d'Android 12 (voir options) ; le test de version rassure lint.
                Palette.Dynamique -> if (android.os.Build.VERSION.SDK_INT >= 31) {
                    if (c.dark) androidx.compose.material3.dynamicDarkColorScheme(ctx) else androidx.compose.material3.dynamicLightColorScheme(ctx)
                } else if (c.dark) com.cardeck.app.ui.RoseDark else com.cardeck.app.ui.RoseLight
                Palette.Rose -> if (c.dark) com.cardeck.app.ui.RoseDark else com.cardeck.app.ui.RoseLight
                Palette.Neutre -> if (c.dark) com.cardeck.app.ui.NeutralDark else com.cardeck.app.ui.NeutralLight
            }
            val sel = p == selected
            val ring by androidx.compose.animation.animateColorAsState(if (sel) c.on else androidx.compose.ui.graphics.Color.Transparent, label = "pal")
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(20.dp)).clickable { if (!sel) { haptics.segment(); onSelect(p) } }.padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(64.dp).border(3.dp, ring, CircleShape).padding(6.dp).clip(CircleShape)) {
                    Column(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxWidth().weight(1f).background(scheme.primary))
                        Row(Modifier.fillMaxWidth().weight(1f)) {
                            Box(Modifier.weight(1f).fillMaxSize().background(scheme.primaryContainer))
                            Box(Modifier.weight(1f).fillMaxSize().background(scheme.tertiary))
                        }
                    }
                }
                T(p.label, 13, if (sel) c.on else c.onv, if (sel) 600 else 500, Modifier.padding(top = 6.dp))
            }
        }
    }
}
