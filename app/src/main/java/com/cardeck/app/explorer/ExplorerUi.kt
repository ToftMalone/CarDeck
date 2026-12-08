package com.cardeck.app.explorer

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred

/** État de l'explorateur affiché à l'écran (mis à jour depuis le travail en arrière-plan). */
class ExplorerUi : ExplorerListener {
    var running by mutableStateOf(false)
    var mode by mutableStateOf<String?>(null)
    var stepName by mutableStateOf("")
    var stepIndex by mutableIntStateOf(0)
    var stepTotal by mutableIntStateOf(0)
    var detailText by mutableStateOf<String?>(null)
    var progress by mutableStateOf<Float?>(null)
    /** Message de fin (null pendant le travail). */
    var done by mutableStateOf<String?>(null)
    /** Change à chaque fin d'exploration (relecture des résultats). */
    var refresh by mutableIntStateOf(0)
    val lines = mutableStateListOf<String>()
    /** Atelier : consigne affichée (position à prendre ou résultat d'un tour), en attente d'une réponse. */
    var prompt by mutableStateOf<WorkshopPrompt?>(null)
    @Volatile private var reply: CompletableDeferred<WorkshopAction>? = null

    fun reset() {
        mode = null; stepName = ""; stepIndex = 0; stepTotal = 0; detailText = null; progress = null; done = null
        prompt = null; reply = null
        lines.clear()
    }

    override suspend fun await(p: WorkshopPrompt): WorkshopAction {
        val r = CompletableDeferred<WorkshopAction>()
        reply = r
        prompt = p
        try {
            return r.await()
        } finally {
            if (reply === r) { reply = null; prompt = null }
        }
    }

    /** Réponse à la consigne affichée. */
    fun answer(a: WorkshopAction) { reply?.complete(a) }

    override fun step(index: Int, total: Int, name: String) { stepIndex = index; stepTotal = total; stepName = name }

    override fun detail(text: String?, progress: Float?) { detailText = text; this.progress = progress }

    override fun line(text: String) {
        lines.add(0, text)
        while (lines.size > 200) lines.removeAt(lines.lastIndex)
    }
}
