package com.cardeck.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.core.content.edit

/** Où vont les sauvegardes, et d'où elles sont restaurées : un dossier du téléphone, ou le serveur SMB. */
enum class BackupPlace { Folder, Server }

/** Une sauvegarde trouvée à l'emplacement choisi. [uri] : document du dossier du téléphone (null sur le serveur). */
class BackupFile(val name: String, val size: Long, val modified: Long, val uri: String? = null)

/**
 * Emplacement choisi pour les sauvegardes. Fichier à part (« cardeck_emplacement »), jamais celui des réglages : l'accès à un
 * dossier ne vaut que sur le téléphone qui l'a reçu, il n'est donc ni écrit dans les sauvegardes ni touché par une restauration.
 */
class BackupPlaceStore(ctx: Context) {
    private val sp = ctx.getSharedPreferences("cardeck_emplacement", Context.MODE_PRIVATE)

    var place: BackupPlace?
        get() = runCatching { BackupPlace.valueOf(sp.getString("place", null)!!) }.getOrNull()
        set(v) = sp.edit { if (v == null) remove("place") else putString("place", v.name) }

    /** Dossier du téléphone (arborescence accordée par le sélecteur de dossier), null s'il n'y en a pas. */
    var folder: Uri?
        get() = sp.getString("folder", null)?.let { Uri.parse(it) }
        set(v) = sp.edit { if (v == null) remove("folder") else putString("folder", v.toString()) }
}

/** Sauvegardes dans un dossier du téléphone (ou d'un stockage relié), choisi une fois avec le sélecteur de dossier d'Android. */
object BackupFolder {
    private const val EXT = ".cdbak"
    private const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /** Garde l'accès au dossier [tree] après redémarrage, et rend celui de l'ancien dossier [old]. */
    fun keep(ctx: Context, tree: Uri, old: Uri?) {
        ctx.contentResolver.takePersistableUriPermission(tree, RW)
        if (old != null && old != tree) runCatching { ctx.contentResolver.releasePersistableUriPermission(old, RW) }
    }

    fun release(ctx: Context, tree: Uri) {
        runCatching { ctx.contentResolver.releasePersistableUriPermission(tree, RW) }
    }

    /** L'accès au dossier est-il toujours accordé (dossier supprimé, accès retiré, stockage débranché…) ? */
    fun usable(ctx: Context, tree: Uri): Boolean =
        ctx.contentResolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }

    private fun root(tree: Uri): Uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    /** Nom affiché du dossier (« Download », « CarDeck »…). */
    fun label(ctx: Context, tree: Uri): String = runCatching {
        ctx.contentResolver.query(root(tree), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }.getOrNull() ?: tree.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/')?.ifBlank { null } ?: "Dossier"

    /**
     * Crée le fichier [name] dans le dossier, prêt à recevoir la sauvegarde. L'adresse renvoyée vient de l'application qui gère
     * le dossier : elle n'est acceptée que si c'est bien un document de ce même dossier (jamais un fichier « file:// », qui
     * ferait écraser un fichier privé de CarDeck).
     */
    fun create(ctx: Context, tree: Uri, name: String): Uri {
        val uri = DocumentsContract.createDocument(ctx.contentResolver, root(tree), "application/octet-stream", name) ?: error("Création du fichier impossible dans ce dossier")
        if (!inTree(ctx, tree, uri)) {
            runCatching { DocumentsContract.deleteDocument(ctx.contentResolver, uri) }
            error("Ce dossier a renvoyé une adresse de fichier incorrecte")
        }
        return uri
    }

    /** Vrai si [uri] est un document du dossier [tree] (même fournisseur, même arborescence). */
    internal fun inTree(ctx: Context, tree: Uri, uri: Uri): Boolean =
        uri.scheme == android.content.ContentResolver.SCHEME_CONTENT && uri.authority == tree.authority &&
            DocumentsContract.isDocumentUri(ctx, uri) &&
            runCatching { DocumentsContract.getTreeDocumentId(uri) == DocumentsContract.getTreeDocumentId(tree) }.getOrDefault(false)

    /** Sauvegardes CarDeck du dossier, la plus récente d'abord. */
    fun list(ctx: Context, tree: Uri): List<BackupFile> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE, DocumentsContract.Document.COLUMN_LAST_MODIFIED, DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = mutableListOf<BackupFile>()
        (ctx.contentResolver.query(children, cols, null, null, null) ?: error("Dossier inaccessible")).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(1) ?: continue
                if (c.getString(4) == DocumentsContract.Document.MIME_TYPE_DIR || !name.endsWith(EXT) || name.startsWith(".")) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
                out += BackupFile(name, if (c.isNull(2)) 0 else c.getLong(2), if (c.isNull(3)) 0 else c.getLong(3), uri.toString())
            }
        }
        return out.sortedByDescending { it.modified }.take(100)
    }
}
