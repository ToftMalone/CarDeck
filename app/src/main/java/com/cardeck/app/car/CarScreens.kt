package com.cardeck.app.car

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.car.app.versioning.CarAppApiLevels
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cardeck.app.BuildConfig
import com.cardeck.app.cardeck
import com.cardeck.app.obd.ObdState
import com.cardeck.app.service.TripService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/*
 * CarDeck sur l'écran de la voiture (Android Auto), avec les écrans à modèles de la Car App Library : accueil, tableaux de
 * bord en grille, données en listes. Les données sont celles que le service de trajets lit déjà en permanence : ces
 * écrans ne parlent jamais au boîtier.
 *
 * Android Auto n'affiche une application à modèles que si elle vient d'une source de confiance (Google Play).
 */

/** Point d'entrée d'Android Auto. */
class CarDeckCarService : CarAppService() {
    /** Android Auto et les hôtes connus de la bibliothèque ; tout hôte dans la version de développement (simulateur DHU). */
    override fun createHostValidator(): HostValidator =
        if (BuildConfig.DEBUG) HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        else HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen {
            // Suivi du véhicule relancé s'il est en veille : c'est lui qui se connecte au boîtier et lit les données.
            if (TripService.live.value == null) TripService.start(carContext)
            return HomeCarScreen(carContext)
        }
    }
}

/** Écran redessiné quand son contenu ([snapshot]) change, vérifié chaque seconde tant qu'il est affiché. */
internal abstract class LiveCarScreen(ctx: CarContext) : Screen(ctx) {
    private var shown: Any? = Unit

    protected abstract fun snapshot(): Any?

    protected fun state(): CarContent.State {
        val app = carContext.cardeck
        val v = app.repo.active
        val connected = v?.adapter != null && app.obd.state.value is ObdState.Connected && app.obd.connectedAddress == v.adapter.address
        return CarContent.State(v, connected, app.obd.supported.value, app.obd.live.value, TripService.live.value)
    }

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val s = snapshot()
                    if (s != shown) {
                        shown = s
                        invalidate()
                    }
                    delay(REFRESH_MS)
                }
            }
        }
    }

    /** Nombre maximal d'éléments d'une liste ou d'une grille sur cet écran de voiture. */
    protected fun limit(type: Int): Int =
        if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
            runCatching { carContext.getCarService(ConstraintManager::class.java).getContentLimit(type) }.getOrDefault(DEFAULT_LIMIT)
        } else DEFAULT_LIMIT

    protected fun toast(msg: String) = CarToast.makeText(carContext, msg, CarToast.LENGTH_LONG).show()

    private companion object {
        const val REFRESH_MS = 1_000L
        const val DEFAULT_LIMIT = 6
    }
}

/**
 * Accueil : une ligne d'état (véhicule, liaison, trajet en cours), puis les rubriques. Le nombre de lignes et leurs titres
 * ne changent jamais : seul le texte d'état bouge, ce qu'Android Auto compte comme un simple rafraîchissement.
 */
internal class HomeCarScreen(ctx: CarContext) : LiveCarScreen(ctx) {
    override fun snapshot(): Any? = state().let { it.vehicle?.nickname to CarContent.status(it) }

    override fun onGetTemplate(): Template {
        val s = state()
        val list = ItemList.Builder()
        list.addItem(Row.Builder().setTitle(s.vehicle?.nickname ?: "CarDeck").addText(CarContent.status(s)).build())
        for (tab in CarContent.tabs()) {
            list.addItem(
                Row.Builder().setTitle(tab.title).setImage(CarIcons.of(tab.icon!!)).setBrowsable(true)
                    .setOnClickListener {
                        // Rien à lire : on le dit, sans ouvrir un écran vide.
                        val now = state()
                        val blocked = CarContent.blocked(now)
                        if (blocked != null) toast("${blocked.first} · ${blocked.second}")
                        else screenManager.push(if (tab.id == CarContent.DATA) ListCarScreen(carContext, tab.id, tab.title) else GridCarScreen(carContext, tab.id, tab.title))
                    }.build(),
            )
        }
        return ListTemplate.Builder().setTitle("CarDeck").setHeaderAction(Action.APP_ICON).setSingleList(list.build()).build()
    }
}

/** Contenu d'une rubrique ; quand il n'y a plus rien à lire (liaison perdue…), retour à l'accueil, qui dit pourquoi. */
internal abstract class ContentCarScreen(ctx: CarContext, protected val parent: String, protected val title: String) : LiveCarScreen(ctx) {
    /** Dernier contenu connu : gardé à l'écran le temps de revenir à l'accueil. */
    private var last: List<CarContent.Node> = emptyList()

    protected fun nodes(type: Int): List<CarContent.Node> {
        CarContent.children(parent, state())?.let { last = it }
        return last.take(limit(type))
    }

    override fun snapshot(): Any? {
        val now = CarContent.children(parent, state())
        if (now == null && screenManager.top === this) { screenManager.popToRoot(); return last }
        return now
    }
}

/** Tableau de bord : une case par donnée (icône, nom, valeur). */
internal class GridCarScreen(ctx: CarContext, parent: String, title: String) : ContentCarScreen(ctx, parent, title) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (n in nodes(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)) {
            list.addItem(GridItem.Builder().setTitle(n.title).setText(n.text ?: CarContent.NO_VALUE).setImage(CarIcons.of(n.icon!!), GridItem.IMAGE_TYPE_ICON).build())
        }
        return GridTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Liste de rubriques (à ouvrir) ou de données (nom, valeur). */
internal class ListCarScreen(ctx: CarContext, parent: String, title: String) : ContentCarScreen(ctx, parent, title) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (n in nodes(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)) {
            val row = Row.Builder().setTitle(n.title)
            if (n.browsable) row.setBrowsable(true).setOnClickListener { screenManager.push(ListCarScreen(carContext, n.id, n.title)) }
            else row.addText(n.text ?: CarContent.NO_VALUE)
            list.addItem(row.build())
        }
        return ListTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Icônes de l'appli (Material, vectorielles) converties pour l'écran de la voiture, mises en cache. */
internal object CarIcons {
    private const val PX = 128
    private val cache = HashMap<String, CarIcon>()

    fun of(v: ImageVector): CarIcon = synchronized(cache) {
        cache.getOrPut(v.name) { CarIcon.Builder(IconCompat.createWithBitmap(v.toBitmap(PX))).setTint(CarColor.DEFAULT).build() }
    }

    /** Dessine l'icône en blanc dans une image (l'hôte la teinte selon son thème). */
    private fun ImageVector.toBitmap(px: Int): Bitmap {
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.scale(px / viewportWidth, px / viewportHeight)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE }
        fun draw(g: VectorGroup) {
            for (n in g) when (n) {
                is VectorPath -> {
                    val path = PathParser().addPathNodes(n.pathData).toPath().asAndroidPath()
                    path.fillType = if (n.pathFillType == PathFillType.EvenOdd) android.graphics.Path.FillType.EVEN_ODD else android.graphics.Path.FillType.WINDING
                    canvas.drawPath(path, paint)
                }
                is VectorGroup -> draw(n)
            }
        }
        draw(root)
        return bmp
    }
}
