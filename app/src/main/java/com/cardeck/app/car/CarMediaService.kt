package com.cardeck.app.car

import android.app.PendingIntent
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.MediaDescription
import android.media.MediaMetadata
import android.media.browse.MediaBrowser.MediaItem
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.service.media.MediaBrowserService
import com.cardeck.app.BuildConfig
import com.cardeck.app.MainActivity
import com.cardeck.app.cardeck
import com.cardeck.app.data.Gauge
import com.cardeck.app.data.tr
import com.cardeck.app.obd.ObdState
import com.cardeck.app.service.TripService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Service média d'Android Auto : sert l'arborescence de [CarMedia] (onglets, listes de données) et tient à jour l'écran
 * de lecture (donnée choisie en grand, avec sa jauge en guise de pochette). Aucun son n'est joué. Les données sont celles
 * que le service de trajets lit déjà en permanence : ce service ne parle jamais au boîtier.
 */
class CarMediaService : MediaBrowserService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSession

    /** Donnée affichée par l'écran de lecture (identifiant d'élément), null : la vitesse. */
    private var focus: String? = null

    /** « Pause » demandée sur l'écran de la voiture : l'affichage est figé jusqu'à « Lecture ». */
    private var paused = false

    /** Listes déjà envoyées à Android Auto : une liste n'est renvoyée que si son contenu a changé. */
    private val sent = HashMap<String, List<CarMedia.Node>>()
    private var lastPlaying: CarMedia.Playing? = null
    private var lastState = -1
    private var tick = 0

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "CarDeck").apply {
            setCallback(callback)
            setSessionActivity(PendingIntent.getActivity(this@CarMediaService, 0, Intent(this@CarMediaService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        }
        sessionToken = session.sessionToken
        refresh()
        session.isActive = true
        wake()
        scope.launch {
            while (isActive) {
                delay(REFRESH_MS)
                refresh()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        session.isActive = false
        session.release()
        super.onDestroy()
    }

    /** Relance le suivi du véhicule s'il est arrêté (veille) : c'est lui qui se connecte au boîtier et lit les données. */
    private fun wake() {
        if (TripService.live.value == null) TripService.start(this)
    }

    // ------------------------------------------------------------ Arborescence

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        if (!allowed(clientPackageName, clientUid)) return null
        // Listes (et non grilles) pour les rubriques comme pour les données : les valeurs se lisent d'un coup d'œil.
        val extras = Bundle().apply {
            putBoolean(CONTENT_STYLE_SUPPORTED, true)
            putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_LIST)
            putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_LIST)
        }
        return BrowserRoot(CarMedia.ROOT, extras)
    }

    /** Android Auto, le système et CarDeck elle-même ; toute application dans la version de développement (outils de test). */
    private fun allowed(pkg: String, uid: Int): Boolean =
        BuildConfig.DEBUG || uid == Process.myUid() || uid == Process.SYSTEM_UID || pkg in CLIENTS

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        if (parentId != CarMedia.ROOT) wake()
        val nodes = CarMedia.children(parentId, state())
        if (nodes == null) { result.sendResult(null); return }
        sent[parentId] = nodes
        result.sendResult(nodes.mapTo(ArrayList()) { item(it) })
    }

    private fun item(n: CarMedia.Node): MediaItem {
        val d = MediaDescription.Builder().setMediaId(n.id).setTitle(n.title).setSubtitle(n.subtitle)
        if (n.icon != 0) d.setIconUri(Uri.parse("android.resource://$packageName/drawable/${resources.getResourceEntryName(n.icon)}"))
        return MediaItem(d.build(), if (n.browsable) MediaItem.FLAG_BROWSABLE else MediaItem.FLAG_PLAYABLE)
    }

    // ------------------------------------------------------------ État et écran de lecture

    private fun state(): CarMedia.State {
        val app = cardeck
        val v = app.repo.active
        val connected = v?.adapter != null && app.obd.state.value is ObdState.Connected && app.obd.connectedAddress == v.adapter.address
        return CarMedia.State(v, connected, app.obd.supported.value, app.obd.live.value, TripService.live.value)
    }

    /** Appelé chaque seconde : écran de lecture et listes ouvertes suivent les dernières valeurs lues. */
    private fun refresh() {
        val s = state()
        val p = CarMedia.playing(s, focus)
        val st = when {
            !p.live -> PlaybackState.STATE_PAUSED
            paused -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_PLAYING
        }
        // En pause, l'affichage reste figé sur la dernière valeur ; un état « rien à lire » s'affiche toujours.
        val show = if (paused && p.live) lastPlaying?.takeIf { it.live } ?: p else p
        if (show != lastPlaying) {
            lastPlaying = show
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_MEDIA_ID, show.id)
                    .putString(MediaMetadata.METADATA_KEY_TITLE, show.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, show.subtitle)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, show.title)
                    .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, show.subtitle)
                    .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art(show))
                    .build(),
            )
        }
        if (st != lastState) {
            lastState = st
            var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY_FROM_MEDIA_ID
            if (p.live) actions = actions or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
            session.setPlaybackState(
                PlaybackState.Builder().setActions(actions)
                    .setState(st, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (st == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime())
                    .build(),
            )
        }
        // Listes ouvertes : renvoyées seulement si une valeur a bougé (Android Auto les redemande alors), et pas plus d'une
        // fois toutes les [LIST_EVERY] secondes : une liste rechargée sans cesse serait pénible à parcourir.
        if (paused || ++tick % LIST_EVERY != 0) return
        for ((parent, old) in sent.entries.toList()) {
            if (parent == CarMedia.ROOT) continue
            val now = CarMedia.children(parent, s) ?: continue
            if (now != old) { sent[parent] = now; notifyChildrenChanged(parent) }
        }
    }

    private val callback = object : MediaSession.Callback() {
        override fun onPlay() { paused = false; wake(); refresh() }
        override fun onPause() { paused = true; refresh() }
        override fun onStop() { paused = true; refresh() }
        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            if (CarMedia.isGauge(mediaId)) focus = mediaId
            paused = false
            wake()
            refresh()
        }
        override fun onSkipToNext() = skip(1)
        override fun onSkipToPrevious() = skip(-1)
    }

    private fun skip(step: Int) {
        CarMedia.next(state(), focus, step)?.let { focus = it }
        paused = false
        refresh()
    }

    // ------------------------------------------------------------ « Pochette » : la donnée en grand, avec sa jauge

    private fun art(p: CarMedia.Playing): Bitmap {
        val size = ART_PX
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(BG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; color = FG; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val g = p.gauge
        if (g == null) {
            fit(text, p.title, size * .84f, size * .09f)
            c.drawText(p.title, size / 2f, size / 2f, text)
            return bmp
        }
        // Arc de 270° : fond gris, puis part remplie selon la place de la valeur dans la plage de la donnée.
        val stroke = size * .07f
        val box = RectF(size * .12f, size * .12f, size * .88f, size * .88f)
        val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke; strokeCap = Paint.Cap.ROUND; color = TRACK }
        c.drawArc(box, 135f, 270f, false, arc)
        fraction(g)?.let { f ->
            arc.color = ACCENT
            if (f > 0f) c.drawArc(box, 135f, 270f * f, false, arc)
        }
        val value = if (g.def.states != null) p.title else g.value?.takeIf { !it.isNaN() }?.let { g.def.text(it) } ?: CarMedia.NO_VALUE
        fit(text, value, size * .56f, size * .26f)
        c.drawText(value, size / 2f, size * .5f + text.textSize * .32f, text)
        val small = Paint(text).apply { color = FG_DIM; typeface = Typeface.DEFAULT }
        if (g.def.states == null && g.def.unit.isNotBlank()) {
            val unit = tr(g.def.unit)
            fit(small, unit, size * .5f, size * .08f)
            c.drawText(unit, size / 2f, size * .68f, small)
        }
        val label = tr(g.def.label)
        fit(small, label, size * .6f, size * .065f)
        c.drawText(label, size / 2f, size * .9f, small)
        return bmp
    }

    /** Place de la valeur dans la plage de la donnée (0..1), null si elle n'est pas connue. */
    private fun fraction(g: Gauge): Float? {
        val v = g.value?.takeIf { !it.isNaN() } ?: return null
        val span = g.def.max - g.def.min
        if (span <= 0) return null
        return ((v - g.def.min) / span).coerceIn(0.0, 1.0).toFloat()
    }

    /** Plus grande taille de texte (au plus [max]) qui tient dans [width]. */
    private fun fit(p: Paint, s: String, width: Float, max: Float) {
        p.textSize = max
        val w = p.measureText(s)
        if (w > width) p.textSize = max * width / w
    }

    private companion object {
        const val REFRESH_MS = 1_000L
        const val LIST_EVERY = 3
        const val ART_PX = 512

        const val BG = 0xFF101418.toInt()
        const val FG = 0xFFFFFFFF.toInt()
        const val FG_DIM = 0xFFB4BCC4.toInt()
        const val TRACK = 0xFF2A3138.toInt()
        const val ACCENT = 0xFF3DDC97.toInt()

        // Styles de contenu des applications média pour voitures (clés publiques d'Android Auto).
        const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        const val CONTENT_STYLE_LIST = 1

        /** Applications autorisées à lire les listes : Android Auto, son simulateur, l'assistant, l'interface du système. */
        val CLIENTS = setOf(
            "com.google.android.projection.gearhead",
            "com.google.android.projection.gearhead.emulator",
            "com.google.android.projection.gearhead.phone",
            "com.google.android.googlequicksearchbox",
            "com.google.android.carassistant",
            "com.google.android.autosimulator",
            "com.android.systemui",
        )
    }
}
