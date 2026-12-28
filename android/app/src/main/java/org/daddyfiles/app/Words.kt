package org.daddyfiles.app

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class Category(val one: String, val many: String) {
    Apps("app", "apps"), Photos("photo", "photos"), Videos("video", "videos"), Files("file", "files"), Music("song", "songs"), Contacts("contact", "contacts");

    val timed get() = this == Videos || this == Music
}

fun plural(n: Int, one: String, many: String = one + "s") = "%,d %s".format(n, if (n == 1) one else many)

fun size(b: Long): String = when {
    b >= 1_000_000_000 -> "%.2f GB".format(b / 1e9)
    b >= 1_000_000 -> "%d MB".format((b + 500_000) / 1_000_000)
    b >= 1_000 -> "%d KB".format((b + 500) / 1_000)
    else -> "$b B"
}

fun clock(s: Int): String = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)

fun duration(s: Double): String = when {
    s >= 5400 -> "%.1f h".format(s / 3600)
    s >= 90 -> "%d min".format((s / 60 + 0.5).toInt())
    else -> "%d s".format(maxOf(1, (s + 0.5).toInt()))
}

fun day(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
private val longDay = DateTimeFormatter.ofPattern("d MMMM")
private val longYear = DateTimeFormatter.ofPattern("d MMMM yyyy")
private val shortDay = DateTimeFormatter.ofPattern("d MMM")
private val shortYear = DateTimeFormatter.ofPattern("MMM yyyy")

fun dayName(time: Long): String {
    val (d, now) = day(time) to LocalDate.now()
    return when {
        time <= 0 -> "Unknown date"
        d == now -> "Today"
        d == now.minusDays(1) -> "Yesterday"
        d.year == now.year -> d.format(longDay)
        else -> d.format(longYear)
    }
}

fun dayShort(time: Long): String = if (time <= 0) "" else day(time).let { if (it.year == LocalDate.now().year) it.format(shortDay) else it.format(shortYear) }
