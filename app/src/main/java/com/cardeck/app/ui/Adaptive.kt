package com.cardeck.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Grands écrans : tablette, téléphone couché et autoradio Android (paysage, souvent 1024 × 600 ou 800 × 480, donc très peu
 * de hauteur). Le téléphone en portrait reste la référence : rien de ce qui suit n'y change l'affichage.
 *  - les cartes gardent leur taille de téléphone : un écran plus large a plus de colonnes, jamais des cartes étirées ;
 *  - les pages de texte et de réglages restent à une largeur de lecture, centrées ;
 *  - en paysage, les pages longues passent sur deux colonnes, pour tenir dans la faible hauteur d'un autoradio.
 */

/** Largeur de lecture des pages de texte, de réglages et de listes. */
val ReadableWidth = 720.dp

/**
 * Contenu centré, au plus [max] de large. À placer après `verticalScroll` : le défilement garde toute la largeur de
 * l'écran (le doigt peut faire défiler depuis les bords), seul le contenu est limité.
 */
fun Modifier.readable(max: Dp = ReadableWidth): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = max).fillMaxWidth()

/** Écran en paysage assez large pour deux colonnes (tablette, autoradio, téléphone couché). */
@Composable
fun isWide(): Boolean {
    val c = LocalConfiguration.current
    return c.screenWidthDp > c.screenHeightDp && c.screenWidthDp >= 600
}

/** Écran bas (autoradio, téléphone couché) : moins de 500 dp de hauteur utile. */
@Composable
fun isShort(): Boolean = LocalConfiguration.current.screenHeightDp < 500

/** Nombre de colonnes de [minCell] au moins, espacées de [gap], dans [width] ; entre [minCols] et [maxCols]. */
fun gridColumns(width: Dp, minCell: Dp, gap: Dp, minCols: Int = 1, maxCols: Int = 12): Int =
    (((width + gap) / (minCell + gap)).toInt()).coerceIn(minCols, maxOf(minCols, maxCols))

/**
 * Grille de cellules de même largeur, au moins [minCell] chacune : 2 colonnes sur un téléphone, davantage sur un écran
 * large. La dernière rangée garde la largeur des autres (cellules jamais étirées). [square] : cellules carrées.
 */
@Composable
fun <T> CellGrid(
    items: List<T>,
    minCell: Dp,
    modifier: Modifier = Modifier,
    gap: Dp = 8.dp,
    minCols: Int = 2,
    maxCols: Int = 12,
    square: Boolean = false,
    cell: @Composable (item: T, modifier: Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val cols = gridColumns(maxWidth, minCell, gap, minCols, maxCols)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
            items.chunked(cols).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { item ->
                        val m = Modifier.weight(1f).let { if (square) it.aspectRatio(1f) else it }
                        cell(item, m)
                    }
                    repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
