package com.cardeck.app.screens

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import com.cardeck.app.cardeck

/** Écran d'Android absent de l'appareil (autoradio allégé). */
internal const val NO_SUCH_SCREEN = "Cet appareil ne propose pas cet écran"

/**
 * Ouvre un écran d'Android (sélecteur de fichiers, réglages…). Certains autoradios ne l'ont pas : [missing] est alors appelé,
 * au lieu de fermer CarDeck.
 */
internal fun <I> ActivityResultLauncher<I>.launchOr(input: I, missing: () -> Unit) {
    runCatching { launch(input) }.onFailure { missing() }
}

/** Fiche de CarDeck dans les réglages d'Android (autorisations). */
internal fun openAppSettings(ctx: Context) {
    runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri())) }
        .onFailure { ctx.cardeck.vm.showSnack(NO_SUCH_SCREEN) }
}

/**
 * Reconnaît un refus définitif : Android répond « refusé » aussitôt, sans rien montrer, et ne propose plus d'explication.
 * Une réponse lente vient sans doute d'une fenêtre fermée sans choisir ; si elle se répète, c'est un appareil lent.
 */
internal class RefusalWatch {
    private var doubt = false

    /** Autorisations [refused] ; celles qu'Android peut encore expliquer avant ([before]) et après ([after]) la demande, durée [ms]. */
    fun forGood(refused: Collection<String>, before: Set<String>, after: Set<String>, ms: Long): Boolean {
        val silent = refused.isNotEmpty() && refused.none { it in before || it in after }
        val sure = silent && (ms < QUICK_MS || doubt)
        doubt = silent && !sure
        return sure
    }

    private companion object { const val QUICK_MS = 1_000L }
}

/**
 * Demande d'autorisations. La fonction renvoyée reçoit les autorisations et « bouton » : vrai si l'utilisateur vient de toucher
 * « Autoriser ». Après un refus définitif, ce bouton ouvre la fiche de CarDeck dans les réglages, seul endroit où changer d'avis.
 */
@Composable
internal fun rememberPermissionRequest(onResult: () -> Unit): (Array<String>, Boolean) -> Unit {
    val activity = LocalActivity.current
    val done by rememberUpdatedState(onResult)
    val ask = remember(activity) { Asking(activity) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { answers ->
        ask.answered(answers.filterValues { !it }.keys)
        done()
    }
    return remember(ask, launcher) { { list, button -> ask.starts(list, button); launcher.launch(list) } }
}

/** Demande en cours de [rememberPermissionRequest]. */
private class Asking(private val activity: Activity?) {
    private val watch = RefusalWatch()
    private var list = emptyArray<String>()
    private var button = false
    private var before = emptySet<String>()
    private var at = 0L

    private fun explainable() = list.filterTo(HashSet()) { p -> activity != null && ActivityCompat.shouldShowRequestPermissionRationale(activity, p) }

    fun starts(list: Array<String>, button: Boolean) {
        this.list = list
        this.button = button
        before = explainable()
        at = SystemClock.elapsedRealtime()
    }

    fun answered(refused: Set<String>) {
        if (!button || activity == null) return
        button = false
        if (watch.forGood(refused, before, explainable(), SystemClock.elapsedRealtime() - at)) openAppSettings(activity)
    }
}
