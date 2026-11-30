package com.iwankurnia.files.core.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer

/*
 * Parallax for big page titles, the same as Gallery's: as the page scrolls, the title drifts at
 * 70 % of the scroll speed, so the content below slides up over it, and it has faded out before
 * that content reaches its text. Everything happens in the graphics layer, so scrolling never
 * recomposes the page.
 */

/** For a title inside the lazy list item [key] (the title item itself, or a header holding it). */
fun Modifier.parallaxTitle(list: LazyListState, key: Any): Modifier =
    this.graphicsLayer {
        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        if (item != null) parallax(-item.offset.toFloat(), size.height)
    }

/** The same for a title inside the lazy grid item [key]. */
fun Modifier.parallaxTitle(grid: LazyGridState, key: Any): Modifier =
    this.graphicsLayer {
        val item = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
        if (item != null) parallax(-item.offset.y.toFloat(), size.height)
    }

/** The same for a title in a scrolling column: it starts drifting as soon as the page moves. */
fun Modifier.parallaxTitle(scroll: ScrollState): Modifier =
    this.graphicsLayer { parallax(scroll.value.toFloat(), size.height) }

private fun GraphicsLayerScope.parallax(scrolledPx: Float, heightPx: Float) {
    val p = Parallax.of(scrolledPx, heightPx)
    translationY = p.shift
    alpha = p.alpha
}

/** The numbers, kept apart from Compose so they can be tested. */
object Parallax {
    data class Frame(val shift: Float, val alpha: Float)

    /** The title drifts at this share of the scroll speed (Gallery: 70 %). */
    const val SPEED = 0.7f

    /** It is fully faded once the page has moved this share of the title's height. */
    const val FADE = 0.6f

    fun of(scrolledPx: Float, heightPx: Float): Frame {
        val s = scrolledPx.coerceAtLeast(0f)
        return Frame(
            shift = s * (1f - SPEED),
            alpha = (1f - s / (heightPx.coerceAtLeast(1f) * FADE)).coerceIn(0f, 1f),
        )
    }
}
