package com.cardeck.app.car

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.GridItem
import androidx.car.app.model.GridTemplate
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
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
import com.cardeck.app.data.DtcScan
import com.cardeck.app.data.FoundCode
import com.cardeck.app.data.I18n
import com.cardeck.app.data.PerfConditions
import com.cardeck.app.data.PerfKind
import com.cardeck.app.data.PerfRun
import com.cardeck.app.data.PerfTimer
import com.cardeck.app.data.fr
import com.cardeck.app.data.tr
import com.cardeck.app.obd.ObdState
import com.cardeck.app.service.TripService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * CarDeck sur l'écran de la voiture (Android Auto), avec les écrans à modèles de la Car App Library : les cartes de
 * l'accueil du téléphone (tableaux de bord, données, diagnostic, performances, explorateur) et le choix du véhicule. Les
 * données sont celles que le service de trajets lit déjà en permanence ; diagnostic et exploration passent par les mêmes
 * commandes que sur le téléphone.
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

    protected val app get() = carContext.cardeck

    /** Ce que l'écran affiche ; c'est aussi le moment de relire ce qui vient de la base (hors du fil principal). */
    protected abstract suspend fun snapshot(): Any?

    protected fun state(): CarContent.State {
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

    /** Ligne d'information : un nom qui ne change pas, une valeur en dessous. */
    protected fun info(title: String, text: String?): Row = Row.Builder().setTitle(title).addText(text ?: CarContent.NO_VALUE).build()

    protected fun list(title: String, rows: List<Row>): Template {
        val list = ItemList.Builder()
        rows.take(limit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)).forEach { list.addItem(it) }
        return ListTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }

    private companion object {
        const val REFRESH_MS = 1_000L
        const val DEFAULT_LIMIT = 6
    }
}

/**
 * Accueil : les cartes de l'appli du téléphone (sans les trajets) et le choix du véhicule. Le nombre de cartes et leurs
 * titres ne changent jamais : seuls les textes bougent, ce qu'Android Auto compte comme un simple rafraîchissement.
 */
internal class HomeCarScreen(ctx: CarContext) : LiveCarScreen(ctx) {
    private var codes: Int? = null

    private fun nodes() = CarContent.home(state(), codes)

    override suspend fun snapshot(): Any? {
        codes = app.repo.active?.let { v -> withContext(Dispatchers.IO) { app.repo.lastScan(v.id) } }?.codes?.size
        return nodes().map { it.text }
    }

    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (n in nodes()) {
            val item = GridItem.Builder().setTitle(n.title).setImage(CarIcons.of(n.icon!!), GridItem.IMAGE_TYPE_ICON).setOnClickListener { open(n) }
            n.text?.let { item.setText(it) }
            list.addItem(item.build())
        }
        return GridTemplate.Builder().setTitle("CarDeck").setHeaderAction(Action.APP_ICON).setSingleList(list.build()).build()
    }

    private fun open(n: CarContent.Node) {
        val now = state()
        val blocked = CarContent.blocked(now)
        when {
            // Rien à lire : on le dit, sans ouvrir un écran vide.
            CarContent.needsData(n.id) && blocked != null -> toast("${blocked.first} · ${blocked.second}")
            n.id != CarContent.VEHICLES && now.vehicle == null -> toast("${blocked!!.first} · ${blocked.second}")
            n.id == CarContent.DASH -> screenManager.push(GridCarScreen(carContext, n.id, n.title))
            n.id == CarContent.DATA -> screenManager.push(ListCarScreen(carContext, n.id, n.title))
            n.id == CarContent.DIAG -> screenManager.push(DiagCarScreen(carContext))
            n.id == CarContent.PERF -> screenManager.push(PerfListCarScreen(carContext))
            n.id == CarContent.EXPLORER -> screenManager.push(ExplorerCarScreen(carContext))
            app.repo.vehicles.value.isEmpty() -> toast("${blocked!!.first} · ${blocked.second}")
            else -> screenManager.push(VehiclesCarScreen(carContext))
        }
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

    override suspend fun snapshot(): Any? {
        val now = CarContent.children(parent, state())
        if (now == null && screenManager.top === this) { screenManager.popToRoot(); return last }
        return now
    }
}

/** Tableau de bord : une case par donnée (icône, nom, valeur). Le tableau classique donne accès au tableau Sport. */
internal class GridCarScreen(ctx: CarContext, parent: String, title: String) : ContentCarScreen(ctx, parent, title) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        for (n in nodes(ConstraintManager.CONTENT_LIMIT_TYPE_GRID)) {
            list.addItem(GridItem.Builder().setTitle(n.title).setText(n.text ?: CarContent.NO_VALUE).setImage(CarIcons.of(n.icon!!), GridItem.IMAGE_TYPE_ICON).build())
        }
        val tpl = GridTemplate.Builder().setTitle(title).setHeaderAction(Action.BACK).setSingleList(list.build())
        if (parent == CarContent.DASH) {
            val sport = Action.Builder().setTitle(tr("Sport")).setOnClickListener { screenManager.push(GridCarScreen(carContext, CarContent.SPORT, tr("Tableau Sport"))) }.build()
            tpl.setActionStrip(ActionStrip.Builder().addAction(sport).build())
        }
        return tpl.build()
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

/**
 * Diagnostic : résultat du dernier, ses codes défaut, et de quoi en lancer un (boîtier connecté, voiture à l'arrêt).
 * L'effacement des codes reste sur le téléphone.
 */
internal class DiagCarScreen(ctx: CarContext) : LiveCarScreen(ctx) {
    private var scan: DtcScan? = null

    private fun run(): String? {
        val s = state()
        val moving = (s.values["std0D"] ?: 0.0) >= MOVING_KMH
        return CarContent.diagRun(app.vm.scanning, app.vm.scanStep, app.vm.scanSteps, s.connected, moving)
    }

    override suspend fun snapshot(): Any? {
        scan = app.repo.active?.let { v -> withContext(Dispatchers.IO) { app.repo.lastScan(v.id) } }
        return Triple(scan?.id, run(), I18n.lang)
    }

    override fun onGetTemplate(): Template {
        val last = scan
        val brand = app.repo.active?.template?.brand
        val codes = Row.Builder().setTitle(tr("Codes défaut")).addText(last?.let { CarContent.faults(it.codes.size) } ?: CarContent.NO_VALUE).setBrowsable(true)
            .setOnClickListener {
                val found = scan?.codes.orEmpty()
                if (found.isEmpty()) toast(CarContent.diagLast(scan)) else screenManager.push(CodesCarScreen(carContext, found, brand))
            }.build()
        val start = Row.Builder().setTitle(tr("Lancer un diagnostic")).addText(run() ?: tr(if (app.vm.diagFull) "Complet" else "Simple · OBD"))
            .setOnClickListener { run()?.let { toast(it) } ?: app.vm.startScan() }.build()
        return list(tr("Diagnostic"), listOf(info(tr("Dernier diagnostic"), CarContent.diagLast(last)), codes, start))
    }

    private companion object {
        const val MOVING_KMH = 3.0
    }
}

/** Codes défaut du dernier diagnostic ; un appui ouvre la fiche du code. */
internal class CodesCarScreen(ctx: CarContext, private val codes: List<FoundCode>, private val brand: String?) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val list = ItemList.Builder()
        val max = if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) {
            runCatching { carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST) }.getOrDefault(6)
        } else 6
        for (c in codes.take(max)) {
            list.addItem(
                Row.Builder().setTitle(CarContent.codeTitle(c, brand)).addText(CarContent.codeText(c, brand)).setBrowsable(true)
                    .setOnClickListener { screenManager.push(CodeCarScreen(carContext, c, brand)) }.build(),
            )
        }
        return ListTemplate.Builder().setTitle(tr("Codes défaut")).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
    }
}

/** Fiche d'un code défaut : texte long quand l'écran de la voiture le permet (à l'arrêt), résumé sinon. */
internal class CodeCarScreen(ctx: CarContext, private val code: FoundCode, private val brand: String?) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val title = CarContent.codeTitle(code, brand)
        val detail = CarContent.codeDetail(code, brand)
        return if (carContext.carAppApiLevel >= CarAppApiLevels.LEVEL_2) LongMessageTemplate.Builder(detail).setTitle(title).setHeaderAction(Action.BACK).build()
        else MessageTemplate.Builder(detail.substringBefore("\n\n")).setTitle(title).setHeaderAction(Action.BACK).build()
    }
}

/** Performances : les épreuves et le meilleur essai de chacune. */
internal class PerfListCarScreen(ctx: CarContext) : LiveCarScreen(ctx) {
    private var runs: List<PerfRun> = emptyList()

    init {
        toast(tr("Uniquement sur circuit ou sur une route fermée à la circulation, jamais sur la voie publique."))
    }

    override suspend fun snapshot(): Any? {
        runs = app.repo.active?.let { v -> withContext(Dispatchers.IO) { app.repo.perfRuns(v.id) } }.orEmpty()
        return PerfKind.entries.map { CarContent.perfBest(it, runs) } to I18n.lang
    }

    override fun onGetTemplate(): Template = list(
        tr("Performances"),
        PerfKind.entries.map { k ->
            Row.Builder().setTitle(tr(k.label)).addText(CarContent.perfBest(k, runs)).setBrowsable(true)
                .setOnClickListener { screenManager.push(PerfCarScreen(carContext, k)) }.build()
        },
    )
}

/**
 * Chrono d'une épreuve, comme sur le téléphone : tant que l'écran est affiché, le service ne lit plus que la vitesse, au
 * plus vite ; le chrono part et s'arrête tout seul, et chaque essai réussi est enregistré pour le véhicule.
 */
internal class PerfCarScreen(ctx: CarContext, private val kind: PerfKind) : LiveCarScreen(ctx) {
    private var st = PerfTimer.State()
    private var runs: List<PerfRun> = emptyList()

    init {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val v = app.repo.active ?: return@repeatOnLifecycle
                val timer = PerfTimer(kind)
                st = timer.state
                var cond = PerfConditions()
                runs = withContext(Dispatchers.IO) { app.repo.perfRuns(v.id) }
                app.obd.perfMode = true
                try {
                    app.obd.speedSamples.collect { (t, speed) ->
                        val before = timer.state.last
                        val now = timer.feed(t, speed)
                        val started = now.phase == PerfTimer.Phase.Running && st.phase != PerfTimer.Phase.Running
                        app.obd.perfBusy = now.phase == PerfTimer.Phase.Running
                        // Conditions au départ : dernières valeurs lues et carburant choisi.
                        if (started) app.obd.live.value.let { cond = PerfConditions(it["std46"], it["std0F"], it["std33"], app.repo.fuelFor(v.id)) }
                        st = now
                        val out = now.last
                        if (out !== before && out is PerfTimer.Outcome.Done) {
                            runs = withContext(Dispatchers.IO) {
                                app.repo.addPerfRun(v.id, kind, System.currentTimeMillis(), out.timeMs, out.trapKmh, out.hz, out.distanceM, cond)
                                app.repo.perfRuns(v.id)
                            }
                        }
                    }
                } finally {
                    app.obd.perfMode = false
                    app.obd.perfBusy = false
                }
            }
        }
    }

    private fun rows(): List<Pair<String, String>> {
        val blocked = CarContent.blocked(state())
        val elapsed = st.startT?.let { SystemClock.elapsedRealtime() - it } ?: 0L
        return listOf(
            tr("État") to (blocked?.first ?: CarContent.perfState(kind, st, elapsed)),
            tr("Vitesse") to (st.speed?.let { "${fr(it)} ${tr("km/h")}" } ?: CarContent.NO_VALUE),
            tr("Dernier essai") to CarContent.perfLast(kind, st.last),
            tr("Meilleur essai") to CarContent.perfBest(kind, runs),
        )
    }

    override suspend fun snapshot(): Any? = rows()

    override fun onGetTemplate(): Template = list(tr(kind.label), rows().map { info(it.first, it.second) })
}

/** Explorateur : où en est l'exploration, de quoi la lancer et l'arrêter. Les résultats se partagent depuis le téléphone. */
internal class ExplorerCarScreen(ctx: CarContext) : LiveCarScreen(ctx) {
    private fun status(): String = app.vm.explorer.let { CarContent.explorerState(it.running, it.mode, it.stepIndex, it.stepTotal, it.stepName, it.done) }

    override suspend fun snapshot(): Any? = status() to I18n.lang

    override fun onGetTemplate(): Template {
        val start = Row.Builder().setTitle(tr("Lancer l'exploration")).setOnClickListener {
            when {
                app.vm.explorer.running -> toast(tr("Exploration en cours…"))
                app.vm.scanning -> toast(tr("Scan en cours…"))
                !state().connected -> toast(tr("Boîtier non connecté"))
                else -> app.vm.startExplore()
            }
        }.build()
        val stop = Row.Builder().setTitle(tr("Arrêter l'exploration")).setOnClickListener { app.vm.stopExplore() }.build()
        return list(tr("Explorateur"), listOf(info(tr("État"), status()), start, stop))
    }
}

/** Choix du véhicule : celui qui est coché est le véhicule actif, comme dans les réglages du téléphone. */
internal class VehiclesCarScreen(ctx: CarContext) : Screen(ctx) {
    override fun onGetTemplate(): Template {
        val repo = carContext.cardeck.repo
        val all = repo.vehicles.value.take(6)
        val list = ItemList.Builder()
        for (v in all) list.addItem(Row.Builder().setTitle(v.nickname).addText(v.template.fullName).build())
        list.setSelectedIndex(all.indexOfFirst { it.id == repo.activeId.value }.coerceAtLeast(0))
        list.setOnSelectedListener { i ->
            all.getOrNull(i)?.let { repo.select(it.id) }
            screenManager.pop()
        }
        return ListTemplate.Builder().setTitle(tr("Changer de véhicule")).setHeaderAction(Action.BACK).setSingleList(list.build()).build()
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
