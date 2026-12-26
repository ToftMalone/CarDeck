package com.cardeck.app.obd

import android.content.Context
import com.cardeck.app.cardeck
import com.cardeck.app.data.AdapterConfig
import com.cardeck.app.data.Transport
import com.cardeck.app.data.VehicleProfile
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlin.coroutines.cancellation.CancellationException

sealed interface ObdState {
    data object Idle : ObdState
    data class Connecting(val adapter: AdapterConfig) : ObdState
    data class Connected(val adapter: AdapterConfig, val version: String) : ObdState
    data class Failed(val adapter: AdapterConfig, val message: String) : ObdState
}

/** Ce que l'on sait du calculateur une fois le boîtier connecté : un boîtier qui marche ne veut pas dire que la voiture répond. */
enum class EcuState {
    /** Pas encore de réponse : prise de contact en cours. */
    Searching,

    /** La voiture n'a jamais répondu depuis la connexion. */
    Silent,

    /** Elle répondait, elle ne répond plus : contact coupé. */
    Off,
    Online,
}

/** Tentatives de connexion terminées, et la raison de l'échec de la dernière (null : réussie). */
data class Attempts(val count: Int = 0, val error: String? = null)

/** Connexion unique au boîtier OBD2 du véhicule actif ; toutes les commandes passent par [use], [poll] ou [useNow]. */
class ObdManager(private val ctx: Context) {
    private val gate = ObdGate()
    private var transport: ObdTransport? = null
    private var elm: Elm327? = null

    private val _state = MutableStateFlow<ObdState>(ObdState.Idle)
    val state: StateFlow<ObdState> = _state

    private val _attempts = MutableStateFlow(Attempts())
    val attempts: StateFlow<Attempts> = _attempts

    /** Réponse de la voiture, tenue à jour par le service. */
    val ecu = MutableStateFlow(EcuState.Searching)
    val protocol = MutableStateFlow<String?>(null)

    /** PIDs standard déclarés par le véhicule (null tant qu'on ne les a pas lus). */
    val supported = MutableStateFlow<Set<Int>?>(null)

    /** Dernières valeurs lues (id de donnée → valeur), partagées entre les écrans. */
    val live = MutableStateFlow<Map<String, Double>>(emptyMap())

    fun publish(values: List<Pair<String, Double>>) {
        if (values.isEmpty()) return
        live.value = live.value + values
        // Vitesse horodatée à la réception (horloge monotone), pour les chronos de la page Performances.
        values.firstOrNull { it.first == "std0D" }?.let { speedSamples.tryEmit(android.os.SystemClock.elapsedRealtime() to it.second) }
    }

    /** Chaque vitesse lue (instant en ms sur l'horloge monotone, km/h). */
    val speedSamples = kotlinx.coroutines.flow.MutableSharedFlow<Pair<Long, Double>>(extraBufferCapacity = 256)

    /** Page Performances ouverte : le service ne lit plus que la vitesse (et le régime de temps en temps), le plus vite possible. */
    @Volatile var perfMode = false

    /** Un chrono est en cours : rien d'autre que la vitesse ne doit être lu (une lecture lente fausserait la mesure). */
    @Volatile var perfBusy = false

    /** Tant que l'appelant est actif (écran affiché), s'assure que le service lit les données en permanence. */
    suspend fun keepReading() {
        if (com.cardeck.app.service.TripService.live.value == null) com.cardeck.app.service.TripService.start(ctx)
        awaitCancellation()
    }

    /** Qui garde le boîtier pour lui (exploration, terminal, diagnostic) : les lectures du service sont en pause. */
    val users: StateFlow<Set<ObdUser>> = gate.users

    /** Une demande de l'utilisateur attend le boîtier. */
    val wanted: Boolean get() = gate.wanted

    /** Pendant une exploration (balayage ou enregistrement), le service de trajets laisse la main à l'explorateur. */
    var exploring: Boolean
        get() = ObdUser.Explorer in users.value
        set(on) = gate.mark(ObdUser.Explorer, on)

    /** Terminal OBD en cours d'utilisation : il a le boîtier pour lui, comme l'explorateur. */
    var terminal: Boolean
        get() = ObdUser.Terminal in users.value
        set(on) = gate.mark(ObdUser.Terminal, on)

    /** Diagnostic en cours (1 à 2 minutes) : même chose. */
    var diagnosing: Boolean
        get() = ObdUser.Diagnostic in users.value
        set(on) = gate.mark(ObdUser.Diagnostic, on)

    /** Pendant l'appairage, le service de trajets laisse la main à l'écran d'appairage. */
    @Volatile var pairing = false

    val connectedAddress: String? get() = (_state.value as? ObdState.Connected)?.adapter?.address

    /** Véhicule et modèle dont les réglages ont servi à établir la liaison (null : aucun, lecture du VIN). */
    @Volatile private var linkProfile: Pair<Long, String>? = null

    /** La liaison en cours est bien celle de ce véhicule : même boîtier, et réglages de son modèle. */
    fun linkedTo(v: VehicleProfile): Boolean =
        connectedAddress != null && connectedAddress == v.adapter?.address && linkProfile == v.id to v.templateId

    /**
     * Connexion demandée par la page d'appairage : toujours refaite. [vehicle] : véhicule qui recevra le boîtier (null quand
     * il n'existe pas encore, lecture du VIN).
     */
    suspend fun connect(a: AdapterConfig, vehicle: VehicleProfile?): Result<String> = gate.inTurn { connectLocked(a, vehicle) }

    /**
     * Connexion du service, seul maître de la liaison en dehors de l'appairage : rien n'est refait si elle existe déjà pour ce
     * véhicule. Null si le boîtier est pris (exploration, appairage…).
     */
    suspend fun serve(v: VehicleProfile): Result<String>? {
        val a = v.adapter ?: return null
        return gate.yielding({ taken }) {
            if (pairing) null
            else (_state.value as? ObdState.Connected)?.takeIf { linkedTo(v) }?.let { Result.success(it.version) } ?: connectLocked(a, v)
        }?.value
    }

    private suspend fun connectLocked(a: AdapterConfig, vehicle: VehicleProfile?): Result<String> {
        closeLocked()
        _state.value = ObdState.Connecting(a)
        val t = when (a.transport) {
            Transport.Classic -> ClassicTransport(ctx, a.address)
            Transport.Ble -> BleTransport(ctx, a.address)
            Transport.Wifi -> {
                // Contrôle à chaque connexion : l'adresse peut venir d'une sauvegarde restaurée.
                val (host, port) = WifiAddress.parse(a.address) ?: return failed(a, java.io.IOException(WifiAddress.REFUSED))
                WifiTransport(ctx, host, port)
            }
        }
        try {
            t.open()
            val e = Elm327(t)
            // Réglages du modèle du véhicule. Lecture seule pour toutes les voitures : liste blanche des services de lecture,
            // plus l'effacement des codes défaut demandé par l'utilisateur.
            val tpl = vehicle?.template
            e.readOnly = true
            e.ecuNames = tpl?.ecuNames.orEmpty()
            // Protocole du modèle, sinon le dernier trouvé pour cette voiture ; la voiture n'est interrogée qu'ensuite, par
            // une prise de contact ([Elm327.contact]) : muette, elle ne fait jamais échouer la connexion au boîtier.
            val known = tpl?.elmProtocol ?: vehicle?.let { memory().getString(memoryKey(it.id, a.address), null) }
            e.init(known, tpl?.elmInit.orEmpty())
            if (e.unformatted) throw java.io.IOException("Le boîtier n'a pas redémarré correctement : débranchez-le, puis rebranchez-le")
            transport = t
            elm = e
            linkProfile = vehicle?.let { it.id to it.templateId }
            protocolKnown = known != null
            _state.value = ObdState.Connected(a, e.version)
            _attempts.update { Attempts(it.count + 1) }
            return Result.success(e.version)
        } catch (c: CancellationException) {
            runCatching { t.close() }
            _state.value = ObdState.Idle
            throw c
        } catch (x: Exception) {
            runCatching { t.close() }
            return failed(a, if (x is SecurityException) java.io.IOException("CarDeck n'a pas l'autorisation d'utiliser le Bluetooth", x) else x)
        }
    }

    private fun failed(a: AdapterConfig, x: Exception): Result<String> {
        val why = x.message ?: "Connexion impossible"
        _state.value = ObdState.Failed(a, why)
        _attempts.update { Attempts(it.count + 1, why) }
        return Result.failure(x)
    }

    /** Dernier protocole trouvé pour une voiture avec un boîtier, gardé à part des réglages (jamais dans une sauvegarde). */
    private fun memory() = ctx.getSharedPreferences("cardeck_liaison", Context.MODE_PRIVATE)
    private fun memoryKey(vehicleId: Long, address: String) = "protocole_${vehicleId}_$address"

    /** Le protocole de cette voiture est connu (modèle, connexion précédente, ou réponse pendant cette liaison). */
    @Volatile var protocolKnown = false
        private set

    /** Le boîtier est gardé par quelqu'un d'autre que le service : il ne l'attend pas. */
    private val taken: Boolean get() = pairing || users.value.isNotEmpty()

    /** Exécute un échange avec le boîtier. Renvoie null si non connecté ou si la liaison est perdue. */
    suspend fun <T> use(block: suspend (Elm327) -> T): T? = gate.inTurn { exchange(block) }

    /**
     * Lecture du service : comme [use], mais renvoie aussi null, sans attendre, si le boîtier est pris (diagnostic,
     * exploration, terminal, appairage). Le trajet en cours n'est donc jamais bloqué derrière eux.
     */
    suspend fun <T> poll(block: suspend (Elm327) -> T): T? = gate.yielding({ taken }) { exchange(block) }?.value

    /**
     * Échange à faire tout de suite ou pas du tout (effacement des défauts…) : [Now.Busy] si le boîtier est pris. La demande
     * ne part alors jamais plus tard toute seule. [user] : à qui est le boîtier pendant l'échange, s'il est long.
     */
    suspend fun <T> useNow(user: ObdUser? = null, block: suspend (Elm327) -> T): Now<T> {
        val turn = gate.now(user) { exchange(block) } ?: return Now.Busy(users.value.firstOrNull()?.refusal ?: "Le boîtier est occupé : réessayez dans un instant")
        return Now.Done(turn.value)
    }

    sealed interface Now<out T> {
        /** Demande refusée, avec la raison à afficher. */
        data class Busy(val reason: String) : Now<Nothing>

        /** Échange fait ; [value] null si le boîtier n'est pas connecté ou si la liaison est perdue. */
        data class Done<T>(val value: T?) : Now<T>
    }

    private suspend fun <T> exchange(block: suspend (Elm327) -> T): T? {
        val e = elm ?: return null
        return try {
            block(e).also {
                // Remise à zéro ratée : ce boîtier refuserait toute demande, sans jamais paraître déconnecté.
                if (e.unformatted) throw java.io.IOException("Le boîtier n'a pas redémarré correctement : débranchez-le, puis rebranchez-le")
                noteProtocol(e)
            }
        } catch (c: CancellationException) {
            // Diagnostic abandonné (CarDeck balayée des applis récentes…) au milieu de ses réglages : la voiture paraîtrait
            // muette. La liaison est fermée, le suivi la refait. Exploration et terminal remettent le boîtier à zéro eux-mêmes.
            if (e.unsettled) {
                closeLocked()
                _state.value = ObdState.Idle
            }
            throw c
        } catch (x: Exception) {
            val a = (_state.value as? ObdState.Connected)?.adapter
            closeLocked()
            _state.value = if (a != null) ObdState.Failed(a, x.message ?: "Connexion perdue") else ObdState.Idle
            null
        }
    }

    /** Protocole affiché dès que la voiture a répondu, et retenu pour la prochaine connexion. */
    private fun noteProtocol(e: Elm327) {
        val found = e.foundProtocol ?: return
        protocol.value = e.protocolName.ifBlank { protocol.value }
        protocolKnown = true
        val key = memoryKey(linkProfile?.first ?: return, connectedAddress ?: return)
        if (memory().getString(key, null) != found) memory().edit().putString(key, found).apply()
    }

    /** Coupe la liaison ; [only], vérifié une fois le boîtier libre, permet d'y renoncer. */
    suspend fun disconnect(only: () -> Boolean = { true }) = gate.inTurn {
        if (only()) {
            closeLocked()
            _state.value = ObdState.Idle
        }
    }

    /**
     * Page d'appairage ouverte : un boîtier BLE connecté n'émet plus d'annonces et resterait introuvable. Il est libéré ; les
     * autres gardent leur liaison (le Bluetooth classique et le Wi-Fi n'en ont pas besoin pour être choisis).
     */
    suspend fun releaseBle() = disconnect { pairing && (_state.value as? ObdState.Connected)?.adapter?.transport == Transport.Ble }

    private fun closeLocked() {
        runCatching { transport?.close() }
        transport = null
        elm = null
        linkProfile = null
        ecu.value = EcuState.Searching
        protocol.value = null
        supported.value = null
        live.value = emptyMap()
    }
}
