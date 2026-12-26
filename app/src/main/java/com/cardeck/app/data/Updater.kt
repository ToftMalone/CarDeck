package com.cardeck.app.data

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** Version publiée sur GitHub (release). */
data class Release(val version: String, val name: String, val notes: String, val date: Long, val apkUrl: String?, val apkSize: Long)

/** Mises à jour : releases du dépôt GitHub, téléchargement de l'APK et lancement de l'installation. */
object Updater {
    const val REPO = "ToftMalone/CarDeck"
    const val PAGE = "https://github.com/$REPO"
    private const val API = "https://api.github.com/repos/$REPO/releases?per_page=30"

    /** Releases publiées (hors brouillons et préversions), de la plus récente à la plus ancienne. */
    fun releases(): List<Release> {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "CarDeck")
        try {
            if (c.responseCode != 200) throw java.io.IOException("GitHub a répondu ${c.responseCode}")
            val arr = JSONArray(c.inputStream.bufferedReader().readText())
            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
            return (0 until arr.length()).map { arr.getJSONObject(it) }
                .filter { !it.optBoolean("draft") && !it.optBoolean("prerelease") }
                .map { o ->
                    val assets = o.optJSONArray("assets") ?: JSONArray()
                    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.optString("name").endsWith(".apk", true) }
                    Release(
                        version = o.optString("tag_name").trimStart('v', 'V'),
                        name = o.optString("name").ifBlank { o.optString("tag_name") },
                        notes = o.optString("body").trim(),
                        date = runCatching { iso.parse(o.optString("published_at"))!!.time }.getOrDefault(0L),
                        apkUrl = apk?.optString("browser_download_url"),
                        apkSize = apk?.optLong("size") ?: 0L,
                    )
                }
                .sortedWith { a, b -> compare(b.version, a.version) }
        } finally {
            c.disconnect()
        }
    }

    /** Compare deux numéros de version (« 1.10 » > « 1.9 »). */
    fun compare(a: String, b: String): Int {
        val x = a.split('.', '-').map { it.toIntOrNull() ?: 0 }
        val y = b.split('.', '-').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 }.compareTo(y.getOrElse(i) { 0 })
            if (d != 0) return d
        }
        return 0
    }

    private fun apkFile(ctx: Context, r: Release) = File(File(ctx.cacheDir, "updates"), "CarDeck-${r.version}.apk")

    /** APK de [r] déjà téléchargé (installation remise à plus tard ou annulée), s'il passe encore toutes les vérifications ; null sinon. */
    fun cached(ctx: Context, r: Release): File? =
        apkFile(ctx, r).takeIf { it.isFile }?.takeIf { runCatching { verify(ctx, it, r) }.isSuccess }

    /** Télécharge l'APK de [r] dans le cache ; [progress] reçoit l'avancement de 0 à 1. */
    fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File {
        val url = r.apkUrl ?: throw java.io.IOException("Cette version ne contient pas d'APK")
        // Seulement un fichier publié dans les releases de ce dépôt.
        if (!url.startsWith("https://github.com/$REPO/releases/download/")) throw java.io.IOException("Téléchargement refusé : le fichier ne vient pas des releases de CarDeck")
        val apk = apkFile(ctx, r)
        val dir = apk.parentFile!!.apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        // Nom définitif une fois le fichier complet : un téléchargement coupé net n'est jamais pris pour un APK prêt.
        val out = File(dir, "${apk.name}.part")
        var c = open(URL(url))
        // GitHub redirige vers un autre domaine : redirection suivie à la main, en HTTPS seulement.
        var hops = 0
        while (c.responseCode in 300..399 && hops++ < 5) {
            val next = c.getHeaderField("Location")
            val from = c.url
            c.disconnect()
            if (next.isNullOrBlank()) throw java.io.IOException("Téléchargement impossible (redirection sans adresse)")
            c = open(URL(from, next))
        }
        try {
            if (c.responseCode != 200) throw java.io.IOException("Téléchargement impossible (${c.responseCode})")
            val total = c.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
            if (total > MAX_APK) throw java.io.IOException("Fichier anormalement volumineux : téléchargement refusé")
            c.inputStream.use { input ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APK) throw java.io.IOException("Fichier anormalement volumineux : téléchargement refusé")
                        o.write(buf, 0, n)
                        if (total > 0) progress((done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
        } catch (e: Exception) {
            out.delete() // jamais d'APK incomplet proposé à l'installation
            throw e
        } finally {
            c.disconnect()
        }
        if (!out.renameTo(apk)) { out.delete(); throw java.io.IOException("Téléchargement impossible") }
        return apk
    }

    /** Taille maximale d'un APK téléchargé (celui de CarDeck fait quelques dizaines de Mo) : au-delà, le stockage serait rempli. */
    internal const val MAX_APK = 300L * 1024 * 1024

    /** Vrai si [url] est une adresse HTTPS : seule forme acceptée pour un téléchargement ou une redirection. */
    internal fun https(url: URL): Boolean = url.protocol.equals("https", ignoreCase = true) && url.host.isNotEmpty()

    /** Hôtes de GitHub d'où l'APK peut venir (page de la release, puis stockage des fichiers vers lequel elle redirige). */
    internal fun githubHost(url: URL): Boolean {
        val h = url.host.lowercase(Locale.ROOT)
        return h == "github.com" || h.endsWith(".githubusercontent.com")
    }

    /** Connexion de téléchargement, refusée hors HTTPS et hors GitHub ; les redirections ne sont jamais suivies automatiquement. */
    private fun open(url: URL): HttpURLConnection {
        if (!https(url) || !githubHost(url)) throw java.io.IOException("Téléchargement refusé : adresse non sécurisée")
        return (url.openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            connectTimeout = 10_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "CarDeck")
        }
    }

    /**
     * Vérifie l'APK téléchargé avant de l'installer : même application (nom du paquet), signé par la même clé que la version
     * installée (avec l'historique de rotation de clé), version annoncée par la release et plus récente que celle installée.
     * Sans ce contrôle, une release piégée pourrait faire installer une autre application nommée « CarDeck » à côté de la vraie.
     * L'APK refusé est supprimé.
     */
    fun verify(ctx: Context, apk: File, r: Release) {
        try {
            val pm = ctx.packageManager
            val archive = archiveInfo(pm, apk) ?: throw java.io.IOException("Fichier d'installation illisible")
            if (archive.packageName != ctx.packageName) throw java.io.IOException("Ce fichier n'est pas une mise à jour de CarDeck")
            val installed = installedInfo(pm, ctx.packageName)
            if (!sameSigner(signers(installed), signers(archive))) throw java.io.IOException("Ce fichier n'est pas signé par l'auteur de CarDeck : installation refusée")
            if (archive.versionName != r.version) throw java.io.IOException("Ce fichier ne correspond pas à la version ${r.version}")
            if (versionCode(archive) <= versionCode(installed)) throw java.io.IOException("Ce fichier n'est pas plus récent que la version installée")
        } catch (e: Exception) {
            apk.delete()
            throw e
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(p: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    /**
     * Drapeaux qui font lire les certificats, les mêmes pour l'application installée et pour l'APK. Android 9 et 10 ne lisent
     * ceux d'un fichier APK que si l'ancien drapeau est demandé : avec le nouveau seul, l'APK paraît sans signature et toute mise
     * à jour est refusée. Demandés ensemble, les deux remplissent aussi signingInfo (Android 9 et plus), comparé en premier.
     */
    @android.annotation.SuppressLint("InlinedApi")
    @Suppress("DEPRECATION")
    internal fun signerFlags(sdk: Int): Int =
        if (sdk >= 28) PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES else PackageManager.GET_SIGNATURES

    private fun archiveInfo(pm: PackageManager, apk: File): PackageInfo? =
        pm.getPackageArchiveInfo(apk.absolutePath, signerFlags(Build.VERSION.SDK_INT))

    private fun installedInfo(pm: PackageManager, pkg: String): PackageInfo = pm.getPackageInfo(pkg, signerFlags(Build.VERSION.SDK_INT))

    /** Empreintes SHA-256 des certificats. */
    private fun prints(sigs: Array<out android.content.pm.Signature>?): Set<String> =
        sigs.orEmpty().map { java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString("") { b -> "%02x".format(b) } }.toSet()

    /** Signataires d'un paquet : certificats actuels, historique (rotation de clé), et s'il a plusieurs signataires. */
    internal class Signers(val current: Set<String>, val history: Set<String> = current, val multiple: Boolean = current.size > 1)

    @Suppress("DEPRECATION")
    private fun signers(p: PackageInfo): Signers {
        if (Build.VERSION.SDK_INT >= 28) p.signingInfo?.let { s ->
            val now = prints(s.apkContentsSigners)
            return Signers(now, if (s.hasMultipleSigners()) now else prints(s.signingCertificateHistory) + now, s.hasMultipleSigners())
        }
        // Avant Android 9 : pas d'historique, seulement les certificats. Aucun certificat lu : ensemble vide, toujours refusé.
        return Signers(prints(p.signatures))
    }

    /**
     * Vrai si l'APK est signé par la clé de l'application installée : mêmes signataires s'il y en a plusieurs ; sinon le
     * certificat actuel de l'application installée doit figurer dans l'historique de l'APK (rotation de clé permise).
     */
    internal fun sameSigner(installed: Signers, archive: Signers): Boolean = when {
        installed.current.isEmpty() || archive.current.isEmpty() -> false
        installed.multiple || archive.multiple -> installed.current == archive.current
        else -> archive.history.containsAll(installed.current)
    }

    /** Ouvre l'installeur d'Android sur l'APK téléchargé (celui du système, jamais une autre application qui se proposerait). */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        @Suppress("DEPRECATION")
        val system = ctx.packageManager.queryIntentActivities(intent, 0)
            .firstOrNull { (it.activityInfo.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 }
        system?.let { intent.setClassName(it.activityInfo.packageName, it.activityInfo.name) }
        ctx.startActivity(intent)
    }
}
