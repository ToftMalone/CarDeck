package com.cardeck.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView

/**
 * Refuse les touches quand une autre fenêtre recouvre celle-ci (tapjacking) : une application avec une surcouche ne peut pas
 * faire valider à l'insu de l'utilisateur. À appeler dans le contenu d'une boîte de confirmation sensible (effacement des
 * défauts, restauration, mise à jour) : la protection vaut pour toute la fenêtre de la boîte, le temps qu'elle est ouverte.
 */
@Composable
fun RefuseObscuredTouches() {
    val view = LocalView.current
    DisposableEffect(view) {
        val root = view.rootView
        val before = root.filterTouchesWhenObscured
        root.filterTouchesWhenObscured = true
        onDispose { root.filterTouchesWhenObscured = before }
    }
}
