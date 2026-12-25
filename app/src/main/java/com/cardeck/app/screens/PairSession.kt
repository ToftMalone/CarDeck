package com.cardeck.app.screens

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.cardeck.app.data.AdapterConfig
import kotlinx.coroutines.Job

/**
 * Appairage en cours : choix, essai de connexion et résultat. Gardé par le ViewModel et non par l'écran, qui est recréé à la
 * rotation et retiré pendant le guide de la prise. [visit] : une ouverture de la page (une nouvelle visite repart de zéro).
 */
class PairSession(val visit: Long) {
    var mode by mutableIntStateOf(0) // 0 = Bluetooth, 1 = BLE, 2 = Wi-Fi
    var host by mutableStateOf("192.168.0.10")
    var port by mutableStateOf("35000")
    internal val found = mutableStateListOf<Found>()
    /** « Relancer » : change à chaque nouvelle recherche demandée. */
    var scanKey by mutableIntStateOf(0)
    var selected by mutableStateOf<String?>(null)
    var connecting by mutableStateOf(false)
    var connected by mutableStateOf<AdapterConfig?>(null)
    var info by mutableStateOf<String?>(null)
    var vin by mutableStateOf<String?>(null)
    var error by mutableStateOf<String?>(null)

    /** Essai de connexion en cours. */
    var attempt: Job? = null

    /** Recherche déjà faite, pour ne pas la relancer quand l'écran est seulement recréé. */
    private var searched: Pair<Int, Int>? = null

    /**
     * Une recherche doit-elle partir ? Pas si l'écran vient seulement d'être recréé (rotation, guide de la prise) pendant un
     * essai ou après sa réussite : elle gênerait la liaison et viderait la liste.
     */
    fun startsSearch(): Boolean {
        val now = mode to scanKey
        if (now == searched && (connecting || connected != null)) return false
        searched = now
        return true
    }

    /** Suite à donner quand CarDeck passe en arrière-plan, page d'appairage ouverte ; [forVin] : appairage pour lire le VIN. */
    fun whenHidden(forVin: Boolean): Hidden = when {
        connecting -> Hidden.Wait
        // Pour le VIN, le véhicule n'existe pas encore : rien à associer.
        connected != null && !forVin -> Hidden.Link
        else -> Hidden.Release
    }

    /** Laisser finir l'essai ; associer le boîtier connecté, comme « Continuer » ; rendre la main au suivi des trajets. */
    enum class Hidden { Wait, Link, Release }
}
