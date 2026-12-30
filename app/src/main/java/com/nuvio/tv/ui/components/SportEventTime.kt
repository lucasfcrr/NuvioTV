package com.nuvio.tv.ui.components

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

// Presentation only. The addon's UTC metadata remains intact in the repository and caches.
internal data class SportEventTime(
    val source: String,
    val dateTime: LocalDateTime
) {
    val display: String = dateTime.format(fullDate)

    fun badge(today: LocalDate, todayLabel: String): String {
        val day = if (dateTime.toLocalDate() == today) todayLabel else dateTime.format(shortDate)
        return "$day ${dateTime.format(clock)}"
    }

    fun description(text: String?): String? {
        if (text == null || !text.contains(source)) return text
        // Only replace a standalone schedule line, never a time mentioned in a different context.
        return text.split('\n').joinToString("\n") { line ->
            if (line.trim() == source) line.replace(source, display) else line
        }
    }

    companion object {
        private val input = DateTimeFormatter.ofPattern("d MMM uuuu '·' HH:mm 'UTC'", Locale.ENGLISH)
            .withResolverStyle(ResolverStyle.STRICT)
        private val fullDate = DateTimeFormatter.ofPattern("dd/MM/uuuu · HH:mm", Locale.ROOT)
        private val shortDate = DateTimeFormatter.ofPattern("dd/MM", Locale.ROOT)
        private val clock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

        fun from(apiType: String?, releaseInfo: String?, zone: ZoneId): SportEventTime? {
            if (!apiType.equals("sport", true) && !apiType.equals("sports", true)) return null
            val source = releaseInfo?.trim() ?: return null
            if (!source.endsWith(" UTC") || source.length !in 22..23) return null
            val utc = try {
                LocalDateTime.parse(source, input)
            } catch (_: DateTimeParseException) {
                return null
            }
            return SportEventTime(source, utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime())
        }
    }
}
