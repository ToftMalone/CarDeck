package com.cardeck.app.data

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Carburants vendus en France : [field] = nom du champ dans les prix publiés par l'État (prix-carburants.gouv.fr),
 * [afr] = rapport air/carburant stœchiométrique, [density] = masse volumique (g/L), pour estimer la consommation à partir du débit d'air.
 */
enum class FuelType(val label: String, val field: String, val afr: Double, val density: Double) {
    E10("SP95-E10", "e10", 14.1, 750.0),
    SP95("SP95", "sp95", 14.7, 745.0),
    SP98("SP98", "sp98", 14.7, 745.0),
    E85("E85", "e85", 9.8, 785.0),
    Gazole("Gazole", "gazole", 14.5, 832.0),
    GPLc("GPLc", "gplc", 15.5, 540.0),
    ;

    companion object {
        fun of(name: String?): FuelType? = entries.find { it.name == name }
    }
}

/** Consommation d'un trajet, calculée à partir des données moteur enregistrées. */
object TripFuel {
    /** Au-delà, l'écart entre deux mesures est un trou (liaison perdue) : il est comblé au débit moyen. */
    private const val MAX_GAP_MS = 10_000L

    /** λ mesuré par les sondes large bande, sonde 1 d'abord. Pas le PID 44 : c'est le λ demandé, pas le vrai. */
    val LAMBDA: List<String> = (0..7).flatMap { n -> listOf("std%02X".format(0x24 + n), "std%02X".format(0x34 + n)) }

    /** Données qui servent au calcul. */
    val PIDS: List<String> = listOf("std5E", "std10") + LAMBDA

    /** En dessous, la sonde n'est pas encore chaude (0) : aucun moteur ne tourne aussi riche. */
    private const val MIN_LAMBDA = 0.5

    /** Fond d'échelle de la mesure (la norme ne va que jusqu'à 2) : le vrai λ est quelque part au-dessus. */
    const val MAX_LAMBDA = 1.99

    /** λ est lu moins souvent que le débit d'air : au-delà de cet écart, il ne dit plus rien du mélange. */
    private const val LAMBDA_MS = 15_000L

    /** Part du carburant comptée à λ = [MAX_LAMBDA] au-delà de laquelle le total serait trop surestimé pour être donné. */
    private const val MAX_VAGUE = 0.25

    /** Débit de carburant (L/s) à l'instant [t] ; [atMost] : λ à fond d'échelle, le vrai débit est plus bas. */
    internal class Flow(val t: Long, val perSecond: Double, val atMost: Boolean = false)

    /**
     * Débit de carburant (L/s) pour [air] g/s d'air : débit d'air ÷ rapport air/carburant ÷ masse volumique. Un diesel
     * tourne avec un large excès d'air, très variable : sans λ mesuré, son débit d'air ne dit rien du carburant (null).
     */
    internal fun fromAir(air: Double, fuel: FuelType, lambda: Double?): Double? = when {
        fuel != FuelType.Gazole -> air / fuel.afr / fuel.density
        lambda == null || lambda < MIN_LAMBDA -> null
        else -> air / lambda / fuel.afr / fuel.density
    }

    private fun lambda(samples: Map<String, List<Sample>>): List<Sample>? =
        LAMBDA.firstNotNullOfOrNull { id -> samples[id]?.filter { it.v >= MIN_LAMBDA }?.takeIf { it.size >= 2 } }

    /** Le trajet a-t-il de quoi calculer sa consommation : débit de carburant, ou débit d'air (et λ mesuré pour un diesel) ? */
    fun available(samples: Map<String, List<Sample>>, fuel: FuelType): Boolean =
        (samples["std5E"]?.size ?: 0) >= 2 || ((samples["std10"]?.size ?: 0) >= 2 && (fuel != FuelType.Gazole || lambda(samples) != null))

    /** Débit de carburant le long du trajet : PID 5E (L/h) si le véhicule le fournit, sinon [fromAir]. Vide : inconnu. */
    internal fun flow(samples: Map<String, List<Sample>>, fuel: FuelType): List<Flow> {
        if (!available(samples, fuel)) return emptyList()
        val direct = samples["std5E"].orEmpty()
        if (direct.size >= 2) return direct.map { Flow(it.t, it.v / 3600) }
        val maf = samples["std10"].orEmpty()
        val l = if (fuel == FuelType.Gazole) lambda(samples).orEmpty() else return maf.map { Flow(it.t, fromAir(it.v, fuel, null)!!) }
        var j = 0
        return maf.mapNotNull { m ->
            while (j < l.size && l[j].t < m.t) j++
            val before = l.getOrNull(j - 1)?.takeIf { m.t - it.t <= LAMBDA_MS }
            val after = l.getOrNull(j)?.takeIf { it.t - m.t <= LAMBDA_MS }
            val v = if (before != null && after != null) before.v + (after.v - before.v) * (m.t - before.t) / (after.t - before.t)
            else (before ?: after)?.v ?: return@mapNotNull null
            fromAir(m.v, fuel, v)?.let { Flow(m.t, it, maxOf(before?.v ?: 0.0, after?.v ?: 0.0) >= MAX_LAMBDA) }
        }
    }

    /**
     * Litres consommés : intégration de [flow] par trapèzes ; null sans données exploitables, ou si un diesel a trop roulé
     * avec un λ hors de portée de sa sonde.
     */
    fun liters(samples: Map<String, List<Sample>>, fuel: FuelType): Double? {
        val s = flow(samples, fuel)
        var liters = 0.0
        var vague = 0.0
        var covered = 0L
        for (i in 1 until s.size) {
            val dt = s[i].t - s[i - 1].t
            if (dt <= 0 || dt > MAX_GAP_MS) continue
            val l = (s[i - 1].perSecond + s[i].perSecond) / 2 * dt / 1000.0
            liters += l
            if (s[i - 1].atMost || s[i].atMost) vague += l
            covered += dt
        }
        if (covered == 0L || vague > liters * MAX_VAGUE) return null
        return liters * (s.last().t - s.first().t) / covered
    }

    /** Pourquoi [liters] ne donne rien, sous le « — » de la consommation. */
    fun missing(fuel: FuelType): String =
        if (fuel == FuelType.Gazole) "Cette voiture diesel ne donne pas sa consommation" else "Débit d'air non enregistré"
}

/** Prix d'un carburant : [perLiter] en €/L, [source] = d'où vient le prix (stations proches ou moyenne nationale). */
data class FuelPrice(val perLiter: Double, val source: String)

/** Prix des carburants en temps réel : données ouvertes du ministère de l'Économie (mises à jour toutes les 10 minutes). */
object FuelPrices {
    private const val API = "https://data.economie.gouv.fr/api/explore/v2.1/catalog/datasets/prix-des-carburants-en-france-flux-instantane-v2/records"

    /** Prix médian des stations proches de la position (rayon de 15 km, puis 30 km, autour d'elle arrondie), sinon moyenne nationale. */
    fun fetch(fuel: FuelType, lat: Double?, lon: Double?): FuelPrice {
        val f = "${fuel.field}_prix"
        if (lat != null && lon != null) {
            // Position arrondie au dixième de degré (≈ 10 km) : l'arrivée d'un trajet est souvent le domicile ou le travail,
            // elle ne doit pas partir sur Internet plus précise qu'une zone de la taille d'une agglomération.
            val (la, lo) = coarse(lat) to coarse(lon)
            for (km in listOf(15, 30)) {
                val where = "within_distance(geom, geom'POINT($lo $la)', ${km}km) AND $f IS NOT NULL"
                val res = get("select=$f&where=${enc(where)}&limit=100").optJSONArray("results") ?: continue
                val prices = (0 until res.length()).mapNotNull { res.getJSONObject(it).optDouble(f).takeIf { p -> p.isFinite() && p > 0 } }.sorted()
                if (prices.isEmpty()) continue
                val median = if (prices.size % 2 == 1) prices[prices.size / 2] else (prices[prices.size / 2 - 1] + prices[prices.size / 2]) / 2
                val n = prices.size
                return FuelPrice(median, "prix médian de $n station${if (n > 1) "s" else ""} près de l'arrivée")
            }
        }
        val avg = get("select=${enc("avg($f) as prix")}&where=${enc("$f IS NOT NULL")}&limit=1").optJSONArray("results")?.optJSONObject(0)?.optDouble("prix")
        if (avg == null || !avg.isFinite() || avg <= 0) throw java.io.IOException("Prix du ${fuel.label} indisponible")
        return FuelPrice(avg, "moyenne nationale")
    }

    /** Fixe le prix d'un trajet au prix actuel, près de son point d'arrivée (requête réseau). */
    fun priceTrip(repo: Repo, trip: Trip, fuel: FuelType): Trip {
        val end = repo.points(trip.id).lastOrNull()
        val p = fetch(fuel, end?.lat, end?.lon)
        repo.setTripFuel(trip.id, fuel, p)
        return trip.copy(fuelType = fuel, fuelPrice = p.perLiter, fuelPriceInfo = p.source)
    }

    /** Coordonnée arrondie à 1 décimale (≈ 10 km), telle qu'envoyée au service des prix. */
    internal fun coarse(deg: Double): String = "%.1f".format(java.util.Locale.US, deg)

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun get(query: String): JSONObject {
        val c = URL("$API?$query").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "CarDeck")
        try {
            if (c.responseCode != 200) throw java.io.IOException("Service des prix indisponible (${c.responseCode})")
            return JSONObject(c.inputStream.bufferedReader().readText())
        } finally {
            c.disconnect()
        }
    }
}
