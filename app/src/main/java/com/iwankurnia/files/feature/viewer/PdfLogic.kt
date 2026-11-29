package com.iwankurnia.files.feature.viewer

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** The PDF viewer's maths. Plain Kotlin, unit-tested. */
object PdfLogic {
    /** A page on screen: list index, top offset and height in the list's coordinates. */
    data class Visible(val index: Int, val offset: Int, val size: Int)

    /**
     * The page the pill shows: the one under the middle of the viewport; between pages, the one
     * with most of itself on screen; -1 when nothing is laid out.
     */
    fun currentPage(items: List<Visible>, viewportStart: Int, viewportEnd: Int): Int {
        if (items.isEmpty()) return -1
        val mid = (viewportStart + viewportEnd) / 2
        items.firstOrNull { mid >= it.offset && mid < it.offset + it.size }?.let { return it.index }
        return items.maxBy { overlap(it, viewportStart, viewportEnd) }.index
    }

    private fun overlap(v: Visible, start: Int, end: Int): Int = max(0, min(end, v.offset + v.size) - max(start, v.offset))

    /** "1 / 2". */
    fun label(current: Int, count: Int): String = "${(current + 1).coerceIn(1, max(count, 1))} / $count"

    /** How sharp to render for a zoom level: 1× up to 1.5, 2× up to 3, else 3×. */
    fun renderScale(zoom: Float): Int = when {
        zoom < 1.5f -> 1
        zoom < 3f -> 2
        else -> 3
    }

    /**
     * Bitmap width for a page shown [pageWidthPx] wide at [zoom], capped so one page stays under
     * [maxPixels] (height from the page's [aspect] = height / width).
     */
    fun renderWidth(pageWidthPx: Int, zoom: Float, aspect: Float, maxPixels: Long = 12_000_000L, maxWidth: Int = 4096): Int {
        var w = min(pageWidthPx.toLong() * renderScale(zoom), maxWidth.toLong()).toInt().coerceAtLeast(1)
        while (w > 64 && w.toLong() * (w * aspect).toLong() > maxPixels) w = (w * 0.85f).toInt()
        return w
    }

    /**
     * "Dark pages": invert (92 %, so white becomes a soft black) then rotate hues by 180° so
     * colours keep their hue. A 4×5 colour matrix (offsets in 0..255), as Android uses.
     */
    fun darkMatrix(strength: Float = 0.92f): FloatArray {
        val c = cos(PI).toFloat()
        val s = sin(PI).toFloat()
        val h = floatArrayOf(
            0.213f + c * 0.787f - s * 0.213f, 0.715f - c * 0.715f - s * 0.715f, 0.072f - c * 0.072f + s * 0.928f,
            0.213f - c * 0.213f + s * 0.143f, 0.715f + c * 0.285f + s * 0.140f, 0.072f - c * 0.072f - s * 0.283f,
            0.213f - c * 0.213f - s * 0.787f, 0.715f - c * 0.715f + s * 0.715f, 0.072f + c * 0.928f + s * 0.072f,
        )
        // invert(p): x' = x * (1 - 2p) + 255p; hue rotation rows sum to 1, so the offset passes through.
        val k = 1f - 2f * strength
        val offset = 255f * strength
        return floatArrayOf(
            h[0] * k, h[1] * k, h[2] * k, 0f, offset,
            h[3] * k, h[4] * k, h[5] * k, 0f, offset,
            h[6] * k, h[7] * k, h[8] * k, 0f, offset,
            0f, 0f, 0f, 1f, 0f,
        )
    }

    /** Applies a 4×5 matrix to an RGB colour (0..255 each), clamped; for tests. */
    fun apply(m: FloatArray, r: Float, g: Float, b: Float): FloatArray = floatArrayOf(
        (m[0] * r + m[1] * g + m[2] * b + m[4]).coerceIn(0f, 255f),
        (m[5] * r + m[6] * g + m[7] * b + m[9]).coerceIn(0f, 255f),
        (m[10] * r + m[11] * g + m[12] * b + m[14]).coerceIn(0f, 255f),
    )
}
