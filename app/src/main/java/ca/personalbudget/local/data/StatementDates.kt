package ca.personalbudget.local.data

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

object StatementDates {
    private val numeric = Regex("""^(\d{1,2})([/-])(\d{1,2})\2(\d{4})(?:[ T](\d{1,2}:\d{2}(?::\d{2})?))?$""")
    private fun formatter(pattern: String, locale: Locale = Locale.CANADA) =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(locale).withResolverStyle(ResolverStyle.STRICT)

    fun localDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()).toLocalDate()
    fun endOfDay(millis: Long): Long = localDay(millis).plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() - 1
    fun daysApart(a: Long, b: Long): Long = kotlin.math.abs(ChronoUnit.DAYS.between(localDay(a), localDay(b)))

    fun hasNumericOrder(value: String): Boolean = numeric.matches(value.trim())

    /** Infer *one* numeric format for the file, never flip date order per row. */
    fun infer(values: List<String>): String? {
        val orders = values.mapNotNull { value ->
            val m = numeric.matchEntire(value.trim()) ?: return@mapNotNull null
            val first = m.groupValues[1].toInt()
            val second = m.groupValues[3].toInt()
            when {
                first > 12 && second in 1..12 && parse(value, "DD/MM/YYYY") != null -> "DD/MM/YYYY"
                second > 12 && first in 1..12 && parse(value, "MM/DD/YYYY") != null -> "MM/DD/YYYY"
                else -> null
            }
        }.distinct()
        if (orders.size > 1) return null
        if (orders.size == 1) return orders.single()
        val ambiguous = values.any { v ->
            val m = numeric.matchEntire(v.trim()) ?: return@any false
            m.groupValues[1].toInt() != m.groupValues[3].toInt() &&
                parse(v, "DD/MM/YYYY") != null && parse(v, "MM/DD/YYYY") != null
        }
        return if (ambiguous) null else "AUTO"
    }

    fun parse(value: String, format: String): Long? {
        val text = value.trim()
        val m = numeric.matchEntire(text)
        val zone = ZoneId.systemDefault()
        if (m != null) {
            val first = m.groupValues[1].toInt()
            val second = m.groupValues[3].toInt()
            val order = when (format) {
                "DD/MM/YYYY", "MM/DD/YYYY" -> format
                "AUTO" -> when {
                    first == second || first > 12 && second in 1..12 -> "DD/MM/YYYY"
                    second > 12 && first in 1..12 -> "MM/DD/YYYY"
                    else -> return null
                }
                else -> return null
            }
            val month = if (order == "DD/MM/YYYY") second else first
            val day = if (order == "DD/MM/YYYY") first else second
            return runCatching {
                val date = LocalDate.of(m.groupValues[4].toInt(), month, day)
                require(date.year in 1900..2200)
                val time = m.groupValues[5]
                val dt = if (time.isBlank()) date.atStartOfDay() else {
                    val parts = time.split(":").map(String::toInt)
                    date.atTime(parts[0], parts[1], parts.getOrElse(2) { 0 })
                }
                dt.atZone(zone).toInstant().toEpochMilli()
            }.getOrNull()
        }
        val datePatterns = when (format) {
            "YYYYMMDD" -> listOf("uuuuMMdd")
            "YYYY-MM-DD" -> listOf("uuuu-MM-dd")
            "AUTO" -> listOf("uuuu-MM-dd", "uuuuMMdd", "MMM d, uuuu", "MMM d uuuu", "MMMM d, uuuu", "MMMM d uuuu")
            else -> listOf("uuuu-MM-dd","uuuuMMdd")
        }
        for (pattern in datePatterns) {
            // Canadian CLDR abbreviations can include a period (e.g. Dec.). Bank screens
            // also use the standard unpunctuated English forms. Both are unambiguous.
            val d = runCatching { LocalDate.parse(text, formatter(pattern)) }.getOrNull()
                ?: runCatching { LocalDate.parse(text, formatter(pattern, Locale.ENGLISH)) }.getOrNull()
            if (d != null && d.year in 1900..2200) return d.atStartOfDay(zone).toInstant().toEpochMilli()
        }
        if (format != "YYYYMMDD") {
            for (pattern in listOf("uuuu-MM-dd HH:mm:ss", "uuuu-MM-dd HH:mm", "uuuu-MM-dd'T'HH:mm:ss", "uuuu-MM-dd'T'HH:mm")) {
                val d = runCatching { LocalDateTime.parse(text, formatter(pattern)) }.getOrNull()
                if (d != null && d.year in 1900..2200) return d.atZone(zone).toInstant().toEpochMilli()
            }
        }
        return null
    }
}
