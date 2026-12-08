package com.cardeck.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.os.Build
import android.view.SurfaceView
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.window.SplashScreenView
import androidx.annotation.RequiresApi

/**
 * Sortie de l'écran de démarrage (Android 12 et plus). L'icône animée (splash_icon_animated) va au
 * bout de son animation : l'application est souvent prête avant, et le système la couperait net.
 * Puis l'écran s'efface pendant que l'icône grossit un peu, comme si la voiture continuait d'avancer.
 * Dès qu'on écoute la sortie, le système ne retire plus l'écran de lui-même : [SplashScreenView.remove]
 * est garanti, même en cas d'erreur, et l'attente est plafonnée. [host] porte l'attente (une vue
 * attachée à la fenêtre).
 */
@RequiresApi(Build.VERSION_CODES.S)
internal fun leaveSplashScreen(splash: SplashScreenView, host: View) {
    try {
        // Animations coupées dans les réglages du téléphone : l'icône ne bouge pas, rien à attendre.
        // iconAnimationStart vient d'Instant.now() côté système : même horloge que currentTimeMillis.
        val wait = if (!ValueAnimator.areAnimatorsEnabled()) 0L
        else splashWaitMs(splash.iconAnimationStart?.toEpochMilli(), splash.iconAnimationDuration?.toMillis(), System.currentTimeMillis())
        val icon = splash.iconView
        val exit = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SPLASH_EXIT_MS
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                runCatching {
                    // Par View.setAlpha, jamais par animate(), qui la contourne : c'est là que SplashScreenView
                    // transmet l'opacité à l'icône animée, une SurfaceView (une surface ne suit pas d'elle-même
                    // l'opacité de ses parents)… mais en la multipliant à chaque appel : l'icône s'effacerait bien
                    // avant le fond. On lui redonne la bonne. Une icône ordinaire suit l'opacité de l'écran.
                    splash.alpha = 1f - f
                    if (icon is SurfaceView) icon.alpha = 1f - f
                    icon?.scaleX = 1f + SPLASH_ICON_GROWTH * f
                    icon?.scaleY = 1f + SPLASH_ICON_GROWTH * f
                }.onFailure { anim.cancel() }
            }
            // Appelé aussi après une annulation.
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    splash.remove()
                }
            })
        }
        host.postDelayed({ runCatching { exit.start() }.onFailure { splash.remove() } }, wait)
    } catch (e: Exception) {
        splash.remove()
    }
}

/**
 * Attente avant d'effacer l'écran de démarrage : ce qui reste de l'animation de l'icône, commencée à
 * [startMs] pour [durationMs], plafonné à [SPLASH_MAX_WAIT_MS] ; rien si on ne sait pas quand elle a commencé.
 */
internal fun splashWaitMs(startMs: Long?, durationMs: Long?, nowMs: Long): Long =
    if (startMs == null || durationMs == null) 0L
    else (startMs + durationMs - nowMs).coerceIn(0L, SPLASH_MAX_WAIT_MS)

/** Attente maximale de la fin de l'animation de l'icône (1 000 ms, plus de la marge). */
internal const val SPLASH_MAX_WAIT_MS = 1_200L

/** Durée de l'effacement de l'écran de démarrage. */
internal const val SPLASH_EXIT_MS = 280L

/** L'icône grossit de 15 % pendant que l'écran s'efface. */
internal const val SPLASH_ICON_GROWTH = 0.15f
