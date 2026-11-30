package com.iwankurnia.files.feature.viewer

import java.util.Locale

/** Subtitle files that belong to a video, found by name next to it. Plain Kotlin, unit-tested. */
object SubtitleMatch {
    data class Found(val name: String, val language: String?) {
        val isVtt: Boolean get() = name.lowercase(Locale.ROOT).endsWith(".vtt")
    }

    private val LANG = Regex("^[A-Za-z]{2,3}([-_][A-Za-z0-9]{2,4})?$")

    /**
     * "<base>.srt", "<base>.<lang>.srt" and the same with ".vtt", for a video called
     * "<base>.<ext>" (case doesn't matter). The plain one comes first, then the rest by name.
     */
    fun siblings(videoName: String, names: Collection<String>): List<Found> {
        val base = videoName.substringBeforeLast('.', videoName)
        val out = mutableListOf<Pair<Int, Found>>()
        for (n in names) {
            val lower = n.lowercase(Locale.ROOT)
            if (!lower.endsWith(".srt") && !lower.endsWith(".vtt")) continue
            val stem = n.dropLast(4)
            when {
                stem.equals(base, ignoreCase = true) -> out += 0 to Found(n, null)
                stem.length > base.length + 1 && stem.startsWith("$base.", ignoreCase = true) -> {
                    val middle = stem.substring(base.length + 1)
                    val first = middle.substringBefore('.')
                    out += 1 to Found(n, first.takeIf { LANG.matches(it) }?.replace('_', '-'))
                }
            }
        }
        return out.sortedWith(compareBy<Pair<Int, Found>> { it.first }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.second.name }).map { it.second }
    }
}

/** Playback speeds and their labels. */
object Speeds {
    val audio = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)
    val video = listOf(1f, 1.25f, 1.5f, 2f, 0.5f)

    /** "1×", "1.25×", "0.75×". */
    fun label(speed: Float): String {
        val s = if (speed % 1f == 0f) speed.toInt().toString() else speed.toString().trimEnd('0')
        return "$s×"
    }
}

/** Picture sizes for media artwork. */
object MediaLogic {
    /**
     * The power-of-two BitmapFactory sample size that keeps a [width]×[height] picture at least
     * [target] px on its short side (1 when it is already small or the size is unknown).
     */
    fun sampleSize(width: Int, height: Int, target: Int): Int {
        if (width <= 0 || height <= 0 || target <= 0) return 1
        var sample = 1
        while (minOf(width, height) / (sample * 2) >= target) sample *= 2
        return sample
    }
}

object Resolution {
    /**
     * "1080p" for a video [width]×[height] as it is shown. The number is the shorter side, so a
     * phone video filmed upright (1080×1920) is 1080p, not 1920p. Null while the size is unknown.
     */
    fun label(width: Int, height: Int): String? = minOf(width, height).takeIf { it > 0 }?.let { "${it}p" }
}
