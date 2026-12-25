package com.cardeck.app.data

import java.io.File

/**
 * Dossiers de découvertes de l'explorateur, un par véhicule (« explorateur/3 »). Ils ne sont pas dans les sauvegardes : après une
 * restauration, le véhicule n° 3 peut être une autre voiture. Chaque dossier est donc marqué de la date de création de son
 * véhicule (« explorateur/3.vehicule »), que les sauvegardes gardent telle quelle : même numéro et même date, même profil.
 * Le modèle et le VIN ne comptent pas : l'utilisateur peut corriger l'un, et l'autre manque souvent.
 *
 * Un dossier dont le véhicule n'est plus au garage est mis de côté, jamais effacé (des heures de balayage) : il revient de
 * lui-même quand son véhicule est restauré.
 */
internal class ExplorerFolders(filesDir: File) {
    private val root = File(filesDir, "explorateur")
    private val aside = File(filesDir, "explorateur_de_cote")

    private fun dir(id: Long) = File(root, "$id")
    private fun mark(id: Long) = File(root, "$id.vehicule")

    /**
     * Remet chaque dossier en face de son véhicule ; [garage] : numéro du véhicule → date de création. À appeler au lancement
     * (dossiers d'avant ce marquage), juste avant une restauration, et juste après.
     */
    @Synchronized
    fun match(garage: Map<Long, Long>) {
        // Marque restée sans son dossier (découvertes effacées, appli arrêtée net) : elle ne doit pas s'appliquer au suivant.
        root.listFiles().orEmpty().filter { it.extension == "vehicule" && !File(root, it.nameWithoutExtension).isDirectory }.forEach { it.delete() }
        root.listFiles().orEmpty().filter { it.isDirectory }.forEach { d ->
            val id = d.name.toLongOrNull() ?: return@forEach
            val owner = mark(id).takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            val present = garage[id]
            when {
                present == null || (owner != null && owner != present) -> setAside(id, owner)
                owner == null -> mark(id).writeText("$present")
            }
        }
        garage.forEach { (id, created) ->
            val back = File(aside, name(id, created))
            if (back.isDirectory && !dir(id).exists()) {
                root.mkdirs()
                if (back.renameTo(dir(id))) mark(id).writeText("$created")
            }
        }
    }

    private fun name(id: Long, created: Long?) = "$id-${created ?: "inconnu"}"

    private fun setAside(id: Long, owner: Long?) {
        val d = dir(id)
        // Dossier sans aucun fichier : rien à garder.
        if (d.walkTopDown().none { it.isFile }) { delete(id); return }
        aside.mkdirs()
        // Déjà un dossier de ce nom (véhicule inconnu plusieurs fois) : jamais l'un par-dessus l'autre.
        val to = generateSequence(1) { it + 1 }.map { n -> File(aside, name(id, owner) + if (n == 1) "" else "-$n") }.first { !it.exists() }
        if (d.renameTo(to)) mark(id).delete()
    }

    /** Efface les découvertes d'un véhicule supprimé du garage. */
    @Synchronized
    fun delete(id: Long) {
        dir(id).deleteRecursively()
        mark(id).delete()
    }

    /** Nombre d'explorations mises de côté. */
    fun asideCount(): Int = aside.listFiles().orEmpty().count { it.isDirectory }

    /** Efface les explorations mises de côté, à la demande de l'utilisateur. */
    @Synchronized
    fun deleteAside() { aside.deleteRecursively() }
}
