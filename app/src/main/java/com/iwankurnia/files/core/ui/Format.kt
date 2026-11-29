package com.iwankurnia.files.core.ui

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/** Sizes the way Android's own Settings shows them (decimal units): "412 KB", "1.2 GB". */
fun formatBytes(bytes: Long): String = when {
    bytes < 0 -> "?"
    bytes >= 1_000_000_000_000 -> unit(bytes / 1e12, "TB")
    bytes >= 1_000_000_000 -> unit(bytes / 1e9, "GB")
    bytes >= 1_000_000 -> unit(bytes / 1e6, "MB")
    bytes >= 1_000 -> String.format(Locale.UK, "%.0f KB", bytes / 1e3)
    else -> "$bytes B"
}

/** One decimal below 100 ("6.1 MB", "1.2 GB"), none from 100 up ("412 MB"). */
private fun unit(v: Double, u: String): String =
    if (v >= 99.95) String.format(Locale.UK, "%.0f %s", v, u) else String.format(Locale.UK, "%.1f %s", v, u)

fun formatCount(n: Int): String = String.format(Locale.UK, "%,d", n)

fun formatCount(n: Long): String = String.format(Locale.UK, "%,d", n)

/** "1 item", "212 items". */
fun itemsLabel(n: Int): String = if (n == 1) "1 item" else "${formatCount(n)} items"

/**
 * Friendly dates: "Today", "Yesterday", "3 days ago" within a week, "12 Nov" this year,
 * "12 Nov 2024" before that. [now] is injectable for tests.
 */
fun formatWhen(millis: Long, now: Long = System.currentTimeMillis()): String {
    if (millis <= 0) return ""
    val a = Calendar.getInstance().apply { timeInMillis = millis }
    val b = Calendar.getInstance().apply { timeInMillis = now }
    val days = TimeUnit.MILLISECONDS.toDays(startOfDay(b) - startOfDay(a)).toInt()
    return when {
        days <= 0 -> "Today"
        days == 1 -> "Yesterday"
        days < 7 -> "$days days ago"
        a.get(Calendar.YEAR) == b.get(Calendar.YEAR) -> SimpleDateFormat("d MMM", Locale.UK).format(Date(millis))
        else -> SimpleDateFormat("d MMM yyyy", Locale.UK).format(Date(millis))
    }
}

/** "30 Nov 2026, 10:41". */
fun formatDateTime(millis: Long): String = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.UK).format(Date(millis))

/** "3:41" or "1:29:42". */
fun formatDuration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) String.format(Locale.UK, "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    else String.format(Locale.UK, "%d:%02d", s / 60, s % 60)
}

private fun startOfDay(c: Calendar): Long = (c.clone() as Calendar).apply {
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis
